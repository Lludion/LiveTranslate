"""Converts a Helsinki-NLP Opus-MT (Marian) checkpoint into two small int8 ONNX graphs for Android.

    python export_opus.py Helsinki-NLP/opus-mt-fr-hu out/fr-hu

Graphs (L layers, H heads, D = head size, S = source length, T = tokens decoded so far, B = beams):

    encoder.onnx  input_ids [1,S]                       -> cross_k, cross_v  [L,1,H,S,D]
    decoder.onnx  token [B,1], position [1],
                  self_k, self_v [L,B,H,T,D],
                  cross_k, cross_v [L,1,H,S,D]          -> log_probs [B,V], new_self_k, new_self_v [L,B,H,T+1,D]

The decoder always uses its cache (T = 0 on the first step) and the source is shared by all beams,
so the Kotlin side only handles two cache tensors. One sentence at a time: no padding, no masks.

Also written: source.spm, target.spm, vocab.txt (line number = token id), config.properties,
reference.tsv (PyTorch translations of the --check sentences, for the Kotlin tests).
"""
import argparse
import json
import math
import os
import shutil

import numpy as np
import onnx
import onnxruntime as ort
import torch
from onnxruntime.quantization import QuantType, quantize_dynamic
from torch import nn


def split_heads(x, heads):
    b, t, d = x.shape
    return x.view(b, t, heads, d // heads).transpose(1, 2)


def attend(q, k, v, out_proj):
    a = torch.softmax(q @ k.transpose(-1, -2) / math.sqrt(q.shape[-1]), dim=-1) @ v
    return out_proj(a.transpose(1, 2).flatten(2))


class Encoder(nn.Module):
    def __init__(self, m):
        super().__init__()
        self.enc, self.dec, self.cfg = m.model.encoder, m.model.decoder, m.config
        self.scale = math.sqrt(m.config.d_model) if m.config.scale_embedding else 1.0

    def forward(self, input_ids):
        heads = self.cfg.encoder_attention_heads
        x = self.enc.embed_tokens(input_ids) * self.scale
        x = x + self.enc.embed_positions.weight[: input_ids.shape[1]]
        for l in self.enc.layers:
            a = l.self_attn
            q, k, v = (split_heads(p(x), heads) for p in (a.q_proj, a.k_proj, a.v_proj))
            x = l.self_attn_layer_norm(x + attend(q, k, v, a.out_proj))
            x = l.final_layer_norm(x + l.fc2(l.activation_fn(l.fc1(x))))
        heads = self.cfg.decoder_attention_heads
        ks = [split_heads(l.encoder_attn.k_proj(x), heads) for l in self.dec.layers]
        vs = [split_heads(l.encoder_attn.v_proj(x), heads) for l in self.dec.layers]
        return torch.stack(ks), torch.stack(vs)


class Decoder(nn.Module):
    def __init__(self, m):
        super().__init__()
        self.dec, self.cfg = m.model.decoder, m.config
        self.lm_head, self.bias = m.lm_head, m.final_logits_bias
        self.scale = math.sqrt(m.config.d_model) if m.config.scale_embedding else 1.0

    def forward(self, token, position, self_k, self_v, cross_k, cross_v):
        heads = self.cfg.decoder_attention_heads
        x = self.dec.embed_tokens(token) * self.scale + self.dec.embed_positions.weight[position]
        ks, vs = [], []
        for i, l in enumerate(self.dec.layers):
            a = l.self_attn
            k = torch.cat([self_k[i], split_heads(a.k_proj(x), heads)], dim=2)
            v = torch.cat([self_v[i], split_heads(a.v_proj(x), heads)], dim=2)
            ks.append(k)
            vs.append(v)
            x = l.self_attn_layer_norm(x + attend(split_heads(a.q_proj(x), heads), k, v, a.out_proj))
            a = l.encoder_attn
            x = l.encoder_attn_layer_norm(
                x + attend(split_heads(a.q_proj(x), heads), cross_k[i], cross_v[i], a.out_proj))
            x = l.final_layer_norm(x + l.fc2(l.activation_fn(l.fc1(x))))
        logits = self.lm_head(x[:, -1]) + self.bias
        return torch.log_softmax(logits, dim=-1), torch.stack(ks), torch.stack(vs)


def export(model, out):
    """Writes the fp32 graphs to `out`."""
    c = model.config
    heads, size = c.decoder_attention_heads, c.d_model // c.decoder_attention_heads
    enc, dec = Encoder(model).eval(), Decoder(model).eval()
    ids = torch.tensor([[5, 6, 7, c.eos_token_id]])
    with torch.inference_mode():
        ck, cv = enc(ids)
    past = torch.zeros(c.decoder_layers, 2, heads, 3, size)
    opts = dict(opset_version=17, dynamo=False)
    torch.onnx.export(enc, (ids,), os.path.join(out, "encoder.fp32.onnx"), **opts,
                      input_names=["input_ids"], output_names=["cross_k", "cross_v"],
                      dynamic_axes={"input_ids": {1: "S"}, "cross_k": {3: "S"}, "cross_v": {3: "S"}})
    torch.onnx.export(
        dec, (torch.tensor([[5], [6]]), torch.tensor([3]), past, past.clone(), ck, cv),
        os.path.join(out, "decoder.fp32.onnx"), **opts,
        input_names=["token", "position", "self_k", "self_v", "cross_k", "cross_v"],
        output_names=["log_probs", "new_self_k", "new_self_v"],
        dynamic_axes={"token": {0: "B"}, "self_k": {1: "B", 3: "T"}, "self_v": {1: "B", 3: "T"},
                      "cross_k": {3: "S"}, "cross_v": {3: "S"}, "log_probs": {0: "B"},
                      "new_self_k": {1: "B", 3: "T1"}, "new_self_v": {1: "B", 3: "T1"}})


def quantize(out):
    for name in ("encoder", "decoder"):
        # Unsigned weights: signed ones lose accuracy on CPUs without VNNI / dot-product instructions.
        quantize_dynamic(os.path.join(out, f"{name}.fp32.onnx"), os.path.join(out, f"{name}.onnx"),
                         weight_type=QuantType.QUInt8, per_channel=True,
                         op_types_to_quantize=["MatMul", "Gemm", "Gather"])
        onnx.checker.check_model(os.path.join(out, f"{name}.onnx"))


class OnnxModel:
    def __init__(self, folder, config, suffix=""):
        self.c = config
        self.enc = ort.InferenceSession(os.path.join(folder, f"encoder{suffix}.onnx"))
        self.dec = ort.InferenceSession(os.path.join(folder, f"decoder{suffix}.onnx"))

    def log_probs(self, ids, target):
        """Feeds `target` token by token, as the app does; returns the log-probs of every step."""
        c = self.c
        ck, cv = self.enc.run(None, {"input_ids": np.array([ids], np.int64)})
        k = v = np.zeros((c.decoder_layers, 1, c.decoder_attention_heads, 0,
                          c.d_model // c.decoder_attention_heads), np.float32)
        steps = []
        for pos, token in enumerate(target):
            lp, k, v = self.dec.run(None, {
                "token": np.array([[token]], np.int64), "position": np.array([pos], np.int64),
                "self_k": k, "self_v": v, "cross_k": ck, "cross_v": cv})
            steps.append(lp[0])
        return np.stack(steps)


def write_vocab(src, out):
    vocab = json.load(open(os.path.join(src, "vocab.json"), encoding="utf-8"))
    tokens = [None] * (max(vocab.values()) + 1)
    for t, i in vocab.items():
        assert "\n" not in t and "\r" not in t, f"line break in token {i}"
        tokens[i] = t
    assert None not in tokens, "gap in vocab ids"
    with open(os.path.join(out, "vocab.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(tokens) + "\n")
    return vocab


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("model", help="Hugging Face id or local folder")
    ap.add_argument("out")
    ap.add_argument("--revision", default=None)
    ap.add_argument("--check", nargs="*", default=[], help="sentences to translate as a sanity check")
    a = ap.parse_args()

    from huggingface_hub import snapshot_download
    from transformers import MarianMTModel, MarianTokenizer
    src = a.model if os.path.isdir(a.model) else snapshot_download(
        a.model, revision=a.revision,
        allow_patterns=["*.json", "*.spm", "*.safetensors", "pytorch_model.bin"])
    os.makedirs(a.out, exist_ok=True)
    model = MarianMTModel.from_pretrained(src, dtype=torch.float32).eval()
    tok = MarianTokenizer.from_pretrained(src)
    c = model.config

    export(model, a.out)
    quantize(a.out)
    vocab = write_vocab(src, a.out)
    for f in ("source.spm", "target.spm"):
        shutil.copy(os.path.join(src, f), a.out)
    with open(os.path.join(a.out, "config.properties"), "w", newline="\n") as f:
        f.write(f"layers={c.decoder_layers}\nheads={c.decoder_attention_heads}\n"
                f"head_size={c.d_model // c.decoder_attention_heads}\nmax_positions={c.max_position_embeddings}\n"
                f"eos={c.eos_token_id}\npad={c.pad_token_id}\nstart={c.decoder_start_token_id}\n"
                f"unk={vocab['<unk>']}\n")

    # The exported graphs must agree with PyTorch; int8 must still pick (nearly) the same words.
    # reference.tsv (source, PyTorch translation) is what the Kotlin tests compare against.
    fp32, int8 = OnnxModel(a.out, c, ".fp32"), OnnxModel(a.out, c)
    with open(os.path.join(a.out, "reference.tsv"), "w", encoding="utf-8", newline="\n") as f:
        for s in a.check:
            ids = tok(s)["input_ids"]
            seq = model.generate(torch.tensor([ids]), num_beams=4, no_repeat_ngram_size=4,
                                 length_penalty=1.0, early_stopping=False, do_sample=False,
                                 forced_eos_token_id=None, max_new_tokens=2 * len(ids) + 10)[0]
            target = seq[:-1].tolist()
            with torch.inference_mode():
                ref = torch.log_softmax(model(input_ids=torch.tensor([ids]),
                                              decoder_input_ids=torch.tensor([target])).logits[0], -1).numpy()
            err = np.abs(fp32.log_probs(ids, target) - ref).max()
            assert err < 1e-2, f"fp32 ONNX differs from PyTorch by {err} on {s!r}"
            same = float((int8.log_probs(ids, target).argmax(-1) == ref.argmax(-1)).mean())
            text = tok.decode(seq, skip_special_tokens=True)
            print(f"{s} -> {text}   [fp32 error {err:.1e}, int8 agreement {same:.0%}]")
            f.write("\t".join([s, text, " ".join(map(str, ids)), " ".join(map(str, seq.tolist()))]) + "\n")
    for name in ("encoder", "decoder"):
        os.remove(os.path.join(a.out, f"{name}.fp32.onnx"))
    print({f: os.path.getsize(os.path.join(a.out, f)) for f in sorted(os.listdir(a.out))})


if __name__ == "__main__":
    main()
