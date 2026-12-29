#!/usr/bin/env python3
"""How like an X3's own picture the training's made-up one is: noise in flat parts and beside edges, edge width, the dip beside
an edge. usage: x3_like.py real.npy (n, 288, 384 uint8) val_dir init.pth hr_dir   (PLAN_V9.md 12-30)"""
import sys, glob, pathlib, copy, yaml, numpy as np, cv2, torch
R = pathlib.Path(__file__).resolve().parents[1]; sys.path[:0] = [str(R)]
from thermal_arch import thermal_v9 as v9      # noqa: E402


def stats(f, moves):
    """f (n, h, w) on 0..1 of its display range; moves: [(dx, dy)] from frame i to i + 1."""
    H, W = f.shape[1:]; Y, X = np.mgrid[0:H, 0:W].astype(np.float32); sm = lambda a, s: cv2.GaussianBlur(a, (0, 0), s); fl, ne, w, ov = [], [], [], []
    for i, (dx, dy) in enumerate(moves):
        if np.hypot(dx, dy) > .25: continue
        a, b = f[i], f[i + 1]; d = (cv2.remap(b, X + np.float32(dx), Y + np.float32(dy), cv2.INTER_CUBIC) - a) / 2 ** .5
        g = np.hypot(cv2.Sobel(sm(a, 1), -1, 1, 0) / 8, cv2.Sobel(sm(a, 1), -1, 0, 1) / 8); k = np.ones((9, 9)); c = np.s_[12:-12, 12:-12]
        n = cv2.dilate((g > .02).astype(np.uint8), k) > 0; q = cv2.dilate((g > .004).astype(np.uint8), k) == 0; mad = lambda z: 1.4826 * np.median(abs(z - np.median(z)))
        if q[c].sum() > 300: fl.append(mad(d[c][q[c]]))
        if n[c].sum() > 300: ne.append(mad(d[c][n[c]]))
    for a in f[::max(1, len(f) // 20)]:
        s = sm(a, .8); gx, gy = cv2.Sobel(s, -1, 1, 0) / 8, cv2.Sobel(s, -1, 0, 1) / 8; g = np.hypot(gx, gy)
        p = (g == cv2.dilate(g, np.ones((7, 7)))) & (g > .04); p[:14] = p[-14:] = False; p[:, :14] = p[:, -14:] = False; t = np.arange(-10, 10.01, .25, dtype=np.float32)
        for y, x in zip(*np.nonzero(p)):
            ux, uy = gx[y, x] / g[y, x], gy[y, x] / g[y, x]; q = sum(cv2.remap(a, np.float32(x + t * ux - k * uy)[None], np.float32(y + t * uy + k * ux)[None], cv2.INTER_LINEAR)[0] / 3 for k in (-1, 0, 1)); i0 = i1 = 40
            while i0 > 0 and q[i0 - 1] < q[i0]: i0 -= 1
            while i1 < 80 and q[i1 + 1] > q[i1]: i1 += 1
            A = q[i1] - q[i0]
            if A < .17: continue
            n = (q[i0:i1 + 1] - q[i0]) / A; w.append((np.argmax(n > .9) - np.argmax(n > .1)) * .25); ov.append((np.median(q[max(0, i0 - 12):max(1, i0 - 4)]) - q[i0]) / A)
    pc = lambda z, p: np.percentile(z, p).round(3) if len(z) else None
    return f"flat noise {np.mean(fl) * 1e3 if fl else -1:5.2f}  beside edges {np.mean(ne) * 1e3 if ne else -1:5.2f} (1/1000 of the range) | edge width p10 25 50 75 {pc(w, [10, 25, 50, 75])} px | dip p50 p75 {pc(ov, [50, 75])} | {len(w)} edges"


if __name__ == '__main__':
    f = np.load(sys.argv[1]).astype(np.float32); lo, hi = np.percentile(f, 1), np.percentile(f, 99.9); f = np.clip((f - lo) / (hi - lo), 0, 1); win = cv2.createHanningWindow((384, 288), cv2.CV_32F)
    print('real      ', stats(f, [cv2.phaseCorrelate(cv2.GaussianBlur(f[i], (0, 0), 1), cv2.GaussianBlur(f[i + 1], (0, 0), 1), win)[0] for i in range(len(f) - 1)]), flush=True)
    src = open(R / 'scripts/train_v9.py').read(); src = src[:src.index('# fixed clips to judge by')]; args = sys.argv[2:]
    dev = torch.device('cuda' if torch.cuda.is_available() else 'cpu'); vf = sorted(glob.glob(args[0] + '/*'))[::8][:12]
    ims = torch.stack([torch.from_numpy(cv2.imread(p, 0)[:480, :480].copy())[None].float() / 255 for p in vf]).to(dev)
    for name, extra in (('as before ', []), ('sharpened ', ['--x3sharp']), *((f'try {t} ', ['--x3sharp', t]) for t in args[3:])):
        g = {}; sys.argv = ['t', '--hr', args[2], '--val', args[0], '--init', args[1], '--out', '/tmp/x3like', '--x3', '--optics', '.5', '--iters', '1'] + extra[:1]
        exec(compile(src.replace('pathlib.Path(__file__)', f"pathlib.Path('{R}/scripts/x.py')"), 't', 'exec'), g); o = copy.deepcopy(g['opt']); o['camera_sharp'] = {**g['SHARP'], **(eval(extra[1]) if len(extra) > 1 else {})} if extra else None; o['sensor_span_c'] = [10., 40.]; o['camera_sharp_prob'] = 1.; o['sensor_prob'] = 1.; o['grey_levels'] = [150, 250]
        F, M = [], []; gen = torch.Generator(dev).manual_seed(3); np.random.seed(1); torch.manual_seed(1); out = []
        for i in range(0, 12, 4):
            j = torch.randint(0, len(g['K1']), (4,)); q, k = ims[i:i + 4], g['K1'][j]
            with torch.no_grad(): c = v9.synth_clip(q, k, o, 10, gen, g['K2'][j], regime='still')
            for z in range(4): out.append(c['raw'][z, :, 0].cpu().numpy())
        S = [stats(np.ascontiguousarray(z), [(0, 0)] * 9) for z in out]
        num = [[float(x) if x not in ('None',) else np.nan for x in __import__('re').findall(r'-?\d+\.\d+|None', s.split('(1/1000')[0])] for s in S]
        al = np.concatenate(out); print(name, 'flat %.2f beside edges %.2f |' % tuple(np.nanmedian([[np.nan if q < 0 else q for q in n] for n in num], 0)), stats(al, []).split('| ', 1)[1], flush=True)
