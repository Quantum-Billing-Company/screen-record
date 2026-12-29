//! Screen recording pipeline:
//!
//! VirtualDisplay -> encoder input surface -> H.264/H.265 (AMediaCodec)
//! AudioRecord PCM (pushed from Kotlin) -> Mixer -> AAC (AMediaCodec)
//! both -> AMediaMuxer (MP4) on the file descriptor Kotlin gave us.

use std::ffi::CStr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::Duration;

use ndk_sys::*;

use super::ffi_util::{info, now_us, warn, Format};
use crate::clock::{Monotonic, PauseClock};
use crate::mixer::{peak, Mixer};
use crate::settings::{candidates, EncodeConfig};

const COLOR_FORMAT_SURFACE: i32 = 0x7F00_0789;
const AAC_FRAME: usize = 1024;
const FLAG_CODEC_CONFIG: u32 = 2;

pub struct AudioConfig {
    pub sample_rate: i32,
    pub out_channels: i32,
    pub bitrate: i32,
    pub source_channels: Vec<i32>,
}

struct Codec(*mut AMediaCodec);
unsafe impl Send for Codec {}
unsafe impl Sync for Codec {}

struct MuxState {
    muxer: *mut AMediaMuxer,
    video_track: Option<usize>,
    audio_track: Option<usize>,
    needs_audio: bool,
    started: bool,
    pending: Vec<(bool, Vec<u8>, AMediaCodecBufferInfo)>,
    video_ts: Monotonic,
    audio_ts: Monotonic,
    wrote_video: bool,
    error: Option<String>,
}
unsafe impl Send for MuxState {}

impl MuxState {
    fn add_track(&mut self, video: bool, fmt: *mut AMediaFormat) {
        let idx = unsafe { AMediaMuxer_addTrack(self.muxer, fmt) };
        if idx < 0 {
            self.error = Some(format!("addTrack failed: {idx}"));
            return;
        }
        if video {
            self.video_track = Some(idx as usize);
        } else {
            self.audio_track = Some(idx as usize);
        }
        let ready = self.video_track.is_some() && (!self.needs_audio || self.audio_track.is_some());
        if ready && !self.started {
            let st = unsafe { AMediaMuxer_start(self.muxer) };
            if st != media_status_t::AMEDIA_OK {
                self.error = Some(format!("muxer start failed: {}", st.0));
                return;
            }
            self.started = true;
            let pending = std::mem::take(&mut self.pending);
            for (v, data, info) in pending {
                self.write_now(v, &data, info);
            }
        }
    }

    fn write(&mut self, video: bool, data: &[u8], info: AMediaCodecBufferInfo) {
        if self.started {
            self.write_now(video, data, info);
        } else if self.pending.len() < 3000 {
            self.pending.push((video, data.to_vec(), info));
        } else if self.error.is_none() {
            self.error = Some("muxer never started".into());
        }
    }

    fn write_now(&mut self, video: bool, data: &[u8], mut info: AMediaCodecBufferInfo) {
        let track = if video { self.video_track } else { self.audio_track };
        let Some(track) = track else { return };
        if video && !self.wrote_video && info.flags & AMEDIACODEC_BUFFER_FLAG_KEY_FRAME as u32 == 0 {
            return; // a file must start with a key frame
        }
        info.presentationTimeUs = if video {
            self.video_ts.next(info.presentationTimeUs)
        } else {
            self.audio_ts.next(info.presentationTimeUs)
        };
        let st = unsafe { AMediaMuxer_writeSampleData(self.muxer, track, data.as_ptr(), &info) };
        if st != media_status_t::AMEDIA_OK {
            warn(&format!("writeSampleData failed: {}", st.0));
        } else if video {
            self.wrote_video = true;
        }
    }
}

struct Shared {
    mux: Mutex<MuxState>,
    clock: Mutex<PauseClock>,
    mixer: Mutex<Mixer>,
    paused: AtomicBool,
    stopping: AtomicBool,
    resync_audio: AtomicBool,
    video_frames: AtomicU64,
    bytes: AtomicU64,
    peak_milli: AtomicU64,
}

