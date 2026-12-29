//! Native core of Quantum Screen Recorder.
//!
//! Platform-independent parts (tested on the host with `cargo test`):
//! audio mixing, the pause clock, encoder settings and the GIF encoder.
//! Android-only parts (`android` module): video and audio encoding with
//! AMediaCodec, MP4 muxing with AMediaMuxer, lossless trimming with
//! AMediaExtractor, and the JNI functions the Kotlin app calls.

pub mod clock;
pub mod gif;
pub mod mixer;
pub mod settings;

#[cfg(target_os = "android")]
mod android;
