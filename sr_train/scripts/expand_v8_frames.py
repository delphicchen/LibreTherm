#!/usr/bin/env python3
"""v8 → v8b / v8c warm start (sr_train/PLAN_V8.md): a trained v8-family burst checkpoint (F0 raw
frames + 2(F0−1) shift planes) widened to F frames + 2(F−1) planes, with --iir also an IIR channel
in front (v8c: [IIR current, F raw, planes]). Input layout: frames first, then (dx, dy) per history
frame, so channels are moved, not appended. The IIR channel takes the old current frame's weights
(it is also the skip), the raw current frame starts near zero; kept frames and planes keep theirs,
new ones start at randn × 1e-3. Works on the RepSRVGG form (every 4-D body.0.* weight).

    python scripts/expand_v8_frames.py --src v8_t0.pth --frames 5 --out v8b_init_f5.pth
    python scripts/expand_v8_frames.py --src v8_t0.pth --frames 3 --iir --out v8c_init_c3.pth
    python scripts/expand_v8_frames.py --src v6c_rep_init_full.pth --v6 --frames 3 --iir --out v8t_init_t64.pth

--v6: the source is a v6/v7 burst model (F0 frames, no shift planes) — Tiny's v8c starts from v6.
"""
import argparse
import torch

ap = argparse.ArgumentParser()
ap.add_argument('--src', required=True)
ap.add_argument('--frames', type=int, required=True)
ap.add_argument('--iir', action='store_true', help='v8c: IIR-denoised current frame as channel 0')
ap.add_argument('--out', required=True)
ap.add_argument('--key', default='params_ema')
ap.add_argument('--v6', action='store_true', help='source has F0 frames and no shift planes')
a = ap.parse_args()
sd = torch.load(a.src, map_location='cpu')
p = dict(sd.get(a.key, sd.get('params', sd)))
g = torch.Generator().manual_seed(8)
F, I = a.frames, int(a.iir)
for k, w in list(p.items()):
    if not (k.startswith('body.0.') and w.dim() == 4):
        continue
    F0 = w.shape[1] if a.v6 else (w.shape[1] + 2) // 3
    assert a.v6 or 3 * F0 - 2 == w.shape[1], f'{k}: {tuple(w.shape)} is not a v8 (frames + planes) input'
    new = torch.randn(w.shape[0], I + 3 * F - 2, *w.shape[2:], generator=g, dtype=w.dtype) * 1e-3
    n = min(F, F0)
    new[:, I:I + n] = w[:, :n]                                      # raw frames 0..n-1
    if I:
        new[:, 0] = w[:, 0]                                         # IIR current ← old current
        new[:, 1] = torch.randn(w.shape[0], *w.shape[2:], generator=g, dtype=w.dtype) * 1e-3
    if not a.v6:
        new[:, I + F:I + F + 2 * (n - 1)] = w[:, F0:F0 + 2 * (n - 1)]   # planes of kept history
    p[k] = new
    print(f'{k}: {tuple(w.shape)} -> {tuple(new.shape)}')
torch.save({'params': p}, a.out)
print('wrote', a.out)
