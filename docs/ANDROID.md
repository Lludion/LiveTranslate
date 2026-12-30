# DaelluTranslate, the Android app

Native Kotlin app (Jetpack Compose, no web view), French ⇄ Hungarian only. It uses no Google
services and runs entirely on the phone. Made for GrapheneOS; works on any 64-bit ARM phone with
Android 10 or later and about 8 GB of RAM.

## Install

1. On GitHub: **Actions → Android → latest green run (or Run workflow, to build a new one) → Artifacts → DaelluTranslate-apk**. Unzip it.
2. Copy `DaelluTranslate.apk` to the phone and open it.
   On GrapheneOS, leave **Network** allowed in the install dialog: the first start needs it.
3. Open the app and download the models (about 1.2 GB, once). It continues where it stopped if interrupted.
4. The app then asks you to remove its network permission: **Permissions → Network → Don't allow**.
   If **Nearby devices** is listed too, turn it off as well. The app does not ask for it: Android 17 gives access to
   the local network to every app that has the internet permission and is not built for Android 17 yet.

**More French models.** The settings offer bigger ones. Tapping one downloads it at once; if the network is off, the app
says where to allow it and starts by itself when you come back. They stay on the phone until you delete them there.

Standard Android has no such switch. There the app still makes no connection by itself after the
download, but the system does not enforce it.

## How it differs from the desktop app

| Step | Desktop | Android | Why |
|---|---|---|---|
| Speech recognition | Whisper large-v3-turbo for both languages | one model per language: Cohere Transcribe 2 Nano for French, a Whisper trained further on Hungarian for Hungarian | lighter, more accurate, and neither can slip into a third language |
| Language detection | Whisper's probabilities | a small model that only answers "French or Hungarian?" | it must be known before choosing the model |
| Live preview | yes | no, three dots | only one model runs at a time, and it works on finished sentences |
| Context | none | the Hungarian model can be given this person's last sentence (`Settings.contextLength`) | |
| Wrong language | corrected from the speaker's usual language | the same (guesses no longer count as usual), plus a French / Auto / Hungarian switch and "This was French" under each recent sentence | short words in a room with echo are told apart only 80 to 90 % of the time |
| Speech without text | ignored | a line says so | a broken model must not look like silence |
| "⚠ unsure" | low recognition confidence, or language guessed | language guessed | the French model gives no confidence |
| Conversation | lost when the app closes | kept in the app's private storage until "New conversation" (`ConversationStore`) | |
| Parameters | in the code | adjustable in the settings screen (`Settings`, `Tuning`) | |
| Microphone off mid-sentence | the sentence is lost | it is finished | |
| Other languages, session logs | yes | no | not needed |

Voice detection, speaker matching, text clean-up, Opus-MT and all other parameters are the same: see
[ARCHITECTURE.md](ARCHITECTURE.md).

## Measured (December 2026)

Share of words wrong, with the engines and files used on the phone. Everyday: 100 Common Voice sentences, also with
noise and echo added; long: 40 FLEURS sentences. All are read aloud, which is easier than a real conversation.

| | Everyday | Noisy | Long |
|---|---|---|---|
| **French: Cohere Transcribe 2 Nano** | 5.9 % | 8.8 % | 4.4 % |
| French: FastConformer (NVIDIA) | 4.1 % | 9.5 % | 10.1 % |
| French: Parakeet TDT 0.6B v3 | 3.8 % | 11.6 % | 6.0 % |
| **Hungarian: Whisper small, Hungarian fine-tune** | 17.5 % | 35.5 % | 18.2 % |
| Hungarian: Whisper turbo, Hungarian fine-tune | 16.0 % | 31.3 % | 14.5 % |
| Hungarian: Whisper base, Hungarian fine-tune | 18.3 % | 44.0 % | 23.2 % |
| Hungarian: Parakeet TDT 0.6B v3 | 19.7 % | 40.5 % | 16.7 % |

| French / Hungarian told apart | Whole sentence | First 3 s | First 1.5 s |
|---|---|---|---|
| **ECAPA-TDNN (VoxLingua107)** | 98 % / 98 % | 99 % / 97 % | 94 % / 86 % |
| Whisper base, everyday sentences | 99 % / 93 % | | 98 % / 67 % |

