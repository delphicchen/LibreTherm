#!/usr/bin/env python3
"""v8 (PLAN_V8.md): a trained N-frame burst checkpoint (rep or plain) → one with `--extra` more
input channels (v8: the history's shift planes). The new channels' first-conv weights start
small and random, not zero, so they get a gradient from the first step; the rest is copied.

    python scripts/expand_burst_input.py v7_fin_net_g_10000.pth v8_rep_init_f64c24.pth --extra 4
"""
import argparse
import torch

ap = argparse.ArgumentParser()
ap.add_argument('src'); ap.add_argument('dst')
ap.add_argument('--extra', type=int, default=4)
ap.add_argument('--std', type=float, default=1e-3)
ap.add_argument('--key', default='params_ema')
a = ap.parse_args()
ck = torch.load(a.src, map_location='cpu')
sd = ck.get(a.key, ck.get('params', ck)) if isinstance(ck, dict) else ck
out = {}
g = torch.Generator().manual_seed(8)
for k, v in sd.items():
    if k.startswith('body.0.') and k.endswith('weight') and v.dim() == 4:
        new = torch.randn(v.shape[0], a.extra, *v.shape[2:], generator=g) * a.std
        v = torch.cat([v, new.to(v.dtype)], 1)
        print(k, tuple(v.shape))
    out[k] = v.clone()
torch.save({'params': out}, a.dst)