pub struct Recorder {
    video: Arc<Codec>,
    audio: Option<Arc<Codec>>,
    window: *mut ANativeWindow,
    config: EncodeConfig,
    hevc: bool,
    shared: Arc<Shared>,
    threads: Mutex<Vec<JoinHandle<()>>>,
    audio_cfg: Option<(i32, i32)>,
}
unsafe impl Send for Recorder {}
unsafe impl Sync for Recorder {}

impl Recorder {
    pub fn new(fd: i32, wanted: EncodeConfig, hevc: bool, audio: Option<AudioConfig>) -> Result<Self, String> {
        let muxer = unsafe { AMediaMuxer_new(fd, OutputFormat::AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4) };
        if muxer.is_null() {
            return Err("could not create the MP4 writer".into());
        }
        let mut chosen = None;
        let mimes: &[(&CStr, bool)] = if hevc { &[(c"video/hevc", true), (c"video/avc", false)] } else { &[(c"video/avc", false)] };
        'outer: for &(mime, is_hevc) in mimes {
            for cfg in candidates(wanted) {
                if let Some(codec) = make_video_codec(mime, cfg) {
                    chosen = Some((codec, cfg, is_hevc));
                    break 'outer;
                }
            }
        }
        let Some((video, config, hevc)) = chosen else {
            unsafe { AMediaMuxer_delete(muxer) };
            return Err("no video encoder accepted these settings".into());
        };
        let mut window: *mut ANativeWindow = std::ptr::null_mut();
        let st = unsafe { AMediaCodec_createInputSurface(video.0, &mut window) };
        if st != media_status_t::AMEDIA_OK || window.is_null() {
            unsafe {
                AMediaCodec_delete(video.0);
                AMediaMuxer_delete(muxer);
            }
            return Err(format!("createInputSurface failed: {}", st.0));
        }

        let mut mixer = Mixer::new(2, 4096);
        let mut audio_codec = None;
        let mut audio_cfg = None;
        if let Some(a) = audio.filter(|a| !a.source_channels.is_empty()) {
            let ch = a.out_channels.clamp(1, 2);
            mixer = Mixer::new(ch as usize, (a.sample_rate as usize) / 4);
            for c in &a.source_channels {
                mixer.add_source((*c).clamp(1, 2) as usize, 1.0);
            }
            match make_audio_codec(a.sample_rate, ch, a.bitrate) {
                Some(c) => {
                    audio_codec = Some(Arc::new(c));
                    audio_cfg = Some((a.sample_rate, ch));
                }
                None => warn("AAC encoder unavailable, recording without sound"),
            }
        }

