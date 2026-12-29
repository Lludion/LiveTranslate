Model files for DaelluTranslate, the Android app. The app downloads them once, checks their SHA-256 and then works offline.

| Files | Model | Author | Licence | Changes |
|---|---|---|---|---|
| `detector-*` | [ECAPA-TDNN, VoxLingua107](https://huggingface.co/speechbrain/lang-id-voxlingua107-ecapa) | SpeechBrain | Apache-2.0 | converted to ONNX by `android/models/export_detector.py`, keeping only French and Hungarian |
| `cohere-nano-*` | [Cohere Transcribe 2 Nano](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano) | Cohere | Apache-2.0 | [ONNX int8](https://huggingface.co/Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8) by Sporer, part of the decoder stored as floats by `android/models/fix_cohere.py` |
| `whisper-hu-small-*` | [whisper-hu-small-finetuned](https://huggingface.co/sarpba/whisper-hu-small-finetuned) | sarpba, from OpenAI's Whisper small | Apache-2.0 / MIT | [GGML q8](https://huggingface.co/sarpba/whisper-hu-small-finetuned-GGML) by sarpba |
| `whisper-hu-model.bin` | [whisper-hu-large-v3-turbo-finetuned](https://huggingface.co/sarpba/whisper-hu-large-v3-turbo-finetuned) | sarpba, from OpenAI's Whisper large-v3-turbo | MIT | [GGML q8](https://huggingface.co/sarpba/whisper-hu-large-v3-turbo-finetuned-GGML) by sarpba |
| `parakeet-*` | [Parakeet TDT 0.6B v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) | NVIDIA | CC-BY-4.0 | ONNX export by k2-fsa, [per-channel int8](https://huggingface.co/zmakra/sherpa-onnx-parakeet-tdt-0.6b-v3-int8pc) by zmakra |
| `whisper-*` | [Whisper large-v3-turbo](https://huggingface.co/openai/whisper-large-v3-turbo) | OpenAI | MIT | ONNX int8 export by k2-fsa |
| `fr-hu-*`, `hu-fr-*` | [opus-mt-fr-hu](https://huggingface.co/Helsinki-NLP/opus-mt-fr-hu), [opus-mt-hu-fr](https://huggingface.co/Helsinki-NLP/opus-mt-hu-fr) | Helsinki-NLP | see the model cards | converted to ONNX and int8 by `android/models/export_opus.py` |
| `language-*.onnx`, `language-tokens.txt` | [Whisper base](https://huggingface.co/openai/whisper-base) | OpenAI | MIT | ONNX int8 export by k2-fsa |
| `language-fr.wav`, `language-hu.wav` | recordings from [FLEURS](https://huggingface.co/datasets/google/fleurs) | Google | CC-BY-4.0 | none |
| `campplus.onnx` | CAM++ speaker embeddings | 3D-Speaker (Alibaba) | Apache-2.0 | ONNX export by k2-fsa |
| `silero_vad.onnx` | [Silero VAD](https://github.com/snakers4/silero-vad) | Silero Team | MIT | none |

`whisper-encoder/decoder/tokens`, `language-*` and `cohere-encoder/decoder/tokens` are only used by app versions up to 0.1.14.
