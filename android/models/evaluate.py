"""Measures word error rate and speed of the phone's speech models on real recordings (FLEURS test set).

    python evaluate.py out/models 60        # recordings per language

Uses sherpa-onnx with the same settings as the app. Speed is that of this computer, not of a phone.
"""
import csv
import io
import os
import re
import sys
import tarfile
import time
import unicodedata
import urllib.request

import sherpa_onnx
import soundfile as sf

models, count = sys.argv[1], int(sys.argv[2])


def words(text):
    return re.findall(r"\w+", unicodedata.normalize("NFC", text).lower())


def distance(a, b):
    row = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        prev, row[0] = row[0], i
        for j, y in enumerate(b, 1):
            prev, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, prev + (x != y))
    return row[-1]


def clips(lang):
    """(audio, text) pairs, streamed so that only the start of the archive is downloaded."""
    base = f"https://huggingface.co/datasets/google/fleurs/resolve/main/data/{lang}/"
    table = urllib.request.urlopen(base + "test.tsv").read().decode()
    text = {r[1]: r[2] for r in csv.reader(io.StringIO(table), delimiter="\t", quoting=csv.QUOTE_NONE)}
    seen = set()
    with urllib.request.urlopen(base + "audio/test.tar.gz") as r, tarfile.open(fileobj=r, mode="r|gz") as tar:
        for m in tar:
            t = text.get(os.path.basename(m.name))
            if not m.isfile() or not t or t in seen:  # several people read the same sentence
                continue
            seen.add(t)
            audio, rate = sf.read(io.BytesIO(tar.extractfile(m).read()), dtype="float32")
            assert rate == 16000
            yield audio, t
            if len(seen) == count:
                return


def parakeet():
    p = f"{models}/parakeet"
    return sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=f"{p}/encoder.onnx", decoder=f"{p}/decoder.onnx", joiner=f"{p}/joiner.onnx",
        tokens=f"{p}/tokens.txt", model_type="nemo_transducer", num_threads=4)


def whisper():
    p = f"{models}/whisper"
    return sherpa_onnx.OfflineRecognizer.from_whisper(
        encoder=f"{p}/encoder.onnx", decoder=f"{p}/decoder.onnx", tokens=f"{p}/tokens.txt", language="", num_threads=4)


data = {lang: list(clips(lang)) for lang in ("fr_fr", "hu_hu")}
print("| Model | Language | Word error rate | Seconds of work per second of speech |\n|---|---|---|---|")
for name, load in (("Parakeet v3", parakeet), ("Whisper turbo", whisper)):
    rec = load()
    for lang, pairs in data.items():
        errors = total = 0
        speech = work = 0.0
        examples = []
        for audio, text in pairs:
            t0 = time.perf_counter()
            s = rec.create_stream()
            if name.startswith("Whisper"):
                s.set_option("language_candidates", "fr,hu")
            s.accept_waveform(16000, audio)
            rec.decode_stream(s)
            work += time.perf_counter() - t0
            speech += len(audio) / 16000
            errors += distance(words(text), words(s.result.text))
            total += len(words(text))
            examples.append((text, s.result.text))
        print(f"| {name} | {lang[:2]} | {errors / total:.1%} | {work / speech:.2f} |", flush=True)
        for text, got in examples[:3]:
            print(f"  ref: {text}\n  got: {got}", file=sys.stderr)