        let shared = Arc::new(Shared {
            mux: Mutex::new(MuxState {
                muxer,
                video_track: None,
                audio_track: None,
                needs_audio: audio_codec.is_some(),
                started: false,
                pending: Vec::new(),
                video_ts: Monotonic::default(),
                audio_ts: Monotonic::default(),
                wrote_video: false,
                error: None,
            }),
            clock: Mutex::new(PauseClock::new()),
            mixer: Mutex::new(mixer),
            paused: AtomicBool::new(false),
            stopping: AtomicBool::new(false),
            resync_audio: AtomicBool::new(true),
            video_frames: AtomicU64::new(0),
            bytes: AtomicU64::new(0),
            peak_milli: AtomicU64::new(0),
        });
        info(&format!("encoder {}x{} @{} {} bps hevc={}", config.width, config.height, config.fps, config.bitrate, hevc));
        Ok(Self {
            video: Arc::new(video),
            audio: audio_codec,
            window,
            config,
            hevc,
            shared,
            threads: Mutex::new(Vec::new()),
            audio_cfg,
        })
    }

    pub fn config(&self) -> EncodeConfig {
        self.config
    }
    pub fn is_hevc(&self) -> bool {
        self.hevc
    }
    pub fn has_audio(&self) -> bool {
        self.audio.is_some()
    }
    pub fn window(&self) -> *mut ANativeWindow {
        self.window
    }

    pub fn start(&self) -> Result<(), String> {
        let st = unsafe { AMediaCodec_start(self.video.0) };
        if st != media_status_t::AMEDIA_OK {
            return Err(format!("video encoder start failed: {}", st.0));
        }
        if let Some(a) = &self.audio {
            let st = unsafe { AMediaCodec_start(a.0) };
            if st != media_status_t::AMEDIA_OK {
                return Err(format!("audio encoder start failed: {}", st.0));
            }
        }
        self.shared.clock.lock().unwrap().start(now_us());
        let mut threads = self.threads.lock().unwrap();
        {
            let codec = self.video.clone();
            let shared = self.shared.clone();
            threads.push(std::thread::Builder::new().name("qrec-video".into()).spawn(move || video_loop(codec, shared)).map_err(|e| e.to_string())?);
        }
        if let (Some(codec), Some((rate, ch))) = (self.audio.clone(), self.audio_cfg) {
            let shared = self.shared.clone();
            threads.push(std::thread::Builder::new().name("qrec-audio".into()).spawn(move || audio_loop(codec, shared, rate, ch)).map_err(|e| e.to_string())?);
        }
        Ok(())
    }

    pub fn push_audio(&self, src: usize, pcm: &[i16]) {
        if self.audio.is_none() || self.shared.paused.load(Ordering::Relaxed) || self.shared.stopping.load(Ordering::Relaxed) {
            return;
        }
        let p = (peak(pcm) * 1000.0) as u64;
        self.shared.peak_milli.fetch_max(p, Ordering::Relaxed);
        self.shared.mixer.lock().unwrap().push(src, pcm);
    }

    pub fn set_gain(&self, src: usize, gain: f32) {
        self.shared.mixer.lock().unwrap().set_gain(src, gain);
    }

    pub fn set_muted(&self, src: usize, muted: bool) {
        self.shared.mixer.lock().unwrap().set_muted(src, muted);
    }

    pub fn pause(&self) {
        self.shared.paused.store(true, Ordering::SeqCst);
        self.shared.clock.lock().unwrap().pause(now_us());
        self.shared.mixer.lock().unwrap().clear();
        suspend_input(self.video.0, true);
    }

    pub fn resume(&self) {
        suspend_input(self.video.0, false);
        self.shared.clock.lock().unwrap().resume(now_us());
        self.shared.mixer.lock().unwrap().clear();
        self.shared.resync_audio.store(true, Ordering::SeqCst);
        self.shared.paused.store(false, Ordering::SeqCst);
        request_sync_frame(self.video.0);
    }

    pub fn is_paused(&self) -> bool {
        self.shared.paused.load(Ordering::Relaxed)
    }

    pub fn elapsed_ms(&self) -> i64 {
        self.shared.clock.lock().unwrap().elapsed(now_us()) / 1000
    }

    /// [video frames, bytes written, audio peak 0..1000 since last call]
    pub fn stats(&self) -> [i64; 3] {
        [
            self.shared.video_frames.load(Ordering::Relaxed) as i64,
            self.shared.bytes.load(Ordering::Relaxed) as i64,
            self.shared.peak_milli.swap(0, Ordering::Relaxed) as i64,
        ]
    }

    /// Finishes the file. Returns the recorded length in ms, or a negative
    /// code: -1 nothing was recorded, -2 the writer failed.
    pub fn stop(self) -> i64 {
        let elapsed = self.elapsed_ms();
        if self.is_paused() {
            // Close the pause so the file ends where the user paused.
            self.shared.clock.lock().unwrap().resume(now_us());
        }
        self.shared.stopping.store(true, Ordering::SeqCst);
        unsafe { AMediaCodec_signalEndOfInputStream(self.video.0) };
        for t in self.threads.lock().unwrap().drain(..) {
            let _ = t.join();
        }
        unsafe {
            AMediaCodec_stop(self.video.0);
            if let Some(a) = &self.audio {
                AMediaCodec_stop(a.0);
            }
        }
        let mut mux = self.shared.mux.lock().unwrap();
        let result = if mux.started && mux.wrote_video {
            let st = unsafe { AMediaMuxer_stop(mux.muxer) };
            if st == media_status_t::AMEDIA_OK {
                elapsed.max(1)
            } else {
                warn(&format!("muxer stop failed: {}", st.0));
                -2
            }
        } else {
            if let Some(e) = &mux.error {
                warn(e);
            }
            -1
        };
        unsafe {
            AMediaMuxer_delete(mux.muxer);
            mux.muxer = std::ptr::null_mut();
        }
        result
    }
}

