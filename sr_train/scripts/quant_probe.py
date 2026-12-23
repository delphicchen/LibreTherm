#!/usr/bin/env python3
"""What quantizing the shipped v8c models costs, on real MAG160 recordings (.mgt).

Builds the app's v8c input (IIR frame, 3 aligned raw frames, 4 shift planes) and compares, in
8-bit levels against the fp32 network: fp16 everywhere, int8 weights alone, int8 / int16
activations alone, and which layers the weight error comes from. PyTorch only, no tflite.

    python sr_train/scripts/quant_probe.py --pth <folded v8c .pth> [--transpose] mgt/*.mgt
"""
import argparse
import os
import pathlib
import sys

import numpy as np
import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from export_litert import ThermalSR, read_pth  # noqa: E402
from v8_shift import estimate                   # noqa: E402


def read_mgt(path):
    import struct
    d = open(path, 'rb').read()
    _v, hdr, w, h = struct.unpack_from('<4H', d, 4)
    hdr = max(hdr, 32)
    st = 4 + w * h * 2
    return [np.frombuffer(d, '<i2', w * h, hdr + i * st + 4).reshape(h, w).astype(np.float32) / 100
            for i in range((len(d) - hdr) // st)]


def v8c_inputs(path, every, F=3, warm=12, turn=False):
    """The network's input every [every] frames: (h, w, 1 + F + 2(F-1)), 0..1 on the IIR
    frame's 1-99 % range. The IIR is a plain copy of TemporalDenoise (k = 2, no shutter logic)."""
    fr = read_mgt(path)
    if turn:
        fr = [np.ascontiguousarray(f.T) for f in fr]
    out, avg = [], fr[0].copy()
    for i, f in enumerate(fr):
        if i:
            d = f - avg
            s = max(1.4826 * np.median(np.abs(d)), 0.01)
            wgt = 2 / 3 * np.exp(-np.minimum((d / (3 * s)) ** 2, 6))
            avg = f - wgt * d
        if i < warm or (i - warm) % every:
            continue
        lo, hi = np.percentile(avg, 1), np.percentile(avg, 99)
        n = lambda a: np.clip((a - lo) / max(hi - lo, 0.01), 0, 1).astype(np.float32)
        cur = n(f)
        pl, sh = [n(avg), cur], []
        for k in range(1, F):
            hst = n(fr[i - k])
            d, ok, _ = estimate(cur.astype(float), hst.astype(float))
            if not ok:
                pl.append(cur); sh += [0, 0]
                continue
            wx, wy = int(np.rint(d[0])), int(np.rint(d[1]))
            r = np.roll(hst, (-wy, -wx), (0, 1))
            yy, xx = np.mgrid[0:f.shape[0], 0:f.shape[1]]
            bad = (xx + wx < 0) | (xx + wx >= f.shape[1]) | (yy + wy < 0) | (yy + wy >= f.shape[0])
            pl.append(np.where(bad, cur, r)); sh += [d[0] - wx, d[1] - wy]
        out.append(np.stack(pl + [np.full_like(cur, s) for s in sh], -1).astype(np.float32))
    return out


def v6_inputs(path, every, F=3, warm=12, turn=False):
    """The v6 / micro sizes' input: the IIR's frames (current, t-1, t-2) on the current one's range."""
    fr = read_mgt(path)
    if turn:
        fr = [np.ascontiguousarray(f.T) for f in fr]
    out, avg, past = [], fr[0].copy(), [fr[0]]
    for i, f in enumerate(fr):
        if i:
            d = f - avg
            s = max(1.4826 * np.median(np.abs(d)), 0.01)
            avg = f - 2 / 3 * np.exp(-np.minimum((d / (3 * s)) ** 2, 6)) * d
            past = [avg] + past[:F - 1]
        if i < warm or (i - warm) % every:
            continue
        lo, hi = np.percentile(avg, 1), np.percentile(avg, 99)
        out.append(np.stack([np.clip((a - lo) / max(hi - lo, 0.01), 0, 1) for a in past], -1).astype(np.float32))
    return out


def stats(a, b):
    d = np.abs(a - b).ravel() * 255
    return f'mean {d.mean():6.3f}  p99 {np.percentile(d, 99):6.2f}  p99.99 {np.percentile(d, 99.99):6.2f}  max {d.max():6.2f}'


def q_weight(w, bits=8):
    m = 2 ** (bits - 1) - 1
    s = w.abs().amax((1, 2, 3), keepdim=True) / m
    return torch.round(w / s).clamp(-m, m) * s


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--pth', required=True)
    ap.add_argument('--transpose', action='store_true')
    ap.add_argument('--n', type=int, default=16)
    ap.add_argument('mgt', nargs='+')
    a = ap.parse_args()
    torch.set_num_threads(6)
    m = ThermalSR(*read_pth(a.pth)).eval()
    print(f'{len(m.convs)} convs, {m.frames} in, {sum(p.numel() for p in m.parameters()):,} params')
    data = []
    for f in a.mgt:
        data += v8c_inputs(f, 60, turn=a.transpose)[:4]
    np.random.default_rng(0).shuffle(data)
    cal, test = data[:a.n // 2], data[a.n // 2:a.n // 2 + a.n // 2]
    print(len(data), 'inputs;', len(cal), 'calibration', len(test), 'test')
    run = lambda net, xs: np.concatenate([net(torch.from_numpy(x)[None]).float().numpy() for x in xs])
    with torch.no_grad():
        ref = run(m, test)
        orig = [c.weight.data.clone() for c in m.convs]
        try:
            h = ThermalSR(*read_pth(a.pth)).eval().half()
            y = np.concatenate([h(torch.from_numpy(x)[None].half()).float().numpy() for x in test])
            print('fp16 everywhere     ', stats(y, ref), flush=True)
        except RuntimeError as e:
            print('fp16:', e)
        # activation ranges
        rng = {}
        hooks = [md.register_forward_hook(lambda _m, _i, o, k=k: rng.__setitem__(
            k, (min(rng.get(k, (0, 0))[0], float(o.min())), max(rng.get(k, (0, 0))[1], float(o.max())))))
            for k, md in enumerate([x for p in zip(m.convs, list(m.acts) + [None]) for x in p if x is not None])]
        run(m, cal)
        for x in hooks: x.remove()
        mods = [x for p in zip(m.convs, list(m.acts) + [None]) for x in p if x is not None]

        def acts(bits):
            hs = []
            for k, md in enumerate(mods):
                lo, hi = rng[k]
                if bits == 8:
                    s = (hi - lo) / 255
                    f = lambda _m, _i, o, s=s, lo=lo, hi=hi: (torch.round((o.clamp(lo, hi) - lo) / s) * s + lo)
                else:
                    s = max(-lo, hi) / 32767
                    f = lambda _m, _i, o, s=s: torch.round(o / s).clamp(-32767, 32767) * s
                hs.append(md.register_forward_hook(f))
            return hs

        def weights(sel):
            for k, c in enumerate(m.convs):
                c.weight.data = q_weight(orig[k]) if sel(k) else orig[k]
        for name, sel, b in (('w8 only', lambda k: 1, 0), ('a16 only', lambda k: 0, 16), ('a8 only', lambda k: 0, 8),
                             ('a16w8', lambda k: 1, 16), ('a8w8', lambda k: 1, 8),
                             ('a16w8, ends float', lambda k: 0 < k < len(orig) - 1, 16)):
            weights(sel); hs = acts(b) if b else []
            print(f'{name:20s}', stats(run(m, test), ref), flush=True)
            for x in hs: x.remove()
        one = []
        for j in range(len(orig)):
            weights(lambda k: k == j)
            d = np.abs(run(m, test[:3]) - ref[:3]) * 255
            one.append((d.mean(), d.max(), j))
        print('w8 one layer at a time (mean / max, layer):', [f'{x:.2f}/{y:.1f} #{j}' for x, y, j in sorted(one, reverse=True)[:8]])
        weights(lambda k: 0)


if __name__ == '__main__':
    main()
