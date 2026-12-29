//! Android-only code: AMediaCodec encoders, AMediaMuxer, trimming and the
//! JNI functions used by `com.quantumbilling.screenrecorder.core.NativeCore`.

mod ffi_util;
mod jni_api;
mod recorder;
mod trim;
