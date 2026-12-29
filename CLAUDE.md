# CLAUDE.md

Quantum Screen Recorder: Android app, Rust engine + thin Kotlin shell. Owner: Quantum Billing (Mohamed).

## Rules
- Work and push directly on `main` (new repo). No tags, releases or Play publishing unless Mohamed asks.
- Keep heavy work in Rust (`core/`). Kotlin only for what Android requires from Java: MediaProjection, AudioRecord (playback capture), foreground service, overlays, tile, Compose UI.
- Every user-facing string goes in both `values/strings.xml` and `values-ar/strings.xml`.
- No em dashes in user-facing text.
- If a model is ever trained for this app, keep scripts, data or seeded generator, recipe and checkpoints in a subfolder next to it.

## How it fits
- `NativeCore.kt` is the only JNI bridge; function names must match `core/src/android/jni_api.rs` (`Java_com_quantumbilling_screenrecorder_core_NativeCore_*`).
- Recording: `CaptureRequestActivity` (permissions + consent) -> `RecorderService` (foreground, projection, VirtualDisplay on the encoder input surface from Rust) -> `AudioCapture` pushes PCM to the Rust mixer.
- Pause: Kotlin detaches the VirtualDisplay surface; Rust suspends input, drops audio and shifts timestamps (`clock.rs`), then requests a key frame on resume.
- Screenshot while recording: the VirtualDisplay is pointed at an ImageReader for one frame.
- Video timestamps are CLOCK_MONOTONIC microseconds (surface frames); audio is stamped from the same clock.

## Checks
- `cd core && cargo test` (host) and `cargo check --target aarch64-linux-android`.
- CI builds the APK and runs `ci/emulator-test.sh` on an API 33 emulator; screenshots and test recordings are in the `emulator-results` artifact.
- This repo's cloud workspace has no Android SDK (dl.google.com is blocked), so APKs only build in CI.
