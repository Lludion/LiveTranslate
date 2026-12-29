"""Works around an ONNX Runtime bug that makes the French model useless on the Pixel 6.

    python fix_cohere.py in/decoder.onnx out/decoder.onnx

On ARM processors with the dot product instructions but without "i8mm" (Cortex-A76, X1…), ONNX Runtime 1.28, which
is inside sherpa-onnx 2.0.4, gets the 8-bit MatMulNBits of this decoder wrong: the model then writes nothing but
<|startoftranscript|>. PCs, newer phones and GitHub's ARM machines are not affected; ONNX Runtime 1.32 is right too.
Here the few such weights are stored as plain floats, which costs 40 MB. The encoder's smaller ones work.

To check a model on such a processor without a phone: qemu-aarch64-static -cpu cortex-a76 (docs/ANDROID.md).
"""
import os
import sys

import onnx
from onnx import helper, numpy_helper


def graphs(graph):
    yield graph
    for node in graph.node:
        for a in node.attribute:
            if a.type == onnx.AttributeProto.GRAPH:
                yield from graphs(a.g)


source, target = sys.argv[1:]
model = onnx.load(source)
everywhere = list(graphs(model.graph))
weights = {i.name: i for g in everywhere for i in g.initializer}
floats = {}
for g in everywhere:
    for at, node in enumerate(list(g.node)):
        if node.op_type != "MatMulNBits":
            continue
        a = {x.name: helper.get_attribute_value(x) for x in node.attribute}
        assert a["bits"] == 8 and len(node.input) == 3, "unexpected kind of weights"
        name = node.input[1] + "_float"
        if name not in floats:
            blocks = numpy_helper.to_array(weights[node.input[1]]).astype("float32") - 128
            scales = numpy_helper.to_array(weights[node.input[2]]).reshape(a["N"], -1, 1)
            matrix = (blocks * scales).reshape(a["N"], -1)[:, :a["K"]].T
            floats[name] = numpy_helper.from_array(matrix.astype("float32").copy(order="C"), name)
        g.node.remove(node)
        g.node.insert(at, helper.make_node("MatMul", [node.input[0], name], [node.output[0]]))
assert floats, "nothing to fix: is this workaround still needed?"
model.graph.initializer.extend(floats.values())
used = {i for g in everywhere for n in g.node for i in n.input}
for g in everywhere:
    for i in [i for i in g.initializer if i.name not in used]:
        g.initializer.remove(i)
onnx.save(model, target, save_as_external_data=True, location=os.path.basename(target) + ".data")
os.chmod(target + ".data", 0o644)
print(len(floats), "weights converted")
