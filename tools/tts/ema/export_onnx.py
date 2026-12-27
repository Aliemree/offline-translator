#!/usr/bin/env python3
"""Exports EMA Lightning's acoustic model and decoder to three ONNX graphs the app runs through MNN.

Usage (with the package source of github.com/canberk7/ema-lightning at release 1.3.0 on PYTHONPATH):
  export_onnx.py --weights DIR --out DIR

DIR holds ema.pt and decoder.pt of huggingface.co/canberkkkkkk/ema-lightning at the revision in
make_ema_pack.py. The graphs take one sentence (batch 1, no padding), so every mask of the package
is all true and is left out:

  text.onnx     ids (1, L) int64                              -> h (1, L, 224), dur (1, L) frames per letter
  align.onnx    h, cw (1, L) int64, cg (1, L), fw (1, T) int64,
                fg (1, T)                                     -> cond (1, T, 224), one condition per frame
  step.onnx     x (1, T, 64), cond, t (1)                     -> x1 = x + (1 - t) v(x, t | cond)
  decoder.onnx  z (1, T, 64)                                  -> audio (1, T * 1920) at 48 kHz

The four sampling steps run in the glue (step.onnx at t = 0, 1/4, 1/2, 3/4, re-noised between steps as
Acoustic.sound_stage does): unrolled in one graph, MNN stores the generator's weights once per step.

cw / fw are the word of each letter / frame, cg / fg their positions on the letter timeline (the
aligner's letter_pos layout, computed in the app's glue from the durations, as
Acoustic.sound_stage and Aligner.forward compute them). The script checks every graph against the
PyTorch modules on random input of two lengths and prints the largest difference.
"""
import argparse
import math
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch
import torch.nn as nn
import torch.nn.functional as F
from ema_lightning.decoder import Upsample, load_decoder
from ema_lightning.model import apply_rope, load_acoustic, masked_group_norm, rope


class TextGraph(nn.Module):
    """Acoustic.text_stage; ONNX has no expm1, so the duration head computes exp(x) - 1."""

    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, ids):
        mask = torch.ones_like(ids, dtype=torch.bool)
        h = self.model.text(ids, mask)
        d = self.model.chardur
        m = mask[:, None].float()
        x = masked_group_norm(F.silu(d.net[0](h.transpose(1, 2) * m)), d.net[2], m) * m
        x = masked_group_norm(F.silu(d.net[4](x)), d.net[6], m)
        log_d = d.out(x.transpose(1, 2)).squeeze(-1)
        return h, (torch.exp(log_d.clamp(max=6.0)) - 1.0).clamp(min=1e-3)


class AlignGraph(nn.Module):
    """The aligner of Acoustic.sound_stage with its letter and frame positions given."""

    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, h, cw, cg, fw, fg):
        a = self.model.aligner
        B, L, D = h.shape
        T = fw.shape[1]
        q = a.q(a.frame_q.expand(B, T, D)).view(B, T, a.h, a.dh).transpose(1, 2)
        k = a.k(h).view(B, L, a.h, a.dh).transpose(1, 2)
        v = a.v(h).view(B, L, a.h, a.dh).transpose(1, 2)
        q = apply_rope(q, *(t[:, None] for t in rope(fg * a.pos_scale, a.dh)))
        k = apply_rope(k, *(t[:, None] for t in rope(cg * a.pos_scale, a.dh)))
        logits = (q @ k.transpose(-2, -1)) / math.sqrt(a.dh) * a.log_temp.exp()
        sig2 = (a.log_sigma.exp() ** 2).view(1, a.h, 1, 1)
        dist2 = ((fg[:, :, None] - cg[:, None, :]) ** 2)[:, None]
        logits = logits - a.bias_w.view(1, a.h, 1, 1) * dist2 / (2 * sig2)
        rel = cw[:, None, :] - fw[:, :, None]
        allow = (rel >= -a.lookback) & (rel <= a.lookahead)
        attn = logits.masked_fill(~allow[:, None], -1e4).softmax(-1) * allow[:, None].float()
        return a.o((attn @ v).transpose(1, 2).reshape(B, T, D))


class StepGraph(nn.Module):
    """One sampling step of Acoustic.sound_stage: the clean latents predicted from x at time t."""

    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, x, cond, t):
        m = self.model
        cos, sin = rope(torch.arange(x.shape[1]), m.dh)
        fmask = torch.ones(x.shape[:2], dtype=torch.bool)
        return x + (1 - t) * m.backbone(x, cond, t, fmask, cos, sin)


def sound_stage(align, step, model, h, cw, cg, fw, fg, noise):
    """Acoustic.sound_stage from the two graphs' modules, as the glue runs them."""
    cond = align(h, cw, cg, fw, fg)
    x = noise[:, 0]
    times = model.times
    for k, t in enumerate(times):
        x1 = step(x, cond, torch.tensor([t]))
        if k + 1 < len(times):
            x = (1 - times[k + 1]) * noise[:, k + 1] + times[k + 1] * x1
    return x1


class DecoderGraph(nn.Module):
    def __init__(self, decoder):
        super().__init__()
        self.decoder = decoder

    def forward(self, z):
        return self.decoder(z.transpose(1, 2), None)


