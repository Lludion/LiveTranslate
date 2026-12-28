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

Standard Android has no such switch. There the app still makes no connection by itself after the
download, but the system does not enforce it.

## How it differs from the desktop app

| Step | Desktop | Android | Why |
|---|---|---|---|
| Speech recognition | Whisper large-v3-turbo | Parakeet TDT 0.6B v3; Whisper turbo as an option in the settings | Whisper is too slow for live use on a phone, and not more accurate here |
| Language detection | Whisper's probabilities | read from the recognised words (`LanguageId`); when in doubt, a small Whisper decides by ear between French and Hungarian | Parakeet does not report the language |
| "⚠ unsure" | low recognition confidence, or language guessed | language guessed | the library does not expose the confidence |
| Imposing a language | Whisper's setting | a recording in that language is played to Parakeet first, and its text cut off (`ParakeetRecognizer`) | Parakeet has no language setting: on short phrases it slips into English, Swedish or even Russian |
| Conversation | lost when the app closes | kept in the app's private storage until "New conversation" (`ConversationStore`) | |
| Parameters | in the code | adjustable in the settings screen (`Settings`, `Tuning`) | |
| Subtitle-credit filter | always | Whisper only | Parakeet does not invent these sentences |
| Microphone off mid-sentence | the sentence is lost | it is finished | |
| Other languages, session logs | yes | no | not needed |

Voice detection, speaker matching, text clean-up, Opus-MT and all other parameters are the same: see
[ARCHITECTURE.md](ARCHITECTURE.md).

## Measured (2026-12-28)

60 real recordings per language (FLEURS test set), with the exact files used on the phone, 4 threads
on a GitHub server. A phone is slower.

| Speech model | Download | Words wrong, French | Words wrong, Hungarian | Work per second of speech |
|---|---|---|---|---|
| Parakeet v3 (default) | part of the 1.3 GB | 4.8 % | 15.8 % | 0.15 s |
| Whisper large-v3-turbo int8 | + 1.0 GB | 6.5 % | 16.9 % | 0.4 s |

- Numbers written as digits and compound words split differently count as errors, for both models.
- [LOW_MEMORY.md](LOW_MEMORY.md) reports 9 % for Whisper turbo. That was on 5 recordings per language,
  with a different int8 version and beam search, which sherpa-onnx does not offer for Whisper.
- Translation: the int8 models used on the phone share 96 % (FR → HU) and 99 % (HU → FR) of their words
  with the original models, on 10 sentences each.
- Not measured yet: speed on a real phone, and accuracy on real conversations (noise, accents, distance).

## Code

```
android/
  core/      everything that does not need Android, tested on a normal computer
    Segmenter, Diarizer, TextFix, Engine    ports of desktop/pipeline.py and textfix.py
    LanguageId                              French or Hungarian, from the text
    SentencePiece, BeamSearch, OrtMarian, OpusTranslator    runs the Opus-MT models
  app/
    ModelStore       the download, and the check that network access is off (only class using the network)
    SpeechModels     Parakeet, Whisper, voice detection and voice prints, through sherpa-onnx
    Microphone, AppViewModel, MainActivity, ui/
  models/    prepares the model files (Python, runs on GitHub)
```

**Network check.** GrapheneOS tells an app that its internet permission is still granted after you
removed it, so the app cannot simply ask. It tries to create a socket instead, which fails when
access is off. The socket is never connected.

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
