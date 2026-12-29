//! Lossless trim: copies the samples between two times into a new MP4
//! without re-encoding. The start snaps back to the key frame before it.

use ndk_sys::*;

use super::ffi_util::{fd_len, Format};

pub fn trim(in_fd: i32, out_fd: i32, start_us: i64, end_us: i64, keep_audio: bool) -> Result<i64, String> {
    let len = fd_len(in_fd);
    if len <= 0 {
        return Err("input file is empty".into());
    }
    unsafe {
        let ex = AMediaExtractor_new();
        if ex.is_null() {
            return Err("no extractor".into());
        }
        let guard = ExGuard(ex);
        let st = AMediaExtractor_setDataSourceFd(ex, in_fd, 0, len);
        if st != media_status_t::AMEDIA_OK {
            return Err(format!("cannot read the video ({})", st.0));
        }
        let muxer = AMediaMuxer_new(out_fd, OutputFormat::AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4);
        if muxer.is_null() {
            return Err("cannot create the output".into());
        }
        let mguard = MuxGuard(muxer, false);
        let count = AMediaExtractor_getTrackCount(ex);
        let mut map: Vec<Option<(usize, bool)>> = vec![None; count];
        let mut max_size = 1 << 20;
        for i in 0..count {
            let Some(fmt) = Format::from_raw(AMediaExtractor_getTrackFormat(ex, i)) else { continue };
            let mime = fmt.get_str(c"mime").unwrap_or_default();
            let video = mime.starts_with("video/");
            let audio = mime.starts_with("audio/");
            if !(video || (audio && keep_audio)) {
                continue;
            }
            if let Some(m) = fmt.get_i32(c"max-input-size") {
                max_size = max_size.max(m as usize);
            }
            if video {
                if let Some(r) = fmt.get_i32(c"rotation-degrees") {
                    AMediaMuxer_setOrientationHint(muxer, r);
                }
            }
            let t = AMediaMuxer_addTrack(muxer, fmt.0);
            if t < 0 {
                return Err(format!("cannot add track {mime}"));
            }
            AMediaExtractor_selectTrack(ex, i);
            map[i] = Some((t as usize, video));
        }
        let has_video = map.iter().flatten().any(|(_, v)| *v);
        if map.iter().all(|m| m.is_none()) {
            return Err("no tracks to copy".into());
        }
        AMediaExtractor_seekTo(ex, start_us.max(0), SeekMode::AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);
        if AMediaMuxer_start(muxer) != media_status_t::AMEDIA_OK {
            return Err("cannot start the output".into());
        }
        let mut mguard = mguard;
        mguard.1 = true;
        let mut buf = vec![0u8; max_size];
        let mut base: Option<i64> = None;
        let mut last = 0i64;
        let mut done = vec![false; count];
        let mut wrote = 0usize;
        loop {
            let ti = AMediaExtractor_getSampleTrackIndex(ex);
            if ti < 0 {
                break;
            }
            let ti = ti as usize;
            let t = AMediaExtractor_getSampleTime(ex);
            if let Some((out_track, video)) = map.get(ti).copied().flatten() {
                if t > end_us {
                    done[ti] = true;
                    if map.iter().enumerate().all(|(i, m)| m.is_none() || done[i]) {
                        break;
                    }
                } else {
                    if base.is_none() && (video || !has_video) {
                        base = Some(t);
                    }
                    if let Some(b) = base {
                        if t >= b {
                            let n = AMediaExtractor_readSampleData(ex, buf.as_mut_ptr(), buf.len());
                            if n > 0 {
                                let sync = AMediaExtractor_getSampleFlags(ex) & AMEDIAEXTRACTOR_SAMPLE_FLAG_SYNC as u32 != 0;
                                let info = AMediaCodecBufferInfo {
                                    offset: 0,
                                    size: n as i32,
                                    presentationTimeUs: t - b,
                                    flags: if sync { AMEDIACODEC_BUFFER_FLAG_KEY_FRAME as u32 } else { 0 },
                                };
                                AMediaMuxer_writeSampleData(muxer, out_track, buf.as_ptr(), &info);
                                last = last.max(t - b);
                                wrote += 1;
                            }
                        }
                    }
                }
            }
            if !AMediaExtractor_advance(ex) {
                break;
            }
        }
        drop(guard);
        if wrote == 0 {
            return Err("nothing between those times".into());
        }
        Ok(last)
    }
}

struct ExGuard(*mut AMediaExtractor);
impl Drop for ExGuard {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { AMediaExtractor_delete(self.0) };
            self.0 = std::ptr::null_mut();
        }
    }
}

struct MuxGuard(*mut AMediaMuxer, bool);
impl Drop for MuxGuard {
    fn drop(&mut self) {
        unsafe {
            if self.1 {
                AMediaMuxer_stop(self.0);
            }
            AMediaMuxer_delete(self.0);
        }
    }
}
