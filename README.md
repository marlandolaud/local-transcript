# Transcript (local Android speech-to-text)

Live mic → text, fully on-device (Vosk). The app has **no INTERNET permission**, so audio can't leave the phone.

- Big Start/Stop button, words stream in as you talk (grey = still being decided)
- **Copy** puts the full transcript on the clipboard; text is also long-press selectable
- Transcript survives closing the app until you hit **Clear**
- Records the mic in **stereo and keeps the louder channel**, so one blocked or faulty mic (seen on a Pixel 9,
  whose mono capture used a dead bottom mic) doesn't silence the app

## Use as a keyboard (dictate into any app)

Transcript is also a **voice keyboard**, so you can dictate straight into any text field (messages, notes, email),
still fully offline.

1. Open Transcript → **Set up keyboard** → turn on **Transcript voice**.
2. In any app, tap your keyboard's **mic key** (Gboard picks the voice keyboard automatically). You can also pick
   *Transcript voice* from the keyboard switcher.
3. Tap the big mic and talk. Words appear underlined while still being decided, then firm up at each pause.
4. Tap stop: the last words land and your normal keyboard comes back.

The left key returns to your keyboard without finishing (unfinished words are dropped), and the right key is
backspace (hold it to keep deleting). If the microphone isn't allowed yet, tapping the mic opens the app to ask.
Keyboard dictation goes only into the field; it isn't added to the app's saved transcript.

## Build on Linux (CPU is fine)

Requirements: JDK 17 and the Android SDK (easiest: install Android Studio).

```bash
cd LocalTranscript
./setup-model.sh                 # downloads the ~128 MB lgraph model into assets
gradle wrapper --gradle-version 8.9   # one-time, or just open the folder in Android Studio
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

Install: plug in your phone with USB debugging on, then `adb install -r app/build/outputs/apk/release/app-release.apk`,
or copy the APK to the phone and open it (allow "install unknown apps").

## Smaller model
`MODEL=vosk-model-small-en-us-0.15 ./setup-model.sh` → ~40 MB and a smaller APK, but noticeably less accurate.

## Tests

```bash
./gradlew :audio-core:check          # unit + Vosk integration tests, JaCoCo (fails under 90% lines)
./gradlew :audio-core:pitest         # mutation testing of the audio code
./gradlew :app:createDebugCoverageReport   # on-device tests (real mic + UI Automator end-to-end) with coverage
```

The on-device suite needs a phone or emulator. On an emulator give it ≥3 GB RAM (the large model is big)
and set `adb shell settings put global hide_error_dialogs 1`.
