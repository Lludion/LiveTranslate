#!/usr/bin/env bash
# Collects every model the Android app needs into one folder (~1.2 GB, needs ~4 GB while running):
#
#     pip install -r requirements.txt && ./build.sh out
#
# In a hurry or adding one model? Put the published models.json in out/published.json first: only
# what it does not list is prepared.
#
# out/models/   the folder layout used on the phone
# out/release/  the same files, flat, plus models.json: what gets uploaded to a GitHub release
set -euo pipefail
cd "$(dirname "$0")"
OUT=${1:-out}
M=$OUT/models
SHERPA=https://github.com/k2-fsa/sherpa-onnx/releases/download
HF=https://huggingface.co
get() { echo "- $2"; curl -fsSL --retry 5 --retry-all-errors -o "$2" "$1"; }

# Files already published (out/published.json, see android-models.yml) are not made again.
missing() { ! grep -q "\"path\": \"$1" "$OUT/published.json" 2>/dev/null; }

mkdir -p "$M"

if missing fr-hu/; then
echo "Translation: Opus-MT"
mkdir -p "$M"/{fr-hu,hu-fr}
python export_opus.py Helsinki-NLP/opus-mt-fr-hu "$M/fr-hu" --check \
    "Bonjour ! " "Tu as bien dormi ?" "Merci beaucoup." "Où sont les toilettes, s'il vous plaît ?" \
    "On part vers huit heures pour la gare." "Je ne comprends pas ce que vous dites." \
    "Combien ça coûte ?" "Il fait très froid ce matin, prends ton manteau." \
    "Est-ce que tu peux m'aider à porter cette valise ?" "Nous cherchons un bon restaurant près d'ici."
python export_opus.py Helsinki-NLP/opus-mt-hu-fr "$M/hu-fr" --check \
    "Jó reggelt!" "Jól aludtál?" "Köszönöm szépen." "Elnézést, hol van a mosdó?" \
    "Nyolc óra körül indulunk a pályaudvarra." "Nem értem, amit mond." \
    "Mennyibe kerül?" "Ma reggel nagyon hideg van, vedd fel a kabátodat." \
    "Tudnál segíteni vinni ezt a bőröndöt?" "Szerintem jobb lenne fél nyolckor, mert sok a forgalom."
fi

if missing silero_vad.onnx; then
echo "Voice detection and speaker recognition"
get "$SHERPA/asr-models/silero_vad.onnx" "$M/silero_vad.onnx"
get "$SHERPA/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx" "$M/campplus.onnx"
fi

if missing detector/; then
echo "French or Hungarian? ECAPA-TDNN"
python export_detector.py "$M/detector"
fi

if missing cohere-nano/; then
echo "French speech: Cohere Transcribe 2 Nano int8"
mkdir -p "$M/cohere-nano"
hf download Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8 --include "*.onnx*" --include tokens.txt --local-dir "$OUT/cohere"
python fix_cohere.py "$OUT/cohere/decoder.onnx" "$M/cohere-nano/decoder.onnx"
mv "$OUT"/cohere/encoder.onnx* "$OUT/cohere/tokens.txt" "$M/cohere-nano/"
fi

if missing whisper-hu-small/; then
echo "Hungarian speech: Whisper small, trained further on Hungarian"
mkdir -p "$M/whisper-hu-small"
get "$HF/sarpba/whisper-hu-small-finetuned-GGML/resolve/main/ggml-whisper-hu-small-finetuned-q8_0.bin" "$M/whisper-hu-small/model.bin"
fi

python manifest.py "$OUT"
