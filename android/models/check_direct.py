"""Checks app/src/main/assets/direct-models.json against Hugging Face without downloading the big files.

    python check_direct.py ../app/src/main/assets/direct-models.json        (needs onnx)

- Every file must still be there with the size and SHA-256 that the app will check.
- A model whose graph uses 8-bit MatMulNBits is taken off the list: ONNX Runtime 1.28 computes it wrongly on the
  Pixel 6's processor (docs/ANDROID.md, "ARM processors differ").
"""
import hashlib
import json
import sys
import urllib.request

import onnx

SITE = "https://huggingface.co/"
SMALL = 20_000_000  # downloaded entirely


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def headers(url):
    """Hugging Face gives the size and SHA-256 of a big file before it redirects to its storage."""
    try:
        return urllib.request.build_opener(NoRedirect).open(urllib.request.Request(url, method="HEAD")).headers
    except urllib.error.HTTPError as e:
        if e.code not in (301, 302, 307, 308):
            raise
        return e.headers


def nodes(graph):
    for node in graph.node:
        yield node
        for a in node.attribute:
            for g in ([a.g] if a.type == onnx.AttributeProto.GRAPH else a.graphs):
                yield from nodes(g)


path = sys.argv[1]
with open(path) as f:
    models = json.load(f)
bad = set()
for f in models["files"]:
    url, folder = SITE + f["asset"], f["path"].split("/")[0]
    try:
        if f["bytes"] <= SMALL:
            data = urllib.request.urlopen(url).read()
            size, sha = len(data), hashlib.sha256(data).hexdigest()
            if f["path"].endswith(".onnx"):
                bits = sorted({(a.i, node.op_type) for node in nodes(onnx.load_from_string(data).graph)
                               for a in node.attribute if node.op_type == "MatMulNBits" and a.name == "bits"})
                print("RESULT", f["path"], bits or "no MatMulNBits")
                if any(b == 8 for b, _ in bits):
                    bad.add(folder)
        else:
            h = headers(url)
            size, sha = int(h["X-Linked-Size"]), h["X-Linked-ETag"].strip('"')
    except Exception as e:
        print("RESULT", f["path"], "cannot be checked:", repr(e))
        bad.add(folder)
        continue
    ok = size == f["bytes"] and sha == f["sha256"]
    print("RESULT", f["path"], "ok" if ok else f"DIFFERS: {size} {sha}")
    if not ok:
        bad.add(folder)
if bad:
    print("RESULT taken off the list:", sorted(bad))
    models["files"] = [f for f in models["files"] if f["path"].split("/")[0] not in bad]
    with open(path, "w") as f:
        json.dump(models, f, indent=1)