impl Drop for Recorder {
    fn drop(&mut self) {
        unsafe {
            if !self.window.is_null() {
                ANativeWindow_release(self.window);
            }
            AMediaCodec_delete(self.video.0);
            if let Some(a) = &self.audio {
                AMediaCodec_delete(a.0);
            }
        }
    }
}

fn make_video_codec(mime: &CStr, cfg: EncodeConfig) -> Option<Codec> {
    let codec = unsafe { AMediaCodec_createEncoderByType(mime.as_ptr()) };
    if codec.is_null() {
        return None;
    }
    let f = Format::new();
    f.set_str(c"mime", mime)
        .set_i32(c"width", cfg.width)
        .set_i32(c"height", cfg.height)
        .set_i32(c"bitrate", cfg.bitrate)
        .set_i32(c"frame-rate", cfg.fps)
        .set_i32(c"i-frame-interval", cfg.iframe_interval_s)
        .set_i32(c"color-format", COLOR_FORMAT_SURFACE);
    let st = unsafe { AMediaCodec_configure(codec, f.0, std::ptr::null_mut(), std::ptr::null_mut(), AMEDIACODEC_CONFIGURE_FLAG_ENCODE as u32) };
    if st != media_status_t::AMEDIA_OK {
        warn(&format!("{:?} {}x{} rejected: {}", mime, cfg.width, cfg.height, st.0));
        unsafe { AMediaCodec_delete(codec) };
        return None;
    }
    Some(Codec(codec))
}

fn make_audio_codec(rate: i32, channels: i32, bitrate: i32) -> Option<Codec> {
    let codec = unsafe { AMediaCodec_createEncoderByType(c"audio/mp4a-latm".as_ptr()) };
    if codec.is_null() {
        return None;
    }
    let f = Format::new();
    f.set_str(c"mime", c"audio/mp4a-latm")
        .set_i32(c"sample-rate", rate)
        .set_i32(c"channel-count", channels)
        .set_i32(c"bitrate", bitrate)
        .set_i32(c"aac-profile", 2)
        .set_i32(c"max-input-size", (AAC_FRAME * 2 * channels as usize) as i32 * 4);
    let st = unsafe { AMediaCodec_configure(codec, f.0, std::ptr::null_mut(), std::ptr::null_mut(), AMEDIACODEC_CONFIGURE_FLAG_ENCODE as u32) };
    if st != media_status_t::AMEDIA_OK {
        unsafe { AMediaCodec_delete(codec) };
        return None;
    }
    Some(Codec(codec))
}

fn request_sync_frame(codec: *mut AMediaCodec) {
    let f = Format::new();
    f.set_i32(c"request-sync", 0);
    unsafe { AMediaCodec_setParameters(codec, f.0) };
}

/// Tells a surface encoder to ignore (or accept again) input frames.
fn suspend_input(codec: *mut AMediaCodec, suspend: bool) {
    let f = Format::new();
    f.set_i32(c"drop-input-frames", suspend as i32);
    unsafe { AMediaCodec_setParameters(codec, f.0) };
}

/// Moves encoded data from a codec to the muxer. Returns true at end of stream.
fn drain(codec: *mut AMediaCodec, video: bool, shared: &Shared, timeout_us: i64) -> bool {
    loop {
        let mut info = AMediaCodecBufferInfo { offset: 0, size: 0, presentationTimeUs: 0, flags: 0 };
        let idx = unsafe { AMediaCodec_dequeueOutputBuffer(codec, &mut info, timeout_us) };
        if idx == AMEDIACODEC_INFO_TRY_AGAIN_LATER as isize {
            return false;
        }
        if idx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED as isize {
            if let Some(fmt) = Format::from_raw(unsafe { AMediaCodec_getOutputFormat(codec) }) {
                shared.mux.lock().unwrap().add_track(video, fmt.0);
            }
            continue;
        }
        if idx < 0 {
            continue; // output buffers changed or other info
        }
        let eos = info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM as u32 != 0;
        if info.size > 0 && info.flags & FLAG_CODEC_CONFIG == 0 {
            let mut size = 0usize;
            let buf = unsafe { AMediaCodec_getOutputBuffer(codec, idx as usize, &mut size) };
            if !buf.is_null() {
                let mapped = if video {
                    shared.clock.lock().unwrap().map(info.presentationTimeUs)
                } else {
                    Some(info.presentationTimeUs) // audio is stamped in recording time already
                };
                if let Some(pts) = mapped {
                    let data = unsafe { std::slice::from_raw_parts(buf.add(info.offset as usize), info.size as usize) };
                    let out = AMediaCodecBufferInfo { offset: 0, size: info.size, presentationTimeUs: pts, flags: info.flags };
                    shared.mux.lock().unwrap().write(video, data, out);
                    shared.bytes.fetch_add(info.size as u64, Ordering::Relaxed);
                    if video {
                        shared.video_frames.fetch_add(1, Ordering::Relaxed);
                    }
                }
            }
        }
        unsafe { AMediaCodec_releaseOutputBuffer(codec, idx as usize, false) };
        if eos {
            return true;
        }
    }
}

