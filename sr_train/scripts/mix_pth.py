#!/usr/bin/env python3
"""Two folded checkpoints of one network averaged weight by weight: (1 − w)·a + w·b. Useful when b was trained on from a:
v9s is v9 half-way to its fine-tune on scenes out of focus (PLAN_V9.md).

  python scripts/mix_pth.py v9_c3_k80_10000.pth v9d_c3_d30_6000.pth 0.5 c3_mix50.pth
"""
import sys
import torch


def mix(a, b, w):
    assert a.keys() == b.keys() and all(a[k].shape == b[k].shape for k in a), 'not the same network'
    return {k: a[k] * (1 - w) + b[k] * w for k in a}


if __name__ == '__main__':
    pa, pb, w, out = sys.argv[1:5]
    a, b = (torch.load(p, map_location='cpu', weights_only=True) for p in (pa, pb))
    torch.save({**b, 'params': mix(a['params'], b['params'], float(w))}, out)
