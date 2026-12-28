Model files for DaelluTranslate, the Android app. The app downloads them once, checks their SHA-256 and then works offline.

| Files | Model | Author | Licence | Changes |
|---|---|---|---|---|
| `parakeet-*` | [Parakeet TDT 0.6B v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) | NVIDIA | CC-BY-4.0 | ONNX export by k2-fsa, [per-channel int8](https://huggingface.co/zmakra/sherpa-onnx-parakeet-tdt-0.6b-v3-int8pc) by zmakra |
| `whisper-*` | [Whisper large-v3-turbo](https://huggingface.co/openai/whisper-large-v3-turbo) | OpenAI | MIT | ONNX int8 export by k2-fsa |
| `fr-hu-*`, `hu-fr-*` | [opus-mt-fr-hu](https://huggingface.co/Helsinki-NLP/opus-mt-fr-hu), [opus-mt-hu-fr](https://huggingface.co/Helsinki-NLP/opus-mt-hu-fr) | Helsinki-NLP | see the model cards | converted to ONNX and int8 by `android/models/export_opus.py` |
| `language-*.onnx`, `language-tokens.txt` | [Whisper base](https://huggingface.co/openai/whisper-base) | OpenAI | MIT | ONNX int8 export by k2-fsa |
| `language-fr.wav`, `language-hu.wav` | recordings from [FLEURS](https://huggingface.co/datasets/google/fleurs) | Google | CC-BY-4.0 | none |
| `campplus.onnx` | CAM++ speaker embeddings | 3D-Speaker (Alibaba) | Apache-2.0 | ONNX export by k2-fsa |
| `silero_vad.onnx` | [Silero VAD](https://github.com/snakers4/silero-vad) | Silero Team | MIT | none |
