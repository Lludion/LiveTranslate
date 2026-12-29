"""One-off checks after trying version 0.1.14 on a phone."""
import io
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

import numpy as np

from compare import HF, distance, ggml, app, recordings, words

REL = "https://github.com/Lludion/LiveTranslate/releases/download/models-v1"


def release(*folders):
    """The very files the phone downloads."""
    for f in json.load(urllib.request.urlopen(f"{REL}/models.json"))["files"]:
        if f["path"].split("/")[0] in folders:
            p = "/tmp/rel/" + f["path"]
            if not os.path.exists(p):
                os.makedirs(os.path.dirname(p), exist_ok=True)
                urllib.request.urlretrieve(f"{REL}/{f['asset']}", p)


def row(*cells):
    print("TABLE | " + " | ".join(str(c) for c in cells) + " |", flush=True)


CHILD = r'''
import sys, numpy as np, sherpa_onnx, onnxruntime
d = "/tmp/rel/cohere"
s = onnxruntime.InferenceSession("/tmp/rel/detector/model.onnx")
r = sherpa_onnx.OfflineRecognizer.from_cohere_transcribe(encoder=d+"/encoder.onnx", decoder=d+"/decoder.onnx", tokens=d+"/tokens.txt", language="fr", num_threads=4)
for f in sys.argv[1:]:
    a = np.fromfile(f, "<f4")
    p = float(np.ravel(s.run(None, {"audio": a[None]})[0])[0])
    t = r.create_stream(); t.accept_waveform(16000, a); r.decode_stream(t)
    print("OUT", f, f"{p:+.2f}", repr(t.result.text), flush=True)
'''


def phone():
    """French on a Cortex-A76, the Pixel 6's kind of core: no i8mm, unlike this machine."""
    release("cohere", "detector")
    pairs = recordings("fr")["everyday"][:4]
    open("/tmp/child.py", "w").write(CHILD)
    names = []
    for i, (a, t) in enumerate(pairs):
        a.astype("<f4").tofile(f"/tmp/p{i}.f32")
        names.append(f"/tmp/p{i}.f32")
        print("ref:", t)
    for label, prefix in (("this machine", []), ("Cortex-A76", ["qemu-aarch64-static", "-cpu", "cortex-a76"])):
        t0 = time.time()
        done = subprocess.run(prefix + [os.path.realpath(sys.executable), "/tmp/child.py", *names], capture_output=True, text=True,
                              env={**os.environ, "PYTHONPATH": ":".join(p for p in sys.path if p)})
        for line in done.stdout.splitlines():
            if line.startswith("OUT"):
                row(label, line[4:])
        row(label, "exit", done.returncode, f"{time.time() - t0:.0f} s", done.stderr[-300:].replace("\n", " ") if done.returncode else "")


def ear():
    """The detector as a phone on a table hears: far, quiet, filtered, short."""
    import onnxruntime
    release("detector")
    s = onnxruntime.InferenceSession("/tmp/rel/detector/model.onnx")
    rng = np.random.default_rng(1)

    def quiet(a): return a * 0.02
    def loud(a): return np.clip(a * 12, -1, 1)
    def silence(a): return np.concatenate([np.zeros(4800, np.float32), a, np.zeros(9600, np.float32)]).astype(np.float32)
    def hiss(a): return (silence(a) + rng.normal(0, 0.003, len(a) + 14400)).astype(np.float32)
    def band(a):
        f = np.fft.rfft(a); hz = np.fft.rfftfreq(len(a), 1 / 16000)
        f[(hz < 250) | (hz > 3600)] = 0
        return np.fft.irfft(f, len(a)).astype(np.float32)
    def room(a):
        n = 8000
        h = rng.normal(0, 1, n) * np.exp(-np.arange(n) / 1800); h[0] = 6
        out = np.convolve(a, h)[:len(a)]
        return (out / (np.abs(out).max() + 1e-9) * 0.3).astype(np.float32)
    def noise5(a):
        return (a + rng.normal(0, np.sqrt(np.mean(a ** 2)) * 0.56, len(a))).astype(np.float32)
    kinds = {"as is": lambda a: a, "quiet": quiet, "overdriven": loud, "silence around": silence, "silence with hiss": hiss,
             "telephone band": band, "room echo": room, "noise 5 dB": noise5, "room + silence with hiss": lambda a: hiss(room(a) * 0.2)}
    sets = {l: [a for a, _ in recordings(l)["everyday"]] for l in ("fr", "hu")}
    for name, f in kinds.items():
        for limit in (99, 1.5):
            got = {}
            for l, clips in sets.items():
                got[l] = np.array([float(np.ravel(s.run(None, {"audio": f(a[4800:4800 + int(limit * 16000)])[None].astype(np.float32)})[0])[0]) for a in clips])
            p = {l: 1 / (1 + np.exp(-v)) for l, v in got.items()}
            row(name, "whole" if limit == 99 else "1.5 s", f"French right {np.mean(p['fr'] > .5):.0%}, surely {np.mean(p['fr'] >= .8):.0%}",
                f"Hungarian right {np.mean(p['hu'] < .5):.0%}, surely {np.mean(p['hu'] <= .2):.0%}",
                f"median {np.median(got['fr']):+.1f} / {np.median(got['hu']):+.1f}")


