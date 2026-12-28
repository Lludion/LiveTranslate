#!/usr/bin/env bash
# Collects every model the Android app needs into one folder (~2.3 GB, needs ~6 GB while running):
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
PARAKEET=https://huggingface.co/zmakra/sherpa-onnx-parakeet-tdt-0.6b-v3-int8pc/resolve/e0cf043653029d16118db676663f01c715b36dbc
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

if missing parakeet/; then
mkdir -p "$M/parakeet"
echo "Speech recognition: Parakeet TDT 0.6B v3 (per-channel int8, which keeps Hungarian accuracy)"
for f in encoder.onnx encoder.weights decoder.onnx joiner.onnx tokens.txt; do get "$PARAKEET/$f" "$M/parakeet/$f"; done
fi

if missing whisper/; then
mkdir -p "$M/whisper"
echo "Speech recognition, optional: Whisper large-v3-turbo int8"
get "$SHERPA/asr-models/sherpa-onnx-whisper-turbo.tar.bz2" "$OUT/whisper.tar.bz2"
tar -xjf "$OUT/whisper.tar.bz2" -C "$OUT"
mv "$OUT"/sherpa-onnx-whisper-turbo/turbo-encoder.int8.onnx "$M/whisper/encoder.onnx"
mv "$OUT"/sherpa-onnx-whisper-turbo/turbo-decoder.int8.onnx "$M/whisper/decoder.onnx"
mv "$OUT"/sherpa-onnx-whisper-turbo/turbo-tokens.txt "$M/whisper/tokens.txt"
rm -r "$OUT/whisper.tar.bz2" "$OUT/sherpa-onnx-whisper-turbo"
fi

if missing language/; then
echo "French or Hungarian by ear: Whisper base, and one recording per language"
mkdir -p "$M/language"
get "$SHERPA/asr-models/sherpa-onnx-whisper-base.tar.bz2" "$OUT/base.tar.bz2"
tar -xjf "$OUT/base.tar.bz2" -C "$OUT"
mv "$OUT"/sherpa-onnx-whisper-base/base-encoder.int8.onnx "$M/language/encoder.onnx"
mv "$OUT"/sherpa-onnx-whisper-base/base-decoder.int8.onnx "$M/language/decoder.onnx"
mv "$OUT"/sherpa-onnx-whisper-base/base-tokens.txt "$M/language/tokens.txt"
rm -r "$OUT/base.tar.bz2" "$OUT/sherpa-onnx-whisper-base"
python primers.py "$M/language"
fi

python manifest.py "$OUT"
