//! JNI functions for `com.quantumbilling.screenrecorder.core.NativeCore`.
//! Handles are boxed Rust objects passed to Kotlin as `Long`.

use std::fs::File;
use std::io::BufWriter;
use std::os::fd::FromRawFd;
use std::sync::Mutex;

use jni::objects::{JByteArray, JClass, JIntArray, JShortArray, JString};
use jni::sys::{jboolean, jdouble, jfloat, jint, jintArray, jlong, jlongArray, jobject, jstring, JNI_TRUE};
use jni::JNIEnv;

use super::ffi_util::{info, warn};
use super::recorder::{AudioConfig, Recorder};
use super::trim::trim;
use crate::gif::GifWriter;
use crate::settings::{self, EncodeConfig, Orientation};

macro_rules! jfn {
    ($name:ident) => {
        concat!("Java_com_quantumbilling_screenrecorder_core_NativeCore_", stringify!($name))
    };
}

fn rec<'a>(h: jlong) -> Option<&'a Recorder> {
    if h == 0 {
        None
    } else {
        Some(unsafe { &*(h as *const Recorder) })
    }
}

#[export_name = jfn!(version)]
pub extern "system" fn version(env: JNIEnv, _c: JClass) -> jstring {
    new_string(env, env!("CARGO_PKG_VERSION"))
}