def junk():
    """Where __BAR__ comes from."""
    import torch
    from huggingface_hub import hf_hub_download
    from transformers import MarianMTModel, MarianTokenizer
    release("fr-hu", "hu-fr", "whisper-hu-small")
    for d in ("fr-hu", "hu-fr"):
        v = open(f"/tmp/rel/{d}/vocab.txt", encoding="utf-8").read().split("\n")
        row(d, "vocabulary", len(v), "odd pieces", [x for x in v if re.search(r"__|BAR|&|\|\||@@|<|>|#", x)][:60])
    fr, hu = recordings("fr"), recordings("hu")
    heard = app("/tmp/rel/whisper-hu-small/model.bin", "hu", 5, 256, [a for a, _ in fr["everyday"]])
    for (_, t), h in list(zip(fr["everyday"], heard))[:12]:
        row("French given to the Hungarian model", t, h)
    right = app("/tmp/rel/whisper-hu-small/model.bin", "hu", 5, 256, [a for a, _ in hu["everyday"]])
    texts = {"hu-fr": heard + right + [t for _, t in hu["everyday"] + hu["long"]], "fr-hu": [t for _, t in fr["everyday"] + fr["long"]]}
    small = {"hu-fr": ["Igen.", "Jó.", "Szia!", "Na", "Hello", "Öt", "Aha", "Mi?", "Hm", "Köszi", "...", "Oké", "Bonjour", "Ça va"],
             "fr-hu": ["Oui.", "Bon.", "Salut !", "Euh", "Bonjour", "Cinq", "Ah", "Quoi ?", "Hum", "Merci", "D'accord", "Ok"]}
    for d, ts in texts.items():
        name = f"Helsinki-NLP/opus-mt-{d}"
        tok, m = MarianTokenizer.from_pretrained(name), MarianMTModel.from_pretrained(name)
        ts = small[d] + ts
        odd = 0
        for i in range(0, len(ts), 16):
            b = tok(ts[i:i + 16], return_tensors="pt", padding=True, truncation=True)
            with torch.no_grad():
                out = tok.batch_decode(m.generate(**b, num_beams=4, max_new_tokens=128), skip_special_tokens=True)
            for s, o in zip(ts[i:i + 16], out):
                if re.search(r"_|&|[|<>#@{}\[\]*=~^\\/]|[A-Z]{3,}", o) or s in small[d]:
                    odd += 1
                    row(d, s, o)
        row(d, "odd or short", odd, "of", len(ts))


def find(query, pattern):
    from huggingface_hub import HfApi
    api = HfApi()
    out = []
    for q in query:
        for m in api.list_models(search=q, limit=60, sort="downloads"):
            if re.search(pattern, m.id, re.I) and m.id not in out:
                out.append(m.id)
    return out