def positions(cw, cp, fw, fp, n_words):
    """Aligner.forward's letter_pos timeline: (cg, fg) from words and in-word positions."""
    wlen = torch.zeros(1, n_words).scatter_add_(1, cw, torch.ones_like(cp)).clamp(min=1.0)
    woff = wlen.cumsum(-1) - wlen
    return woff.gather(1, cw) + cp * wlen.gather(1, cw), woff.gather(1, fw) + fp * wlen.gather(1, fw)


def sample(model, L, T, seed):
    g = torch.Generator().manual_seed(seed)
    ids = torch.randint(2, len(model.vocab), (1, L), generator=g)
    cw = torch.sort(torch.randint(0, max(1, L // 5), (1, L), generator=g)).values
    cw = torch.unique(cw, return_inverse=True)[1].view(1, L)
    n = int(cw.max()) + 1
    fw = torch.sort(torch.randint(0, n, (1, T), generator=g)).values
    cp, fp = torch.rand(1, L, generator=g), torch.rand(1, T, generator=g)
    cg, fg = positions(cw, cp, fw, fp, L)
    h = torch.randn(1, L, model.d, generator=g)
    noise = torch.randn(1, len(model.times), T, model.latent_dim, generator=g)
    return ids, h, cw, cg, fw, fg, noise


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--weights", required=True, type=Path)
    p.add_argument("--out", required=True, type=Path)
    a = p.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    model = load_acoustic(a.weights / "ema.pt", "cpu")
    decoder = load_decoder(a.weights / "decoder.pt", "cpu")
    # The package's CPU kernel for the transposed convolutions is a workaround for oneDNN's first-call cost;
    # the graph uses the standard operator, which computes the same values.
    Upsample.forward = nn.ConvTranspose1d.forward
    text, align, step, dec = (TextGraph(model).eval(), AlignGraph(model).eval(), StepGraph(model).eval(),
                              DecoderGraph(decoder).eval())
    ids, h, cw, cg, fw, fg, noise = sample(model, 40, 70, 0)
    cond = align(h, cw, cg, fw, fg).detach()
    with torch.no_grad():
        torch.onnx.export(text, (ids,), a.out / "text.onnx", input_names=["ids"], output_names=["h", "dur"],
                          dynamic_axes={"ids": {1: "L"}, "h": {1: "L"}, "dur": {1: "L"}}, opset_version=17, dynamo=False)
        torch.onnx.export(align, (h, cw, cg, fw, fg), a.out / "align.onnx",
                          input_names=["h", "cw", "cg", "fw", "fg"], output_names=["cond"],
                          dynamic_axes={"h": {1: "L"}, "cw": {1: "L"}, "cg": {1: "L"}, "fw": {1: "T"}, "fg": {1: "T"},
                                        "cond": {1: "T"}}, opset_version=17, dynamo=False)
        torch.onnx.export(step, (noise[:, 0], cond, torch.tensor([0.25])), a.out / "step.onnx",
                          input_names=["x", "cond", "t"], output_names=["x1"],
                          dynamic_axes={"x": {1: "T"}, "cond": {1: "T"}, "x1": {1: "T"}}, opset_version=17, dynamo=False)
        torch.onnx.export(dec, (noise[:, 0],), a.out / "decoder.onnx", input_names=["z"], output_names=["audio"],
                          dynamic_axes={"z": {1: "T"}, "audio": {1: "S"}}, opset_version=17, dynamo=False)
    sessions = {n: ort.InferenceSession(str(a.out / f"{n}.onnx")) for n in ("text", "align", "step", "decoder")}

    def onnx_sound(h, cw, cg, fw, fg, noise):
        cond = sessions["align"].run(None, {"h": h, "cw": cw, "cg": cg, "fw": fw, "fg": fg})[0]
        x = noise[:, 0]
        for k, t in enumerate(model.times):
            x1 = sessions["step"].run(None, {"x": x, "cond": cond, "t": np.array([t], np.float32)})[0]
            if k + 1 < len(model.times):
                x = (1 - model.times[k + 1]) * noise[:, k + 1] + model.times[k + 1] * x1
        return x1

    for L, T, seed in ((23, 51, 1), (97, 260, 2)):
        ids, h, cw, cg, fw, fg, noise = sample(model, L, T, seed)
        with torch.no_grad():
            ref = {"text": [t.numpy() for t in text(ids)],
                   "sound": [sound_stage(align, step, model, h, cw, cg, fw, fg, noise).numpy()],
                   "decoder": [dec(noise[:, 0]).numpy()]}
        got = {
            "text": sessions["text"].run(None, {"ids": ids.numpy()}),
            "sound": [onnx_sound(h.numpy(), cw.numpy(), cg.numpy(), fw.numpy(), fg.numpy(), noise.numpy())],
            "decoder": sessions["decoder"].run(None, {"z": noise[:, 0].numpy()}),
        }
        for name in ref:
            diff = max(float(np.abs(r - g).max()) for r, g in zip(ref[name], got[name]))
            print(f"L={L} T={T} {name}: max |onnx - torch| {diff:.2e}")


if __name__ == "__main__":
    main()
