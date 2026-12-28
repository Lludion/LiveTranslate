"""Compares single-language speech models on real recordings, in the engines that would run on the phone.

    python compare.py <model>        (see MODELS)

Recordings: Common Voice (everyday sentences read by ordinary people on their own devices) and FLEURS
(longer sentences, which none of these models was trained on), plain and with echo and noise.
"""
import csv
import io
import os
import re
import subprocess
import sys
import tarfile
import time
import unicodedata
import urllib.request

import numpy as np
import soundfile as sf
from huggingface_hub import HfApi, hf_hub_download

HF = "https://huggingface.co/datasets/"
csv.field_size_limit(10**9)


def words(text):
    text = unicodedata.normalize("NFC", text).lower().replace("’", "'")
    return re.findall(r"\w+", text)


def distance(a, b):
    row = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        prev, row[0] = row[0], i
        for j, y in enumerate(b, 1):
            prev, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, prev + (x != y))
    return row[-1]


def resample(audio, rate):
    if audio.ndim > 1:
        audio = audio.mean(1)
    if rate == 16000:
        return audio.astype(np.float32)
    n = int(len(audio) * 16000 / rate)
    spectrum = np.fft.rfft(audio)[: n // 2 + 1]
    return (np.fft.irfft(spectrum, n) * n / len(audio)).astype(np.float32)


def stream(archive, text, count, mode):
    seen, out = set(), []
    with urllib.request.urlopen(archive) as r, tarfile.open(fileobj=r, mode=mode) as tar:
        for m in tar:
            t = text.get(os.path.basename(m.name))
            if not m.isfile() or not t or t in seen:
                continue
            seen.add(t)
            out.append((resample(*sf.read(io.BytesIO(tar.extractfile(m).read()), dtype="float32")), t))
            if len(out) == count:
                break
    return out


def table(url):
    return csv.reader(io.StringIO(urllib.request.urlopen(url).read().decode()), delimiter="\t", quoting=csv.QUOTE_NONE)


def noisy(pairs):
    rng = np.random.default_rng(0)
    out = []
    for audio, t in pairs:
        echo = rng.standard_normal(4000) * np.exp(-np.arange(4000) / 900) * 0.06
        echo[0] = 1
        wet = np.convolve(audio, echo)[: len(audio)]
        spectrum = np.fft.rfft(rng.standard_normal(len(wet)))
        noise = np.fft.irfft(spectrum / np.sqrt(np.arange(len(spectrum)) + 20), len(wet))
        noise *= np.sqrt((wet ** 2).mean() / (noise ** 2).mean()) * 10 ** (-15 / 20)  # 15 dB
        mix = wet + noise
        out.append(((mix / np.abs(mix).max() * 0.2).astype(np.float32), t))
    return out


def recordings(lang):
    base = HF + "fsicoli/common_voice_17_0/resolve/main/"
    rows = table(base + f"transcript/{lang}/test.tsv")
    head = next(rows)
    path, sentence = head.index("path"), head.index("sentence")
    everyday = stream(base + f"audio/{lang}/test/{lang}_test_0.tar",
                      {r[path]: r[sentence] for r in rows if len(r) > sentence}, 100, "r|")
    base = HF + f"google/fleurs/resolve/main/data/{'fr_fr' if lang == 'fr' else 'hu_hu'}/"
    long = stream(base + "audio/test.tar.gz", {r[1]: r[2] for r in table(base + "test.tsv")}, 40, "r|gz")
    return {"everyday": everyday, "everyday, noisy": noisy(everyday), "long": long}


def whisper_cpp(repo, file, lang, *options):
    """whisper.cpp itself, all recordings in one go."""
    model = hf_hub_download(repo, file)
    print("size", os.path.getsize(model) // 10**6, "MB", flush=True)

    def run(clips):
        os.makedirs("/tmp/wav", exist_ok=True)
        files = []
        for i, audio in enumerate(clips):
            files.append(f"/tmp/wav/{i}.wav")
            sf.write(files[-1], np.concatenate([audio, np.zeros(4800, np.float32)]), 16000, subtype="PCM_16")
        cmd = ["/tmp/whisper.cpp/build/bin/whisper-cli", "-m", model, "-l", lang, "-t", "4", "-nt", "-np", "-otxt",
               *options, *files]
        done = subprocess.run(cmd, capture_output=True, text=True)
        if done.returncode:
            print(done.stderr[-1500:])
        return [" ".join(open(f + ".txt", encoding="utf-8").read().split()) if os.path.exists(f + ".txt") else "" for f in files]
    return run


def onnx(make, options=None):
    import sherpa_onnx
    recognizer = make(sherpa_onnx.OfflineRecognizer)

    def run(clips):
        out = []
        for audio in clips:
            s = recognizer.create_stream()
            for k, v in (options or {}).items():
                s.set_option(k, v)
            s.accept_waveform(16000, audio)
            recognizer.decode_stream(s)
            out.append(s.result.text)
        return out
    return run


def ggml(search):
    """(repo, q8 file) of a published GGML model, found by name."""
    api = HfApi()
    for m in api.list_models(author="sarpba", search="GGML", limit=50):
        files = [f for f in api.list_repo_files(m.id) if f.endswith(".bin")]
        print("available:", m.id, files, flush=True)
        if search in m.id.lower():
            return m.id, next(f for f in files if "q8" in f)
    raise SystemExit(f"no GGML model matching {search}")


def files(repo, *names):
    return [hf_hub_download(repo, n) for n in names]


def cohere():
    from huggingface_hub import snapshot_download
    d = snapshot_download("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8", local_dir="/tmp/cohere")
    print("size", sum(os.path.getsize(os.path.join(d, f)) for f in os.listdir(d) if os.path.isfile(os.path.join(d, f))) // 10**6, "MB")
    return onnx(lambda r: r.from_cohere_transcribe(encoder=f"{d}/encoder.onnx", decoder=f"{d}/decoder.onnx",
                                                   tokens=f"{d}/tokens.txt", language="fr", num_threads=4))


def app(model, language, beams, margin, clips, before=None):
    """The app's own code (speech_test.cpp), all recordings in one go."""
    os.makedirs("/tmp/f32", exist_ok=True)
    lines = []
    for i, audio in enumerate(clips):
        audio.astype("<f4").tofile(f"/tmp/f32/{i}.f32")
        lines.append(f"/tmp/f32/{i}.f32\t{before[i] if before else ''}\n")
    done = subprocess.run(["/tmp/speech_test", model, language, str(beams), str(margin)], input="".join(lines),
                          capture_output=True, text=True, check=True)
    return done.stdout.splitlines()


def ear(size):
    """How often a model tells French from Hungarian, when it may only answer one of the two."""
    if size == "ecapa":
        import torch
        from speechbrain.inference.classifiers import EncoderClassifier
        torch.set_num_threads(4)
        m = EncoderClassifier.from_hparams("speechbrain/lang-id-voxlingua107-ecapa", savedir="/tmp/ecapa")
        names = [m.hparams.label_encoder.ind2lab[i].split(":")[0] for i in range(107)]
        fr, hu = names.index("fr"), names.index("hu")

        def score(clips):  # log odds of French
            out = []
            for a in clips:
                p = m.classify_batch(torch.from_numpy(a)[None])[0][0]
                out.append(float(p[fr] - p[hu]))
            return out
        margins = {"-": score}
    else:
        model = hf_hub_download("ggerganov/whisper.cpp", f"ggml-{size}-q8_0.bin")

        def scorer(margin):
            def score(clips):
                p = np.clip([float(x) for x in app(model, "which", 1, margin, clips)], 1e-6, 1 - 1e-6)
                return list(np.log(p / (1 - p)))
            return score
        margins = {m: scorer(m) for m in (50, 150, -1)}
    sets = {lang: recordings(lang) for lang in ("fr", "hu")}
    for margin, score in margins.items():
        got, work, n = {}, 0, 0
        for lang, kinds in sets.items():
            for kind, pairs in kinds.items():
                for limit in (99, 3, 1.5):  # the whole sentence, or only its beginning
                    clips = [a[4800:4800 + int(limit * 16000)] for a, _ in pairs]
                    t0 = time.perf_counter()
                    got[lang, kind, limit] = np.array(score(clips))
                    work += time.perf_counter() - t0
                    n += len(clips)
        # Models can lean to one language: shift the decision by the same amount for all recordings.
        def rate(shift, limit):
            return [np.mean([(x > shift) == (k[0] == "fr") for k, v in got.items() if k[0] == lang and k[2] == limit for x in v])
                    for lang in ("fr", "hu")]
        shifts = np.arange(-6, 6.1, 0.25)
        best = max(shifts, key=lambda s: sum(sum(rate(s, l)) for l in (99, 3, 1.5)))
        for shift in (0, best):
            print(f"TABLE | ear-{size} | margin {margin} | shift {shift:+.2f} | right, fr / hu: " + ", ".join(
                f"{'whole' if l == 99 else f'{l} s'} {rate(shift, l)[0]:.0%} / {rate(shift, l)[1]:.0%}" for l in (99, 3, 1.5))
                + f" | {work / n:.2f} s each |", flush=True)
        for q in (1, 2, 3):
            sure = [((x > best) == (k[0] == "fr")) for k, v in got.items() for x in v if abs(x - best) > q]
            print(f"TABLE | ear-{size} | margin {margin} |   more than {q} from there: {len(sure) / n:.0%} of cases, {np.mean(sure):.1%} right |", flush=True)


def converted(repo):
    """A Hugging Face Whisper model, converted to whisper.cpp's q8 format."""
    from huggingface_hub import snapshot_download
    d = snapshot_download(repo, local_dir="/tmp/hf-model", allow_patterns=["*.json", "*.safetensors", "*.txt", "pytorch_model.bin"])
    print("files", os.listdir(d), flush=True)
    if not os.path.exists("/tmp/openai"):
        subprocess.run(["git", "clone", "-q", "--depth", "1", "https://github.com/openai/whisper", "/tmp/openai"], check=True)
    if not os.path.exists(d + "/vocab.json"):
        hf_hub_download("openai/whisper-small", "vocab.json", local_dir=d)
    if not os.path.exists(d + "/added_tokens.json"):
        hf_hub_download("openai/whisper-small", "added_tokens.json", local_dir=d)
    subprocess.run([sys.executable, "/tmp/whisper.cpp/models/convert-h5-to-ggml.py", d, "/tmp/openai", "/tmp"], check=True,
                   stdout=subprocess.DEVNULL)
    subprocess.run(["/tmp/whisper.cpp/build/bin/whisper-quantize", "/tmp/ggml-model.bin", "/tmp/q8.bin", "q8_0"], check=True,
                   stdout=subprocess.DEVNULL)
    return "/tmp/q8.bin"


def tune(search):
    """What the app's settings change for a Hungarian model."""
    model = hf_hub_download(*TURBO) if search == "plain" else converted("Hungarians/" + search) if search.startswith("whisper-") else hf_hub_download(*ggml(search))
    print("size", os.path.getsize(model) // 10**6, "MB", flush=True)
    sets = recordings("hu")
    for beams, margin, context in ((1, 256, 0), (5, 256, 0), (1, 256, 1)) if search == "plain" else ((5, 256, 0), (1, 256, 0), (5, 100, 0), (1, 100, 0), (5, 256, 1)):
        for kind, pairs in sets.items():
            clips = [a for a, _ in pairs]
            # An unrelated sentence as context: the worst case, it can only disturb.
            before = [pairs[i - 1][1] for i in range(len(pairs))] if context else None
            t0 = time.perf_counter()
            got = app(model, "hu", beams, margin, clips, before)
            work = (time.perf_counter() - t0) / len(pairs)
            errors = [distance(words(t), words(g)) for (_, t), g in zip(pairs, got)]
            total = sum(len(words(t)) for _, t in pairs)
            cut = sum(len(words(g)) < 0.6 * len(words(t)) for (_, t), g in zip(pairs, got))
            print(f"TABLE | {search} beams {beams} margin {margin} context {context} | {kind} | {sum(errors) / total:.1%} wrong"
                  f" | {sum(e == 0 for e in errors) / len(errors):.0%} perfect | {cut} cut short | {work:.2f} s each |", flush=True)


def speed():
    """Time per sentence on an ARM processor, next to the app versions already tried on a Pixel 6."""
    import sherpa_onnx
    sets = {lang: {k: [a for a, _ in v][:15] for k, v in recordings(lang).items() if "noisy" not in k} for lang in ("fr", "hu")}
    folder = "/tmp/sherpa-onnx-whisper-turbo"
    subprocess.run(f"curl -fsSL https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-turbo.tar.bz2 | tar -xj -C /tmp",
                   shell=True, check=True)
    old = onnx(lambda r: r.from_whisper(encoder=f"{folder}/turbo-encoder.int8.onnx", decoder=f"{folder}/turbo-decoder.int8.onnx",
                                        tokens=f"{folder}/turbo-tokens.txt", language="hu", tail_paddings=1000, num_threads=4))
    large, small = hf_hub_download(*ggml("turbo")), hf_hub_download(*ggml("small"))
    q5 = hf_hub_download("sarpba/whisper-hu-large-v3-turbo-finetuned-GGML", "ggml-hu-whisper-large-v3-turbo-finetuned-q5_0.bin")
    runs = {"parakeet (fast on the phone)": ("hu", parakeet()), "whisper of #8 (too slow)": ("hu", old), "cohere": ("fr", cohere())}
    for name, m in (("large q8", large), ("large q5", q5), ("small q8", small)):
        for beams in (1, 5):
            for margin in (100, 256):
                runs[f"hungarian {name}, beams {beams}, margin {margin}"] = ("hu", lambda c, m=m, b=beams, g=margin: app(m, "hu", b, g, c))
    for name, (lang, run) in runs.items():
        times = []
        for clips in sets[lang].values():
            t0 = time.perf_counter()
            run(clips)
            times.append((time.perf_counter() - t0) / len(clips))
        print(f"TABLE | {name} | 5 s sentence {times[0]:.2f} s | 12 s sentence {times[1]:.2f} s |", flush=True)


def fastconformer():
    m, t = files("krut42/voice-fastconformer-fr-ctc-int8", "model.int8.onnx", "tokens.txt")
    return onnx(lambda r: r.from_nemo_ctc(model=m, tokens=t, num_threads=4))


def parakeet():
    p = files("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "encoder.int8.onnx", "decoder.int8.onnx",
              "joiner.int8.onnx", "tokens.txt")
    return onnx(lambda r: r.from_transducer(*p, model_type="nemo_transducer", num_threads=4)
                if False else r.from_transducer(encoder=p[0], decoder=p[1], joiner=p[2], tokens=p[3],
                                                model_type="nemo_transducer", num_threads=4))


GREEDY, BEAM, SHORT = ["-bs", "1", "-bo", "1"], ["-bs", "5", "-bo", "5"], ["-ac", "768"]
TURBO = ("ggerganov/whisper.cpp", "ggml-large-v3-turbo-q8_0.bin")
MODELS = {
    "hu-base": ("hu", lambda: whisper_cpp(*ggml("base"), "hu", *BEAM)),
    "hu-base-half": ("hu", lambda: whisper_cpp(*ggml("base"), "hu", *BEAM, *SHORT)),
    "hu-small": ("hu", lambda: whisper_cpp(*ggml("small"), "hu", *BEAM)),
    "hu-small-half": ("hu", lambda: whisper_cpp(*ggml("small"), "hu", *BEAM, *SHORT)),
    "hu-turbo-tuned": ("hu", lambda: whisper_cpp(*ggml("turbo"), "hu", *GREEDY)),
    "hu-turbo-tuned-half": ("hu", lambda: whisper_cpp(*ggml("turbo"), "hu", *GREEDY, *SHORT)),
    "hu-turbo": ("hu", lambda: whisper_cpp(*TURBO, "hu", *BEAM)),
    "hu-parakeet": ("hu", parakeet),
    "fr-turbo": ("fr", lambda: whisper_cpp(*TURBO, "fr", *BEAM)),
    "fr-turbo-half": ("fr", lambda: whisper_cpp(*TURBO, "fr", *GREEDY, *SHORT)),
    "fr-cohere-nano": ("fr", cohere),
    "fr-fastconformer": ("fr", fastconformer),
    "fr-parakeet": ("fr", parakeet),
}

if __name__ == "__main__":
    name = sys.argv[1]
    if name.startswith("ear-"):
        ear(name[4:])
        sys.exit()
    if name == "speed":
        speed()
        sys.exit()
    if name.startswith("tune-"):
        tune(name[5:])
        sys.exit()
    lang, load = MODELS[name]
    run = load()
    for kind, pairs in recordings(lang).items():
        t0 = time.perf_counter()
        got = run([a for a, _ in pairs])
        work = (time.perf_counter() - t0) / len(pairs)
        seconds = sum(len(a) for a, _ in pairs) / 16000 / len(pairs)
        errors = [distance(words(t), words(g)) for (_, t), g in zip(pairs, got)]
        total = sum(len(words(t)) for _, t in pairs)
        perfect = sum(e == 0 for e in errors) / len(errors)
        print(f"TABLE | {name} | {kind} ({seconds:.1f} s) | {sum(errors) / total:.1%} wrong | {perfect:.0%} perfect | {work:.2f} s each |",
              flush=True)
        for i in sorted(range(len(errors)), key=lambda i: -errors[i] / max(1, len(words(pairs[i][1]))))[:4]:
            print(f"  ref: {pairs[i][1][:150]}\n  got: {got[i][:150]}", flush=True)