| Seconds per sentence on a 4-core ARM server | 5 s of speech | 12 s |
|---|---|---|
| Cohere Transcribe 2 Nano (French) | 0.17 | 0.38 |
| Parakeet | 0.19 | 0.41 |
| **Whisper small, Hungarian fine-tune** | 0.79 | 2.10 |
| Whisper turbo as in version 0.1.8, too slow on a Pixel 6 | 2.35 | 5.12 |
| Whisper turbo, Hungarian fine-tune | 2.78 | 5.96 |

French models offered in the settings, on 28 short sentences read by two synthetic voices, with room echo added (2 threads
of a PC; the memory is that of the test program). Most "errors" are numbers written differently, or a lone "Oui." or "D'accord.":

| | Words wrong | Time for 110 s of speech | Memory | Text checked on a Pixel-like processor |
|---|---|---|---|---|
| **Cohere Transcribe 2 Nano** (default) | 4.0 % | 12.3 s | 0.7 GB | yes |
| Parakeet Ultra | 5.7 % | 11.7 s | 0.9 GB | yes |
| Cohere Transcribe, first version | 6.9 % | 28.0 s | 3.4 GB | yes |
| Parakeet v3 | 8.0 % | 21.7 s | 1.1 GB | yes, in use since 0.1.8 |
| Cohere Transcribe 2 | not tested | | 2.5 GB according to its author | **no** |

Voice detection, 100 short phrases with loud echo and noise: Silero 4 heard 80, Silero 5 (used since 0.1.17) 98 to 100,
TEN VAD 2. In a quiet room both versions of Silero hear all.

- sherpa-onnx cannot use the Pixel's graphics processor: everything runs on the CPU.
- The large Hungarian model is slightly better, but no faster than the version that was too slow on the phone.
  Its q5 file is three times slower still.
- Whisper listens to 30 s whatever it is given. Cutting that to a fixed 15 s ruins long sentences (29.5 % wrong);
  the length of the speech plus 5 s loses nothing (`WhisperCpp.MARGIN`).
- An unrelated previous sentence as context barely disturbs the small Hungarian model (17.5 to 18.0 %), but
  the large one a lot (31.3 to 44.8 % in noise). Whether real context helps is not measured: `contextLength` is 0 by default.
- **ARM processors differ.** Version 0.1.14 never wrote French on a Pixel 6: ONNX Runtime 1.28 (inside sherpa-onnx 2.0.4)
  computes 8-bit `MatMulNBits` wrongly on processors with dot product instructions but without `i8mm`. PCs and
  GitHub's ARM machines do not show it. `models/fix_cohere.py` avoids the operation. Check every new model's *text*
  on such a processor: `qemu-aarch64-static -cpu cortex-a76` with the aarch64 wheels of sherpa-onnx or onnxruntime.
- Parakeet slips into English, Russian or Spanish on short phrases and cannot be limited.
- Translation: the int8 models share 96 % (FR → HU) and 99 % (HU → FR) of their words with the original
  models, on 10 sentences each.

## Code

```
android/
  core/      everything that does not need Android, tested on a normal computer
    VoiceContext    feeds the voice detector
    Segmenter, Diarizer, TextFix, Engine    ports of desktop/pipeline.py and textfix.py
    SentencePiece, BeamSearch, OrtMarian, OpusTranslator    runs the Opus-MT models
  app/
    ModelStore       the download, and the check that network access is off (only class using the network)
    Models           the speech models to choose from (settings), and the fixed ones
    SpeechModels     the chosen sherpa-onnx models, voice detection and voice prints, through sherpa-onnx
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

GitHub builds the APK, nothing needs to be installed. Nothing starts by itself: Actions is used by hand, sparingly, and only
for builds.

- `android.yml` runs the tests, builds the APK, then runs the complete pipeline on an emulated phone
  with real recordings. It only runs when "emulator" is ticked, and refreshes the pictures in `docs/`.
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