fn new_string(env: JNIEnv, s: &str) -> jstring {
    env.new_string(s).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[allow(clippy::too_many_arguments)]
#[export_name = jfn!(recorderCreate)]
pub extern "system" fn recorder_create(
    env: JNIEnv,
    _c: JClass,
    fd: jint,
    width: jint,
    height: jint,
    fps: jint,
    bitrate: jint,
    hevc: jboolean,
    sample_rate: jint,
    out_channels: jint,
    audio_bitrate: jint,
    source_channels: JIntArray,
) -> jlong {
    let mut sources = Vec::new();
    if !source_channels.is_null() {
        let n = env.get_array_length(&source_channels).unwrap_or(0) as usize;
        let mut buf = vec![0i32; n];
        if env.get_int_array_region(&source_channels, 0, &mut buf).is_ok() {
            sources = buf;
        }
    }
    let audio = (!sources.is_empty()).then(|| AudioConfig { sample_rate, out_channels, bitrate: audio_bitrate, source_channels: sources });
    let cfg = EncodeConfig { width, height, fps, bitrate, iframe_interval_s: 1 };
    match Recorder::new(fd, cfg, hevc == JNI_TRUE, audio) {
        Ok(r) => Box::into_raw(Box::new(r)) as jlong,
        Err(e) => {
            warn(&format!("recorderCreate: {e}"));
            0
        }
    }
}

/// [width, height, fps, bitrate, hevc 0/1, has audio 0/1]
#[export_name = jfn!(recorderConfig)]
pub extern "system" fn recorder_config(env: JNIEnv, _c: JClass, h: jlong) -> jintArray {
    let Some(r) = rec(h) else { return std::ptr::null_mut() };
    let c = r.config();
    int_array(env, &[c.width, c.height, c.fps, c.bitrate, r.is_hevc() as i32, r.has_audio() as i32])
}

fn int_array(env: JNIEnv, v: &[i32]) -> jintArray {
    match env.new_int_array(v.len() as i32) {
        Ok(a) => {
            let _ = env.set_int_array_region(&a, 0, v);
            a.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[export_name = jfn!(recorderSurface)]
pub extern "system" fn recorder_surface(env: JNIEnv, _c: JClass, h: jlong) -> jobject {
    let Some(r) = rec(h) else { return std::ptr::null_mut() };
    unsafe { ndk_sys::ANativeWindow_toSurface(env.get_raw() as *mut _, r.window()) as jobject }
}

#[export_name = jfn!(recorderStart)]
pub extern "system" fn recorder_start(_env: JNIEnv, _c: JClass, h: jlong) -> jboolean {
    match rec(h).map(|r| r.start()) {
        Some(Ok(())) => 1,
        Some(Err(e)) => {
            warn(&e);
            0
        }
        None => 0,
    }
}

#[export_name = jfn!(recorderPushAudio)]
pub extern "system" fn recorder_push_audio(env: JNIEnv, _c: JClass, h: jlong, src: jint, data: JShortArray, len: jint) {
    let Some(r) = rec(h) else { return };
    let n = (len.max(0) as usize).min(env.get_array_length(&data).unwrap_or(0) as usize);
    if n == 0 {
        return;
    }
    let mut buf = vec![0i16; n];
    if env.get_short_array_region(&data, 0, &mut buf).is_ok() {
        r.push_audio(src as usize, &buf);
    }
}

#[export_name = jfn!(recorderSetGain)]
pub extern "system" fn recorder_set_gain(_env: JNIEnv, _c: JClass, h: jlong, src: jint, gain: jfloat) {
    if let Some(r) = rec(h) {
        r.set_gain(src as usize, gain);
    }
}

#[export_name = jfn!(recorderSetMuted)]
pub extern "system" fn recorder_set_muted(_env: JNIEnv, _c: JClass, h: jlong, src: jint, muted: jboolean) {
    if let Some(r) = rec(h) {
        r.set_muted(src as usize, muted == JNI_TRUE);
    }
}

#[export_name = jfn!(recorderPause)]
pub extern "system" fn recorder_pause(_env: JNIEnv, _c: JClass, h: jlong) {
    if let Some(r) = rec(h) {
        r.pause();
    }
}

#[export_name = jfn!(recorderResume)]
pub extern "system" fn recorder_resume(_env: JNIEnv, _c: JClass, h: jlong) {
    if let Some(r) = rec(h) {
        r.resume();
    }
}

#[export_name = jfn!(recorderElapsedMs)]
pub extern "system" fn recorder_elapsed(_env: JNIEnv, _c: JClass, h: jlong) -> jlong {
    rec(h).map(|r| r.elapsed_ms()).unwrap_or(0)
}

/// [video frames, bytes, audio peak 0..1000]
#[export_name = jfn!(recorderStats)]
pub extern "system" fn recorder_stats(env: JNIEnv, _c: JClass, h: jlong) -> jlongArray {
    let v = rec(h).map(|r| r.stats()).unwrap_or([0; 3]);
    match env.new_long_array(3) {
        Ok(a) => {
            let _ = env.set_long_array_region(&a, 0, &v);
            a.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

/// Finishes and frees the recorder. Returns length in ms or a negative code.
#[export_name = jfn!(recorderStop)]
pub extern "system" fn recorder_stop(_env: JNIEnv, _c: JClass, h: jlong) -> jlong {
    if h == 0 {
        return -3;
    }
    let r = unsafe { Box::from_raw(h as *mut Recorder) };
    let res = r.stop();
    info(&format!("recording finished: {res}"));
    res
}

/// Frees a recorder that was created but never started.
#[export_name = jfn!(recorderRelease)]
pub extern "system" fn recorder_release(_env: JNIEnv, _c: JClass, h: jlong) {
    if h != 0 {
        drop(unsafe { Box::from_raw(h as *mut Recorder) });
    }
}

#[export_name = jfn!(trim)]
pub extern "system" fn trim_video(_env: JNIEnv, _c: JClass, in_fd: jint, out_fd: jint, start_us: jlong, end_us: jlong, keep_audio: jboolean) -> jlong {
    match trim(in_fd, out_fd, start_us, end_us, keep_audio == JNI_TRUE) {
        Ok(d) => d,
        Err(e) => {
            warn(&format!("trim: {e}"));
            -1
        }
    }
}

type Gif = Mutex<Option<GifWriter<BufWriter<File>>>>;

#[export_name = jfn!(gifBegin)]
pub extern "system" fn gif_begin(_env: JNIEnv, _c: JClass, fd: jint, w: jint, h: jint, delay_cs: jint, repeat: jboolean) -> jlong {
    let dup = unsafe { libc::dup(fd) };
    if dup < 0 || w <= 0 || h <= 0 || w > 65535 || h > 65535 {
        return 0;
    }
    let file = unsafe { File::from_raw_fd(dup) };
    match GifWriter::new(BufWriter::new(file), w as u16, h as u16, delay_cs.clamp(2, 65535) as u16, repeat == JNI_TRUE) {
        Ok(g) => Box::into_raw(Box::new(Mutex::new(Some(g)) as Gif)) as jlong,
        Err(_) => 0,
    }
}

#[export_name = jfn!(gifAddFrame)]
pub extern "system" fn gif_add_frame(env: JNIEnv, _c: JClass, h: jlong, rgba: JByteArray) -> jboolean {
    if h == 0 {
        return 0;
    }
    let g = unsafe { &*(h as *const Gif) };
    let Ok(bytes) = env.convert_byte_array(&rgba) else { return 0 };
    let mut guard = g.lock().unwrap();
    match guard.as_mut().map(|w| w.add_frame_rgba(&bytes)) {
        Some(Ok(())) => 1,
        _ => 0,
    }
}

/// Finishes the GIF and frees it. Returns the frame count, or -1.
#[export_name = jfn!(gifEnd)]
pub extern "system" fn gif_end(_env: JNIEnv, _c: JClass, h: jlong) -> jint {
    if h == 0 {
        return -1;
    }
    let g = unsafe { Box::from_raw(h as *mut Gif) };
    let w = g.lock().unwrap().take();
    match w {
        Some(w) => {
            let n = w.frames() as i32;
            match w.finish() {
                Ok(_) => n,
                Err(_) => -1,
            }
        }
        None => -1,
    }
}

/// [width, height, fps, bitrate]
#[export_name = jfn!(computeConfig)]
pub extern "system" fn compute_config(env: JNIEnv, _c: JClass, sw: jint, sh: jint, short_side: jint, fps: jint, kbps: jint, orientation: jint) -> jintArray {
    let c = settings::compute(sw, sh, short_side, fps, kbps, Orientation::from_i32(orientation));
    int_array(env, &[c.width, c.height, c.fps, c.bitrate])
}

#[export_name = jfn!(mbPerMinute)]
pub extern "system" fn mb_per_minute(_env: JNIEnv, _c: JClass, video_bps: jint, audio_bps: jint) -> jdouble {
    settings::mb_per_minute(video_bps, audio_bps)
}

#[export_name = jfn!(fileStem)]
pub extern "system" fn file_stem(mut env: JNIEnv, _c: JClass, prefix: JString, unix_secs: jlong, offset_secs: jint) -> jstring {
    let p: String = env.get_string(&prefix).map(|s| s.into()).unwrap_or_else(|_| "Screen".into());
    let s = settings::file_stem(&p, unix_secs, offset_secs as i64);
    new_string(env, &s)
}

#[export_name = jfn!(sanitizeName)]
pub extern "system" fn sanitize_name(mut env: JNIEnv, _c: JClass, name: JString) -> jstring {
    let n: String = env.get_string(&name).map(|s| s.into()).unwrap_or_default();
    new_string(env, &settings::sanitize_name(&n))
}

#[export_name = jfn!(formatDuration)]
pub extern "system" fn format_duration(env: JNIEnv, _c: JClass, ms: jlong) -> jstring {
    new_string(env, &settings::format_duration(ms))
}