fn video_loop(codec: Arc<Codec>, shared: Arc<Shared>) {
    let mut stop_seen: Option<i64> = None;
    loop {
        if drain(codec.0, true, &shared, 20_000) {
            break;
        }
        if shared.stopping.load(Ordering::Relaxed) {
            let t = *stop_seen.get_or_insert_with(now_us);
            if now_us() - t > 2_000_000 {
                warn("video encoder did not finish in time");
                break;
            }
        }
    }
}

fn audio_loop(codec: Arc<Codec>, shared: Arc<Shared>, rate: i32, channels: i32) {
    let frame_us = AAC_FRAME as i64 * 1_000_000 / rate as i64;
    let mut cursor: i64 = 0; // raw monotonic time of the next frame
    let mut sent_eos = false;
    let mut eos_at: Option<i64> = None;
    loop {
        let stopping = shared.stopping.load(Ordering::Relaxed);
        if !stopping && !shared.paused.load(Ordering::Relaxed) {
            let now = now_us();
            if shared.resync_audio.swap(false, Ordering::SeqCst) {
                cursor = now;
            }
            let frame = shared.mixer.lock().unwrap().pull(AAC_FRAME);
            let frame = match frame {
                Some(f) => Some(f),
                // A source went quiet (no data at all): keep time moving with silence.
                None if now - cursor > 300_000 => Some(vec![0i16; AAC_FRAME * channels as usize]),
                None => None,
            };
            if let Some(pcm) = frame {
                // Pull the cursor back toward real time if the clocks drift apart.
                let buffered = frame_us;
                if (cursor - (now - buffered)).abs() > 250_000 {
                    cursor = now - buffered;
                }
                let pts = shared.clock.lock().unwrap().map(cursor);
                cursor += frame_us;
                if let Some(pts) = pts {
                    queue_pcm(codec.0, &pcm, pts, false);
                }
            } else {
                std::thread::sleep(Duration::from_millis(4));
            }
        } else if stopping && !sent_eos {
            sent_eos = queue_pcm(codec.0, &[], 0, true);
            eos_at = Some(now_us());
        } else if !stopping {
            std::thread::sleep(Duration::from_millis(10));
        }
        if drain(codec.0, false, &shared, 0) {
            break;
        }
        if let Some(t) = eos_at {
            if now_us() - t > 2_000_000 {
                warn("audio encoder did not finish in time");
                break;
            }
            std::thread::sleep(Duration::from_millis(2));
        }
    }
}

fn queue_pcm(codec: *mut AMediaCodec, pcm: &[i16], pts: i64, eos: bool) -> bool {
    let mut idx = -1isize;
    for _ in 0..10 {
        idx = unsafe { AMediaCodec_dequeueInputBuffer(codec, 10_000) };
        if idx >= 0 {
            break;
        }
    }
    if idx < 0 {
        return false;
    }
    let mut cap = 0usize;
    let buf = unsafe { AMediaCodec_getInputBuffer(codec, idx as usize, &mut cap) };
    let mut n = 0usize;
    if !buf.is_null() && !pcm.is_empty() {
        n = (pcm.len() * 2).min(cap);
        unsafe { std::ptr::copy_nonoverlapping(pcm.as_ptr() as *const u8, buf, n) };
    }
    let flags = if eos { AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM as u32 } else { 0 };
    unsafe { AMediaCodec_queueInputBuffer(codec, idx as usize, 0, n, pts as u64, flags) };
    true
}
