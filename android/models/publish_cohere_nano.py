"""Adds the repaired French model (cohere-nano/, see fix_cohere.py) to the release, from the files already there.

    python publish_cohere_nano.py https://github.com/OWNER/REPO/releases/download/models-v1 work_folder

Leaves the files to upload in work_folder/release, or nothing when it is already published. The encoder is
unchanged, so its published file is used again.
"""
import hashlib
import json
import os
import subprocess
import sys
import urllib.request

url, work = sys.argv[1:]
old, release = os.path.join(work, "old"), os.path.join(work, "release")
os.makedirs(old, exist_ok=True)
os.makedirs(release, exist_ok=True)
models = json.load(urllib.request.urlopen(f"{url}/models.json"))
published = {f["path"]: f for f in models["files"]}
if "cohere-nano/decoder.onnx" in published:
    sys.exit(print("Already published"))


def sha256(path):
    with open(path, "rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


for name in ("decoder.onnx", "decoder.onnx.data"):
    f = published[f"cohere/{name}"]
    urllib.request.urlretrieve(f"{url}/{f['asset']}", os.path.join(old, name))
    assert sha256(os.path.join(old, name)) == f["sha256"], name
new = os.path.join(work, "new")
os.makedirs(new, exist_ok=True)
fix = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fix_cohere.py")
subprocess.run([sys.executable, fix, os.path.join(old, "decoder.onnx"), os.path.join(new, "decoder.onnx")], check=True)

for name in ("encoder.onnx", "encoder.onnx.data", "tokens.txt"):
    models["files"].append({**published[f"cohere/{name}"], "path": f"cohere-nano/{name}"})
for name in ("decoder.onnx", "decoder.onnx.data"):
    path = os.path.join(release, f"cohere-nano-{name}")
    os.replace(os.path.join(new, name), path)
    models["files"].append({"path": f"cohere-nano/{name}", "asset": os.path.basename(path),
                            "bytes": os.path.getsize(path), "sha256": sha256(path)})
with open(os.path.join(release, "models.json"), "w") as f:
    json.dump(models, f, indent=1)
print("To publish:", sorted(os.listdir(release)))
