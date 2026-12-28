"""Lists out/models in out/release/models.json (size + SHA-256) and hard-links the files next to it
under flat names, because GitHub release assets cannot have folders."""
import hashlib
import json
import os
import sys

TEST_ONLY = {"reference.tsv"}

out = sys.argv[1]
models, release = os.path.join(out, "models"), os.path.join(out, "release")
os.makedirs(release, exist_ok=True)
files = []
if os.path.exists(os.path.join(out, "published.json")):
    files = [{k: f[k] for k in ("path", "asset", "bytes", "sha256")}
             for f in json.load(open(os.path.join(out, "published.json")))["files"]]
known = {f["path"] for f in files}
for folder, _, names in sorted(os.walk(models)):
    for name in sorted(names):
        if name in TEST_ONLY:
            continue
        full = os.path.join(folder, name)
        path = os.path.relpath(full, models).replace(os.sep, "/")
        assert path not in known, f"{path} is already published"
        with open(full, "rb") as f:
            sha = hashlib.file_digest(f, "sha256").hexdigest()
        asset = path.replace("/", "-")
        target = os.path.join(release, asset)
        if os.path.exists(target):
            os.remove(target)
        os.link(full, target)
        files.append({"path": path, "asset": asset, "bytes": os.path.getsize(full), "sha256": sha})
with open(os.path.join(release, "models.json"), "w") as f:
    json.dump({"files": files}, f, indent=1)
print(round(sum(f["bytes"] for f in files) / 1e6), "MB in", len(files), "files,", len(files) - len(known), "new")
