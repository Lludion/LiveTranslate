# DaelluTranslate, the Android app

Native Kotlin app (Jetpack Compose, no web view), French ⇄ Hungarian only. It uses no Google
services and runs entirely on the phone. Made for GrapheneOS; works on any 64-bit ARM phone with
Android 10 or later and about 6 GB of RAM.

## Install

1. On GitHub: **Actions → Android → latest green run → Artifacts → DaelluTranslate-apk**. Unzip it.
2. Copy `DaelluTranslate.apk` to the phone and open it.
   On GrapheneOS, leave **Network** allowed in the install dialog: the first start needs it.
3. Open the app and download the models (1.3 GB, once). It continues where it stopped if interrupted.
4. The app then asks you to remove its network permission: **Permissions → Network → Don't allow**.
   If **Nearby devices** is listed too, turn it off as well. The app does not ask for it: Android 17 gives access to
   the local network to every app that has the internet permission and is not built for Android 17 yet.

Standard Android has no such switch. There the app still makes no connection by itself after the
download, but the system does not enforce it.

## How it differs from the desktop app

| Step | Desktop | Android | Why |
|---|---|---|---|
| Speech recognition | Whisper large-v3-turbo for both languages | one model per language: Cohere Transcribe 2 Nano for French, a Whisper trained further on Hungarian for Hungarian | lighter, more accurate, and neither can slip into a third language |
| Language detection | Whisper's probabilities | a small model that only answers "French or Hungarian?" | it must be known before choosing the model |
| Live preview | yes | no, three dots | only one model runs at a time, and it works on finished sentences |
| Context | none | the Hungarian model can be given this person's last sentence (`Settings.contextLength`) | |
| "⚠ unsure" | low recognition confidence, or language guessed | language guessed | the French model gives no confidence |
| Conversation | lost when the app closes | kept in the app's private storage until "New conversation" (`ConversationStore`) | |
| Parameters | in the code | adjustable in the settings screen (`Settings`, `Tuning`) | |
| Microphone off mid-sentence | the sentence is lost | it is finished | |
| Other languages, session logs | yes | no | not needed |

Voice detection, speaker matching, text clean-up, Opus-MT and all other parameters are the same: see
[ARCHITECTURE.md](ARCHITECTURE.md).

## Measured (December 2026)

Share of words wrong on FLEURS recordings, with the files used on the phone:

| | French | Hungarian |
|---|---|---|
| Parakeet, whole sentences (60 per language) | 4.8 % | 15.8 % |
| Whisper, whole sentences (60 per language) | 6.5 % | 16.9 % |
| Parakeet, short phrases between pauses (18 / 30) | 31 % | 27 % |
| Canary 1B v2, short phrases | 26 % | 26 % |
| Parakeet after a recording in the right language, short phrases | 38-48 % | 26 % |

- Whole read sentences hide the problem: in real conversations on a Pixel, Whisper was much better than
  Parakeet. Canary invents plausible sentences when it does not understand.
- sherpa-onnx stops Whisper after 6 tokens per second by default, which cuts off Hungarian: the app uses 20.
- Translation: the int8 models share 96 % (FR → HU) and 99 % (HU → FR) of their words with the original
  models, on 10 sentences each.
- `android/models/compare.py` and the "Speech comparison" workflow repeat these measurements.

## Code

```
android/
  core/      everything that does not need Android, tested on a normal computer
    Segmenter, Diarizer, TextFix, Engine    ports of desktop/pipeline.py and textfix.py
    SentencePiece, BeamSearch, OrtMarian, OpusTranslator    runs the Opus-MT models
  app/
    ModelStore       the download, and the check that network access is off (only class using the network)
    SpeechModels     the French model, voice detection and voice prints, through sherpa-onnx
    WhisperCpp, src/main/cpp    the detector and the Hungarian model, through whisper.cpp
    Microphone, AppViewModel, MainActivity, ui/
  models/    prepares the model files (Python, runs on GitHub)
```

**Network check.** GrapheneOS tells an app that its internet permission is still granted after you
removed it, so the app cannot simply ask. It tries to create a socket instead, which fails when
access is off. The socket is never connected.

**One model at a time.** `Engine` has a single worker thread: voice print, detector, recognition and
translation follow each other (`EngineTest` checks it). Only the tiny voice detector (Silero, 2 MB) runs on the
audio thread, because it has to hear when somebody starts speaking.

## Build

GitHub does everything, nothing needs to be installed:

- `android.yml` runs the tests, builds the APK, then runs the complete pipeline on an emulated phone
  with real recordings. Put `[screenshots]` in the commit message to refresh the pictures in `docs/`.
- `android-models.yml` converts the models, checks them against the originals, and publishes them as
  the [models-v1](../../../releases/tag/models-v1) release, from which the app downloads them.
  Their checksums are built into the APK. When changing a model, raise `MODELS_TAG` in both
  workflows and in `app/build.gradle.kts`, so that already installed apps keep working.

With Android Studio: open the `android/` folder. From the command line:
`cd android`, then `gradlew.bat :core:test :app:assembleRelease`.

**Signing.** Android only installs an update signed with the same key as the installed app. By
default that is `app/public.keystore`, which anyone can read in this repository: fine for your own
phone, not for giving the app to others. To use a private key, make one
(`keytool -genkeypair -keystore my.keystore -alias livetranslate -keyalg RSA -keysize 4096 -validity 20000`)
and add these repository secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS`. Switching keys means uninstalling the app once.

## Licences

The models and their licences are listed in [`android/models/NOTICE.md`](../android/models/NOTICE.md).
The original LiveTranslate repository has no licence file. Its author, Daetheys, has given permission for
this fork (December 2026).
