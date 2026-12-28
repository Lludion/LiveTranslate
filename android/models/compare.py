"""Compares speech recognition models on real French and Hungarian recordings.

    python compare.py <parakeet|canary|whisper-onnx|whisper-cpp|whisper-ct2|whisper-large|language-tiny|language-base> <folder for models>

Recordings are from FLEURS: short phrases cut out of read sentences, the same with room echo and
background noise at low volume (like a phone on a table), and whole noisy sentences.
Every model that accepts a language is given the right one.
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

import numpy as np
import soundfile as sf
from huggingface_hub import hf_hub_download

name, folder = sys.argv[1:3]
RELEASE = "https://github.com/Lludion/LiveTranslate/releases/download/models-v1/"
HF = "https://huggingface.co/datasets/"


def words(text):
    return re.findall(r"\w+", unicodedata.normalize("NFC", text).lower())


def distance(a, b):
    row = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        prev, row[0] = row[0], i
        for j, y in enumerate(b, 1):
            prev, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, prev + (x != y))
    return row[-1]


def stream(archive, text, count):
    seen, out = set(), []
    with urllib.request.urlopen(archive) as r, tarfile.open(fileobj=r, mode="r|gz") as tar:
        for m in tar:
            t = text.get(os.path.basename(m.name)) or text.get(os.path.splitext(os.path.basename(m.name))[0])
            if not m.isfile() or not t or t in seen:
                continue
            audio, rate = sf.read(io.BytesIO(tar.extractfile(m).read()), dtype="float32")
            assert rate == 16000
            if len(audio) > 20 * rate:
                continue
            seen.add(t)
            out.append((audio, t))
            if len(out) == count:
                break
    return out


def table(url):
    return csv.reader(io.StringIO(urllib.request.urlopen(url).read().decode()), delimiter="\t", quoting=csv.QUOTE_NONE)


def noisy(pairs):
    rng = np.random.default_rng(0)
    out = []
    for audio, t in pairs:
        n = 4000
        echo = rng.standard_normal(n) * np.exp(-np.arange(n) / 900) * 0.06
        echo[0] = 1
        wet = np.convolve(audio, echo)[: len(audio)]
        spectrum = np.fft.rfft(rng.standard_normal(len(wet)))
        noise = np.fft.irfft(spectrum / np.sqrt(np.arange(len(spectrum)) + 20), len(wet))
        noise *= np.sqrt((wet ** 2).mean() / (noise ** 2).mean()) * 10 ** (-18 / 20)  # 18 dB
        mix = wet + noise
        out.append(((mix / np.abs(mix).max() * 0.1).astype(np.float32), t))
    return out


def phrases(pairs, lang, model):
    """The parts between natural pauses, 1 to 8 words long: what the app gets in a conversation."""
    from faster_whisper.vad import VadOptions, get_speech_timestamps
    out = []
    for audio, text in pairs:
        ref = words(text)
        found = [w for s in model.transcribe(audio, language=lang, word_timestamps=True)[0] for w in s.words]
        if len(found) != len(ref):  # the words cannot be matched with the reference text
            continue
        options = VadOptions(min_silence_duration_ms=220, speech_pad_ms=100, min_speech_duration_ms=250)
        for part in get_speech_timestamps(audio, options):
            a, b = part["start"], part["end"]
            inside = [r for r, w in zip(ref, found) if a <= (w.start + w.end) * 8000 <= b]
            if 1 <= len(inside) <= 8:
                out.append((np.concatenate([audio[a:b], np.zeros(6000, np.float32)]), " ".join(inside)))
    return out[:60]


primer = {}


def load_sets():
    from faster_whisper import WhisperModel
    cutter = WhisperModel("large-v3-turbo", compute_type="int8", cpu_threads=4)
    sets = {}
    for lang, fleurs in (("fr", "fr_fr"), ("hu", "hu_hu")):
        base = HF + f"google/fleurs/resolve/main/data/{fleurs}/"
        dev = stream(base + "audio/dev.tar.gz", {r[1]: r[2] for r in table(base + "dev.tsv")}, 50)
        primer[lang] = min((c for c, _ in dev), key=lambda c: abs(len(c) - 5.5 * 16000))
        read = stream(base + "audio/test.tar.gz", {r[1]: r[2] for r in table(base + "test.tsv")}, 70)
        short = phrases(read, lang, cutter)
        sets[lang, "phrases"] = short
        sets[lang, "phrases, noisy"] = noisy(short)
    return sets


import pickle  # noqa: E402  (cutting takes much longer than the comparison: do it once for all models)

CUT = "/tmp/phrases.pickle"
if os.path.exists(CUT):
    sets, primer = pickle.load(open(CUT, "rb"))
else:
    sets = load_sets()
    pickle.dump((sets, primer), open(CUT, "wb"))


def fetch(asset, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    if not os.path.exists(path):
        urllib.request.urlretrieve(RELEASE + asset, path)
    return path


def onnx(recognizer, options=None):
    def run(audio, lang):
        s = recognizer.create_stream()
        for k, v in (options(lang) if options else {}).items():
            s.set_option(k, v)
        s.accept_waveform(16000, audio)
        recognizer.decode_stream(s)
        return s.result.text
    return run


if name == "parakeet":
    import sherpa_onnx
    p = {f: fetch(f"parakeet-{f}", f"{folder}/parakeet/{f}")
         for f in ("encoder.onnx", "encoder.weights", "decoder.onnx", "joiner.onnx", "tokens.txt")}
    run = onnx(sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=p["encoder.onnx"], decoder=p["decoder.onnx"], joiner=p["joiner.onnx"], tokens=p["tokens.txt"],
        model_type="nemo_transducer", num_threads=4))
elif name == "parakeet-primed":
    # Speech in the wanted language goes first, so that the model settles on it; its text is cut off again.
    import sherpa_onnx
    p = {f: fetch(f"parakeet-{f}", f"{folder}/parakeet/{f}")
         for f in ("encoder.onnx", "encoder.weights", "decoder.onnx", "joiner.onnx", "tokens.txt")}
    model = sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=p["encoder.onnx"], decoder=p["decoder.onnx"], joiner=p["joiner.onnx"], tokens=p["tokens.txt"],
        model_type="nemo_transducer", num_threads=4)
    print("primers:", {k: None if v is None else len(v) / 16000 for k, v in primer.items()})

    def run(audio, lang):
        first = primer[lang] * (np.abs(audio).max() / np.abs(primer[lang]).max())
        s = model.create_stream()
        s.accept_waveform(16000, np.concatenate([first, np.zeros(8000, np.float32), audio]))
        model.decode_stream(s)
        start = len(first) / 16000 + 0.25
        return "".join(t for t, at in zip(s.result.tokens, s.result.timestamps) if at >= start).strip()
elif name == "canary":
    import sherpa_onnx
    p = [hf_hub_download("bnoordhuis/canary-1b-v2-sherpa-onnx-nl-int8", f)
         for f in ("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt")]
    print("files from", p[0], file=sys.stderr)
    run = onnx(sherpa_onnx.OfflineRecognizer.from_nemo_canary(*p, src_lang="fr", tgt_lang="fr", num_threads=4),
               lambda lang: {"src_lang": lang, "tgt_lang": lang})
elif name.startswith("whisper-onnx"):
    import sherpa_onnx
    p = [fetch(f"whisper-{f}", f"{folder}/whisper/{f}") for f in ("encoder.onnx", "decoder.onnx", "tokens.txt")]
    run = onnx(sherpa_onnx.OfflineRecognizer.from_whisper(*p, language="", num_threads=4,
                                                         tail_paddings=int((name.split("-") + ["1000"])[2])),
               lambda lang: {"language": lang, "max_tokens_per_second": "20"})
elif name.startswith("language-"):  # French or Hungarian, by ear, with a small Whisper
    import subprocess
    import sherpa_onnx
    size = name.split("-")[1]
    archive = f"sherpa-onnx-whisper-{size}"
    subprocess.run(f"curl -fsSL https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/{archive}.tar.bz2 "
                   f"| tar xj -C /tmp", shell=True, check=True)
    p = [f"/tmp/{archive}/{size}-{f}" for f in ("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt")]
    print("bytes:", [os.path.getsize(f) for f in p])
    small = sherpa_onnx.OfflineRecognizer.from_whisper(*p, language="", num_threads=4)
    for (lang, kind), pairs in sets.items():
        t0, right = time.perf_counter(), 0
        for audio, _ in pairs:
            s = small.create_stream()
            s.set_option("language_candidates", "fr,hu")
            s.set_option("max_tokens_per_second", "1")
            s.accept_waveform(16000, audio)
            small.decode_stream(s)
            right += s.result.lang.strip("<|>") == lang
        print(f"TABLE | {name} | {lang} | {kind} | {right}/{len(pairs)} right | {(time.perf_counter() - t0) / len(pairs):.2f} s each |")
    sys.exit()
elif name == "whisper-cpp":
    from pywhispercpp.model import Model
    path = hf_hub_download("ggerganov/whisper.cpp", "ggml-large-v3-turbo-q5_0.bin")
    model = Model(path, n_threads=4, print_progress=False, print_realtime=False, params_sampling_strategy=1)

    def run(audio, lang):
        # Only encode the length of the sentence (50 steps per second) instead of always 30 seconds.
        steps = min(1500, int(len(audio) / 320) + 128)
        return " ".join(s.text for s in model.transcribe(audio, language=lang, audio_ctx=steps, no_context=True,
                                                        beam_search={"beam_size": 5, "patience": -1.0}))
else:
    from faster_whisper import WhisperModel
    model = WhisperModel("large-v3-turbo" if name == "whisper-ct2" else "large-v3", compute_type="int8", cpu_threads=4)

    def run(audio, lang):
        return " ".join(s.text for s in model.transcribe(audio, language=lang, beam_size=5)[0])

run(next(iter(sets.values()))[0][0], "fr")  # warm-up
for (lang, kind), pairs in sets.items():
    errors = total = bad = 0
    work = speech = 0.0
    for audio, text in pairs:
        t0 = time.perf_counter()
        got = run(audio, lang)
        work += time.perf_counter() - t0
        speech += len(audio) / 16000
        d = distance(words(text), words(got))
        if d > 1.5 * len(words(text)) or d >= 4 and bad < 6:
            bad += 1
            print(f"  ref: {text}\n  got: {got[:200]}", flush=True)
        errors += d
        total += len(words(text))
    print(f"TABLE | {name} | {lang} | {kind} | {errors / total:.1%} | {work / speech:.2f} |", flush=True)