def bigfrench():
    """Cohere Transcribe 2 (2B) next to the Nano: accuracy, time, memory."""
    import resource
    import sherpa_onnx
    from huggingface_hub import HfApi, snapshot_download
    repos = find(["cohere-transcribe-2.0 sherpa", "sherpa-onnx-cohere-transcribe", "cohere-transcribe-2.0 onnx"], r"sherpa|onnx")
    for r in repos:
        i = HfApi().model_info(r, files_metadata=True)
        row("found", r, i.downloads, f"{sum(x.size or 0 for x in i.siblings) / 1e6:.0f} MB", [x.rfilename for x in i.siblings][:9])
    big = [r for r in repos if re.search("2.0", r) and "nano" not in r.lower() and re.search("sherpa", r, re.I) and re.search("int8|q8", r, re.I)] \
        or [r for r in repos if "nano" not in r.lower() and re.search("sherpa", r, re.I) and re.search("int8", r, re.I)]
    sets = recordings("fr")
    for r in big[:1]:
        d = snapshot_download(r, local_dir="/tmp/big")
        t0 = time.time()
        m = sherpa_onnx.OfflineRecognizer.from_cohere_transcribe(encoder=f"{d}/encoder.onnx", decoder=f"{d}/decoder.onnx", tokens=f"{d}/tokens.txt", language="fr", num_threads=4)
        row(r, f"loaded in {time.time() - t0:.0f} s")
        for kind, pairs in sets.items():
            pairs, t0, wrong, total = pairs[:60], time.time(), 0, 0
            for a, t in pairs:
                s = m.create_stream(); s.accept_waveform(16000, a); m.decode_stream(s)
                wrong += distance(words(t), words(s.result.text)); total += len(words(t))
            row("big", kind, f"{wrong / total:.1%} wrong", f"{(time.time() - t0) / len(pairs):.2f} s each",
                f"memory {resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1e6:.1f} GB")


TALK = {"fr": ["Salut, tu as bien dormi ?", "On se retrouve devant la gare vers huit heures, d'accord ?", "Je n'en peux plus, il fait trop chaud ici.",
               "Ta mère m'a dit que vous veniez dimanche.", "Laisse tomber, ce n'est pas grave.", "Tu peux me passer le sel, s'il te plaît ?",
               "J'ai complètement oublié de l'appeler hier soir.", "Ça te dirait d'aller boire un verre ?"],
        "hu": ["Szia, jól aludtál?", "Nyolc körül találkozunk a pályaudvar előtt, jó?", "Nem bírom tovább, túl meleg van itt.",
               "Anyukád mondta, hogy vasárnap jöttök.", "Hagyd, nem baj.", "Ideadnád a sót, légy szíves?",
               "Teljesen elfelejtettem felhívni tegnap este.", "Lenne kedved meginni valamit?"]}


