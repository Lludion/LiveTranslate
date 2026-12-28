"""Saves one short recording per language, played to Parakeet before a phrase to impose the language."""
import csv
import io
import os
import sys
import tarfile
import urllib.request

import soundfile as sf

for lang, name in (("fr", "fr_fr"), ("hu", "hu_hu")):
    base = f"https://huggingface.co/datasets/google/fleurs/resolve/main/data/{name}/"
    table = urllib.request.urlopen(base + "dev.tsv").read().decode()
    text = {r[1]: r[2] for r in csv.reader(io.StringIO(table), delimiter="\t", quoting=csv.QUOTE_NONE)}
    clips, seen = [], set()
    with urllib.request.urlopen(base + "audio/dev.tar.gz") as r, tarfile.open(fileobj=r, mode="r|gz") as tar:
        for m in tar:
            t = text.get(os.path.basename(m.name))
            if not m.isfile() or not t or t in seen:
                continue
            audio, rate = sf.read(io.BytesIO(tar.extractfile(m).read()), dtype="float32")
            if len(audio) > 20 * rate:
                continue
            seen.add(t)
            clips.append((audio, t))
            if len(clips) == 8:
                break
    audio, t = max((c for c in clips if len(c[0]) < 7 * 16000), key=lambda c: len(c[0]))
    sf.write(os.path.join(sys.argv[1], f"{lang}.wav"), audio, 16000, subtype="PCM_16")
    print(lang, round(len(audio) / 16000, 1), "s:", t)
