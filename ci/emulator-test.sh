#!/usr/bin/env bash
# Installs the APK on a running emulator, makes real recordings through the
# app's own shortcuts, checks the files with ffprobe and saves screenshots of
# every screen in English and Arabic.
set -u
APK="$1"
OUT="${2:-ci-out}"
PKG=com.quantumbilling.screenrecorder
ACT=com.quantumbilling.screenrecorder.action
mkdir -p "$OUT/screenshots" "$OUT/media"
FAIL=0

adb wait-for-device
adb install -r -g "$APK"
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
adb shell appops set $PKG PROJECT_MEDIA allow
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true

read -r W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /')
echo "screen ${W}x${H}"

shot() { sleep "${2:-2}"; adb exec-out screencap -p > "$OUT/screenshots/$1.png"; echo "shot $1"; }
main() { adb shell am start -W -n $PKG/.ui.MainActivity "$@" > /dev/null; }
capture() { adb shell am start -n $PKG/.record.CaptureRequestActivity -a "$ACT.$1" > /dev/null; }

# Taps the first on-screen element whose text matches $1 (uses uiautomator).
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  local b
  b=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -m1 "text=\"$1\"" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
  [ -n "$b" ] || { echo "no element with text $1"; return 1; }
  set -- $b
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}

latest_video_id() {
  adb shell content query --uri content://media/external/video/media --projection _id:_display_name > "$OUT/video-query.txt" 2>&1
  tr -d '\r' < "$OUT/video-query.txt" | grep 'Screen_' | sed -n 's/.*[ ,]_id=\([0-9][0-9]*\).*/\1/p' | sort -n | tail -1
}

for L in en ar; do
  adb shell cmd locale set-app-locales $PKG --locales $L
  adb shell am force-stop $PKG
  main; shot "$L-01-home" 3
  if [ "$L" = en ]; then
    # Android 13 prompt to add the Quick Settings tile from the home screen card.
    if tap_text "Add tile"; then
      shot "$L-11-add-tile" 2
      tap_text "Add tile" || adb shell input keyevent KEYCODE_BACK
      sleep 2
      adb shell cmd statusbar expand-settings; shot "$L-12-quick-settings" 2
      adb shell cmd statusbar collapse
    fi
  fi
  main --es tab settings; shot "$L-05-settings"
  adb shell input swipe $((W/2)) $((H*3/4)) $((W/2)) $((H/4)) 300; shot "$L-06-settings-more" 1
  main --es tab about; shot "$L-07-about"

  # Recording with the 3 second countdown (default setting).
  main
  capture RECORD
  shot "$L-02-countdown" 2.5
  sleep 3
  main; shot "$L-03-recording" 2
  adb shell input keyevent KEYCODE_HOME
  sleep 3
  # Open the floating button (it starts on the left, a third of the way down).
  adb shell input tap 45 $((H/3 - 15))
  shot "$L-04-bubble" 1.5
  adb shell input tap 45 $((H/3 - 15))
  capture TOGGLE_DRAW
  sleep 2
  adb shell input swipe $((W/4)) $((H/2)) $((W*3/4)) $((H/2 + 200)) 600
  adb shell input swipe $((W/4)) $((H/2 + 200)) $((W*3/4)) $((H/2)) 600
  shot "$L-08-drawing" 1
  capture TOGGLE_DRAW
  capture SCREENSHOT          # screenshot while recording
  sleep 2
  capture PAUSE; sleep 3; capture RESUME; sleep 3
  capture STOP
  sleep 5
  main --es tab library; shot "$L-09-library" 3
  ID=$(latest_video_id)
  echo "latest video id: $ID"; head -3 "$OUT/video-query.txt"
  if [ -n "$ID" ]; then
    adb shell am start -W -n $PKG/.ui.EditorActivity -d "content://media/external/video/media/$ID" > /dev/null
    shot "$L-10-editor" 3
  fi
done

