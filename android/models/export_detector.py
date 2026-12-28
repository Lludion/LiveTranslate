"""Exports the language detector: sound in, "French rather than Hungarian" out.

    python export_detector.py out/models/detector

SpeechBrain's ECAPA-TDNN trained on 107 languages (VoxLingua107). The graph takes 16 kHz samples
[1, N] and gives log P(French) - log P(Hungarian), so that the app needs no signal processing.
"""
import os
import sys

import numpy as np
import torch
from speechbrain.inference.classifiers import EncoderClassifier
from torch import nn


class Pooling(nn.Module):
    """SpeechBrain's AttentiveStatisticsPooling for one recording, without the masks that batches need."""

    def __init__(self, asp):
        super().__init__()
        self.asp = asp

    def statistics(self, x, weights):
        mean = (weights * x).sum(2, keepdim=True)
        return mean, (weights * (x - mean) ** 2).sum(2, keepdim=True).clamp(min=self.asp.eps).sqrt()

    def forward(self, x, lengths=None):
        mean, std = self.statistics(x, torch.ones_like(x[:, :1]) / x.shape[2])
        context = torch.cat([x, mean.expand_as(x), std.expand_as(x)], 1)
        weights = self.asp.conv(self.asp.tanh(self.asp.tdnn(context))).softmax(2)
        return torch.cat(self.statistics(x, weights), 1)


class Detector(nn.Module):
    def __init__(self, model):
        super().__init__()
        stft, mel = model.mods.compute_features.compute_STFT, model.mods.compute_features.compute_fbanks
        self.hop, self.pad = stft.hop_length, stft.n_fft // 2
        self.amin, self.top_db = mel.amin, mel.top_db
        n, bins = stft.n_fft, stft.n_fft // 2 + 1
        assert stft.win_length == n and stft.center and stft.pad_mode == "constant"
        angle = 2 * np.pi * np.outer(np.arange(bins), np.arange(n)) / n
        window = stft.window.numpy()
        waves = np.concatenate([np.cos(angle) * window, np.sin(angle) * window])
        self.register_buffer("waves", torch.tensor(waves[:, None], dtype=torch.float32))
        log, mel.log_mel = mel.log_mel, False
        self.register_buffer("mel", mel(torch.eye(bins)[None])[0].detach())
        mel.log_mel = log
        self.ecapa, self.classifier = model.mods.embedding_model, model.mods.classifier
        labels = [model.hparams.label_encoder.ind2lab[i].split(":")[0] for i in range(len(model.hparams.label_encoder))]
        self.fr, self.hu = labels.index("fr"), labels.index("hu")

    def forward(self, audio):
        re, im = nn.functional.conv1d(audio[:, None], self.waves, stride=self.hop, padding=self.pad).chunk(2, 1)
        x = 10 * torch.log10(((re ** 2 + im ** 2).transpose(1, 2) @ self.mel).clamp(min=self.amin))
        x = torch.maximum(x, x.amax((1, 2), keepdim=True) - self.top_db)
        x = x - x.mean(1, keepdim=True)
        p = self.classifier(self.ecapa(x)).reshape(-1)
        return p[self.fr] - p[self.hu]


if __name__ == "__main__":
    os.makedirs(sys.argv[1], exist_ok=True)
    target = os.path.join(sys.argv[1], "model.onnx")
    model = EncoderClassifier.from_hparams("speechbrain/lang-id-voxlingua107-ecapa", savedir="/tmp/ecapa")
    model.eval()
    # Made-up "speech" of several lengths; the expected values come from SpeechBrain itself, untouched.
    rng = np.random.default_rng(0)
    sounds = [torch.tensor(np.cumsum(rng.standard_normal(n)) * 1e-3 * (1 + np.sin(np.arange(n) / 900)), dtype=torch.float32)[None]
              for n in (4800, 24000, 50321, 192000)]
    with torch.no_grad():
        detector = Detector(model)
        expected = [float(p[0, detector.fr] - p[0, detector.hu]) for p in (model.classify_batch(s)[0] for s in sounds)]
        detector.ecapa.asp = Pooling(detector.ecapa.asp)
        torch.onnx.export(detector, (sounds[1],), target, input_names=["audio"], output_names=["french"],
                          dynamic_axes={"audio": {1: "samples"}}, opset_version=17, dynamo=False)

    import onnxruntime
    session = onnxruntime.InferenceSession(target)
    for sound, want in zip(sounds, expected):
        got = float(session.run(None, {"audio": sound.numpy()})[0])
        print(f"{sound.shape[1] / 16000:.1f} s: SpeechBrain {want:+.4f}, exported {got:+.4f}")
        assert abs(want - got) < 0.02
    print(os.path.getsize(target) // 10 ** 6, "MB")