def translators(which):
    """Translation quality (chrF, 0-100) on 60 sentences each way, time on ARM, and small talk to judge by eye."""
    import csv
    import sacrebleu
    def table(lang):
        text = urllib.request.urlopen(HF + f"google/fleurs/resolve/main/data/{lang}/test.tsv").read().decode()
        return {r[0]: r[2] for r in csv.reader(io.StringIO(text), delimiter="\t", quoting=csv.QUOTE_NONE)}
    a, b = table("fr_fr"), table("hu_hu")
    ids = [i for i in a if i in b][:60]
    names = {"fr": ("French", a), "hu": ("Hungarian", b)}
    if which == "opus":
        import torch
        from transformers import MarianMTModel, MarianTokenizer
        def make(src, tgt):
            n = f"Helsinki-NLP/opus-mt-{src}-{tgt}"
            tok, m = MarianTokenizer.from_pretrained(n), MarianMTModel.from_pretrained(n)
            return lambda t: tok.decode(m.generate(**tok(t, return_tensors="pt"), num_beams=4, max_new_tokens=200)[0], skip_special_tokens=True)
        run = {("fr", "hu"): make("fr", "hu"), ("hu", "fr"): make("hu", "fr")}
        ask = lambda t, s, g: run[s, g](t)
    elif which == "nllb":
        from huggingface_hub import snapshot_download
        import ctranslate2, transformers
        repos = find(["nllb-200-3.3B ct2 int8", "nllb-200-3.3B-ct2"], r"ct2|ctranslate")
        row("found", repos)
        d = snapshot_download(repos[0])
        t = ctranslate2.Translator(d, compute_type="int8", intra_threads=4)
        code = {"fr": "fra_Latn", "hu": "hun_Latn"}
        toks = {l: transformers.AutoTokenizer.from_pretrained("facebook/nllb-200-distilled-600M", src_lang=c) for l, c in code.items()}
        def ask(x, s, g):
            k = toks[s]
            o = t.translate_batch([k.convert_ids_to_tokens(k.encode(x))], target_prefix=[[code[g]]], beam_size=2)[0].hypotheses[0][1:]
            return k.decode(k.convert_tokens_to_ids(o))
    else:
        from huggingface_hub import HfApi, hf_hub_download
        spec = {"hymt3": (["Hy-MT3-1.8B", "Hy-MT3"], r"hy-?mt3.*1\.8b.*gguf|1\.8b.*mt3.*gguf"),
                "gemma": (["translategemma-4b"], r"translategemma-4b.*gguf"),
                "hymt3-7b": (["Hy-MT3-7B", "Hy-MT3"], r"hy-?mt3.*7b.*gguf")}[which]
        repos = find(*spec)
        row("found", repos)
        model = None
        for r in repos:
            fs = [x for x in HfApi().model_info(r, files_metadata=True).siblings if x.rfilename.endswith(".gguf") and "mmproj" not in x.rfilename]
            row("files", r, [(x.rfilename, (x.size or 0) // 10**6) for x in fs][:14])
            pick = [x for x in fs if re.search(r"q4_0", x.rfilename, re.I)] or [x for x in fs if re.search(r"q4_k_m", x.rfilename, re.I)]
            if pick and not model:
                model = hf_hub_download(r, pick[0].rfilename)
                row("using", r, pick[0].rfilename, f"{os.path.getsize(model) / 1e6:.0f} MB")
        server = subprocess.Popen(["/tmp/llama/build/bin/llama-server", "-m", model, "-t", "4", "-c", "1024", "--port", "8099", "--jinja", "-np", "1"],
                                  stdout=subprocess.DEVNULL, stderr=open("/tmp/server.log", "w"))
        for _ in range(120):
            try:
                urllib.request.urlopen("http://127.0.0.1:8099/health")
                break
            except Exception:
                time.sleep(1)
        def ask(x, s, g):
            if which == "gemma":
                # TranslateGemma's own prompt, written out so that no special template support is needed.
                S, G = names[s][0], names[g][0]
                p = (f"<start_of_turn>user\nYou are a professional {S} ({s}) to {G} ({g}) translator. Your goal is to accurately convey the meaning and nuances of the "
                     f"original {S} text while adhering to {G} grammar, vocabulary, and cultural sensitivities.\nProduce only the {G} translation, without any additional "
                     f"explanations or commentary. Please translate the following {S} text into {G}:\n\n\n{x}<end_of_turn>\n<start_of_turn>model\n")
                q = {"prompt": p, "temperature": 0, "n_predict": 200, "stop": ["<end_of_turn>"]}
                url = "completion"
            else:
                q = {"messages": [{"role": "user", "content": f"Translate the following segment into {names[g][0]}, without additional explanation.\n\n{x}"}],
                     "temperature": 0, "max_tokens": 200}
                url = "v1/chat/completions"
            r = json.load(urllib.request.urlopen(urllib.request.Request(f"http://127.0.0.1:8099/{url}", json.dumps(q).encode(), {"Content-Type": "application/json"})))
            return (r["content"] if url == "completion" else r["choices"][0]["message"]["content"]).strip()
    for s, g in (("fr", "hu"), ("hu", "fr")):
        t0 = time.time()
        for x in TALK[s]:
            row(which, f"{s}>{g}", x, ask(x, s, g))
        row(which, f"{s}>{g}", "small talk", f"{(time.time() - t0) / 8:.2f} s each")
        t0 = time.time()
        out = [ask(names[s][1][i], s, g) for i in ids]
        row(which, f"{s}>{g}", f"chrF {sacrebleu.corpus_chrf(out, [[names[g][1][i] for i in ids]]).score:.1f}", f"{(time.time() - t0) / len(ids):.2f} s per long sentence")


name = sys.argv[1]
if name.startswith("mt-"):
    translators(name[3:])
else:
    {"phone": phone, "ear": ear, "junk": junk, "bigfrench": bigfrench}[name]()