# A recording without countdown, shorter, to test the shortcut.
capture RECORD_NOW; sleep 4; capture STOP; sleep 4

# Demo video for Google Play's foreground service declaration: a recording
# with the microphone and the camera bubble, the recording notification,
# then stop and the saved video. adb screenrecord films the whole flow.
adb shell cmd locale set-app-locales $PKG --locales en
adb shell am force-stop $PKG
cat > "$OUT/demo-settings.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="audio">BOTH</string><boolean name="facecam" value="true" /></map>
XML
adb push "$OUT/demo-settings.xml" /data/local/tmp/demo-settings.xml > /dev/null
adb shell chmod 644 /data/local/tmp/demo-settings.xml
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cat /data/local/tmp/demo-settings.xml > shared_prefs/settings.xml'" || echo "could not preset the demo settings"
adb shell screenrecord --bit-rate 6000000 --time-limit 120 /sdcard/fgs-demo.mp4 &
SR=$!
sleep 2
main; sleep 4
capture RECORD; sleep 8
adb shell cmd statusbar expand-notifications; sleep 5
adb shell cmd statusbar collapse; sleep 1
adb shell input keyevent KEYCODE_HOME; sleep 5
capture STOP; sleep 4
main --es tab library; sleep 4
adb shell pkill -INT screenrecord || true
wait $SR 2>/dev/null; sleep 2
adb pull /sdcard/fgs-demo.mp4 "$OUT/fgs-demo.mp4" > /dev/null && ls -l "$OUT/fgs-demo.mp4" || echo "no demo video"

adb shell ls -l /sdcard/Movies/QuantumRecorder/ /sdcard/Pictures/QuantumRecorder/ || true
adb pull /sdcard/Movies/QuantumRecorder "$OUT/media/" > /dev/null || true
adb pull /sdcard/Pictures/QuantumRecorder "$OUT/media/pictures" > /dev/null || true

COUNT=0
for f in "$OUT"/media/QuantumRecorder/*.mp4 "$OUT"/media/*.mp4; do
  [ -f "$f" ] || continue
  COUNT=$((COUNT + 1))
  echo "== $f"
  ffprobe -v error -show_entries format=duration:stream=codec_type,codec_name,width,height,sample_rate,channels -of compact "$f" | tee -a "$OUT/ffprobe.txt"
  D=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$f" | cut -d. -f1)
  if [ "${D:-0}" -lt 2 ]; then echo "too short: $f"; FAIL=1; fi
  # Decode the whole file to catch broken frames.
  if ! ffmpeg -v error -i "$f" -fps_mode passthrough -f null - 2> "$OUT/decode-$(basename "$f").txt"; then echo "decode failed: $f"; FAIL=1; fi
  # Frame timestamps must only go up.
  ffprobe -v error -select_streams v:0 -show_entries frame=pts_time -of csv=p=0 "$f" | awk 'NR>1 && $1<=p {bad++} {p=$1} END {print "frames:", NR, "out of order:", bad+0; exit (bad>0)}' || FAIL=1
  [ -s "$OUT/decode-$(basename "$f").txt" ] && { echo "decoder warnings in $f:"; head -5 "$OUT/decode-$(basename "$f").txt"; }
done
echo "recordings found: $COUNT"
[ "$COUNT" -ge 3 ] || FAIL=1
ls "$OUT"/media/pictures/*.png > /dev/null 2>&1 || { echo "no screenshot saved"; FAIL=1; }

adb logcat -d > "$OUT/logcat.txt"
APP_PID_LINES=$(grep -E "QRec|RecorderService|InputDispatcher.*(untrusted|blocked)|quantumbilling|AndroidRuntime: (FATAL|Process)|E AndroidRuntime" "$OUT/logcat.txt" | grep -v "cmd locale" | tail -300)
echo "$APP_PID_LINES" > "$OUT/screenshots/../app-log.txt"
grep -E "QRecCore|RecorderService|AndroidRuntime" "$OUT/logcat.txt" | tail -80
exit $FAIL
