# Quantum Screen Recorder

Android screen recorder by [Quantum Billing](https://quantum-billing.com), in English and Arabic.
The recording engine is written in **Rust** (`core/`): it encodes video and sound with the
phone's hardware encoders through the NDK, mixes the audio sources, writes the MP4, trims
videos without re-encoding and makes GIFs. A thin Kotlin layer (`app/`) does what Android
only allows from Java/Kotlin: the screen-capture permission, the foreground service, the
floating windows, the Quick Settings tile and the screens.

Recordings stay on the phone (Movies/QuantumRecorder, screenshots and GIFs in
Pictures/QuantumRecorder). Nothing is uploaded.

Website: https://quantum-billing-company.github.io/public/screen-recorder/ (source in the
`screen-recorder/` folder of Quantum-Billing-Company/public), privacy policy at
`/screen-recorder/privacy.html`. Google Play listing text, icon, feature graphics and
1080x1920 screenshots in English and Arabic are in `store/play/`.

## Screenshots

Taken by CI on an Android 13 emulator (`docs/screenshots/`, all screens in English and Arabic).

| Home | Countdown | Recording | Floating button | Drawing |
|---|---|---|---|---|
| ![](docs/screenshots/en-01-home.png) | ![](docs/screenshots/en-02-countdown.png) | ![](docs/screenshots/en-03-recording.png) | ![](docs/screenshots/en-04-bubble.png) | ![](docs/screenshots/en-08-drawing.png) |

| Library | Editor | Settings | About | العربية |
|---|---|---|---|---|
| ![](docs/screenshots/en-09-library.png) | ![](docs/screenshots/en-10-editor.png) | ![](docs/screenshots/en-05-settings.png) | ![](docs/screenshots/en-07-about.png) | ![](docs/screenshots/ar-01-home.png) |

## Features

**Recording**
- Resolution (screen size, 1440p, 1080p, 720p, 480p, 360p), 15 to 90 fps, automatic or fixed bitrate (2 to 32 Mbps)
- H.264 or H.265; if the phone's encoder refuses a size the engine falls back to a safe one
- Orientation: follow screen, portrait or landscape
- Sound: none, microphone, phone sound (Android 10+), or phone sound + microphone mixed in Rust, with a mic volume setting and AAC quality 64 to 256 kbps
- Pause and resume (paused time is cut out of the file, audio and video stay in sync)
- Countdown before recording: off, 3, 5 or 10 s, full-screen, tap to start now or cancel
- Screenshot at any time, also while recording (no gap in the video)

**Controls**
- Floating button with the timer: stop, pause/resume, screenshot, draw, camera, mic on/off; drag it anywhere
- Notification with stop, pause/resume, screenshot and draw
- Quick Settings tile: tap to start, tap again to stop (shows the time)
- App shortcuts (long-press the icon): Record, Record now (no countdown), Screenshot, Library
- Shake the phone to stop; stop when the screen turns off
- Draw on the screen while recording (6 colours, 3 pen sizes, undo, clear)
- Camera bubble (front camera, tap to resize, long-press to switch camera)
- Show taps (needs a one-time `adb` grant, see below)

**Library and editor**
- Videos and screenshots list with thumbnails, size, length and date
- Play, share, rename, delete
- Trim: saves a trimmed copy without re-encoding (instant, no quality loss)
- Export a part as an animated GIF (320/480/640 px, 5/10/15 fps); the Rust GIF encoder stores only the changed part of each frame, so screen GIFs stay small

**App**
- English and Arabic (right-to-left), follows the phone language or pick one in Settings
- Light and dark theme, About page with a link to quantum-billing.com

## Show taps

Android only lets apps switch on "Show taps" after a one-time grant from a computer:

```
adb shell pm grant com.quantumbilling.screenrecorder android.permission.WRITE_SECURE_SETTINGS
```

Without it, turn on Show taps yourself in Developer options before recording.

## Build

Needs JDK 17, the Android SDK with an NDK, Rust and `cargo-ndk`:

```
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
export ANDROID_NDK_HOME=/path/to/ndk
./gradlew assembleDebug
```

Gradle runs `cargo ndk` for arm64-v8a, armeabi-v7a and x86_64 before each build
(`-PskipRust=true` skips it when `app/src/main/jniLibs` is already filled).
Rust unit tests run on a normal PC: `cd core && cargo test`.

CI (`.github/workflows/android.yml`) runs the Rust tests, builds the debug and release APKs,
then installs the app on an Android 13 emulator, makes real recordings through the app's
own shortcuts (countdown, pause/resume, screenshot while recording, drawing), checks every
file with ffprobe/ffmpeg and saves screenshots of all screens in English and Arabic.

## Layout

```
core/                 Rust engine (libqrec_core.so)
  src/clock.rs        pause-aware timestamps
  src/mixer.rs        PCM mixer (phone sound + mic)
  src/settings.rs     encoder settings, sizes, file names
  src/gif.rs          GIF encoder
  src/android/        AMediaCodec + AMediaMuxer recorder, trimming, JNI
app/                  Kotlin app (Jetpack Compose)
ci/emulator-test.sh   end-to-end test on an emulator
docs/screenshots/     screenshots from CI
store/play/           Google Play listing: titles, descriptions, icon, feature graphics, screenshots
```

Requires Android 8.0 (API 26) or newer; phone sound needs Android 10.
