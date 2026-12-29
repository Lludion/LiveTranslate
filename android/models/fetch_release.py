"""Rebuilds the phone's models folder from the GitHub release, and adds one recording per language.

    python fetch_release.py https://github.com/Lludion/LiveTranslate/releases/download/models-v1 out
"""
import csv
import hashlib
import io
import json
import os
import sys
import tarfile
import urllib.request

import soundfile as sf

url, out = sys.argv[1:3]
for f in json.load(urllib.request.urlopen(f"{url}/models.json"))["files"]:
    if f["path"].split("/")[0] in ("language", "whisper", "cohere", "parakeet", "whisper-hu"):  # not used by the tests
        continue
    path = os.path.join(out, f["path"])
    os.makedirs(os.path.dirname(path), exist_ok=True)
    urllib.request.urlretrieve(f"{url}/{f['asset']}", path)
    with open(path, "rb") as h:
        assert hashlib.file_digest(h, "sha256").hexdigest() == f["sha256"], f["path"]
    print("ok", f["path"])

for lang in ("fr_fr", "hu_hu"):
    base = f"https://huggingface.co/datasets/google/fleurs/resolve/main/data/{lang}/"
    table = urllib.request.urlopen(base + "test.tsv").read().decode()
    text = {r[1]: r[2] for r in csv.reader(io.StringIO(table), delimiter="\t", quoting=csv.QUOTE_NONE)}
    with urllib.request.urlopen(base + "audio/test.tar.gz") as r, tarfile.open(fileobj=r, mode="r|gz") as tar:
        for m in tar:
            name = os.path.basename(m.name)
            if m.isfile() and name in text:
                audio, rate = sf.read(io.BytesIO(tar.extractfile(m).read()))
                sf.write(os.path.join(out, f"{lang[:2]}.wav"), audio, rate, subtype="PCM_16")
                print(lang, text[name])
                break
