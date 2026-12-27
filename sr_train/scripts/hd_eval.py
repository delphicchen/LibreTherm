# The app's "high quality" picture (sr_accum.h: Thermal SR averaged over time) measured with the
# app's own C++ code, on sequences prepared once by the app's chain (TemporalDenoise + v8c):
#   synthetic  a CIDIS picture moved as a hand, a pan, not at all, or with an object crossing it,
#              through the sensor's blur, noise and fixed pattern: PSNR and sharpness against truth
#   real       a .mgt recording: how much the picture changes from frame to frame once its movement
#              is taken out (sand, wobbling lines), how steep its strong edges are, and how far it
#              strays from what the sensor says (ghosts)
# usage (from sr_train, any env with numpy, opencv, torch; g++):
#   python scripts/hd_eval.py prepare --net v8c_folded.pth --out seq --cidis cidis/dataset/thermal/val
#   python scripts/hd_eval.py prepare --net v8c_folded.pth --out seq --mgt rec.mgt --frames 0:150
#   python scripts/hd_eval.py score --out seq
import argparse, ctypes as C, glob, multiprocessing as mp, os, subprocess, sys, tempfile
import cv2, numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [HERE, os.path.dirname(HERE)]
import v8_shift as vs
CPP = os.path.join(HERE, '../../android2/app/src/main/cpp')
N, SKIP = 30, 7                          # a synthetic sequence's frames; those before the first kept one
K3 = np.ones((3, 3), np.uint8)
f32 = lambda a: np.ascontiguousarray(a, np.float32)

# ---- the app's chain, frame by frame
class Tnr:
    """TemporalDenoise.kt with TnrMotion."""
    def __init__(s): s.a = None; s.sig = s.still = 0.; s.n = s.held = s.run = 0
    def __call__(s, f):
        if s.a is None: s.a = f.copy(); return f.copy()
        a, moved, (h, w) = s.a, False, f.shape
        lo, hi = np.percentile(f, [1, 99]); q = 1 / max(hi - lo, 1)
        d, ok, _ = vs.estimate(((f - lo) * q).astype(float), ((a - lo) * q).astype(float))
        m = np.rint(d).astype(int)
        if ok and m.any(): a, moved = moved_by(a, m, f), True
        n = f.size // 16; j = np.arange(n) * 16 + (np.arange(n) & 15); dd = np.abs(f.ravel()[j] - a.ravel()[j])
        if s.sig > 0:
            if (dd > 4 * s.sig).sum() > n * .5: s.a = f.copy(); s.run = 0; s.still = 0.; return f.copy()
            s.run = s.run + 1 if (dd > 3 * s.sig).sum() < n * (.06 if moved else .02) else 0
        if s.run == 0: s.still = max(s.still - 1 / 6, 0) if moved else 0.
        else: s.still = min(max((s.run - 8) / 8, 0), 1) if s.still == 0 else min(s.still + 1 / 8, 1)
        if s.n % 8 == 0:
            v = 1.4826 * np.sort(dd)[n // 2] + 1e-4
            if s.sig <= 0: s.sig = v
            elif v > s.sig * 1.25 and s.held + 1 < 8: s.held += 1
            else: s.held = 0; s.sig = .8 * s.sig + .2 * v
        s.n += 1
        e = ((f - a) / ((2 + s.still) * s.sig)) ** 2
        s.a = (f + np.where(e >= 6, 0, .85 * np.exp(-e)) * (a - f)).astype(np.float32)
        return s.a.copy()

def moved_by(a, m, rest):
    """a(p + m) for whole pixels m, [rest] where that is outside"""
    h, w = a.shape; out = rest.copy(); ys, xs = np.arange(h) + m[1], np.arange(w) + m[0]
    vy, vx = (ys >= 0) & (ys < h), (xs >= 0) & (xs < w); out[np.ix_(vy, vx)] = a[np.ix_(ys[vy], xs[vx])]
    return out

class Net:
    """v8c (sr_train/PLAN_V8.md) with the range guard: lead = the TNR's frame, raws = newest first"""
    def __init__(s, path):
        import torch
        from rep_fold import load, shape_of
        from thermal_arch.thermal_v6 import SRVGGBurst
        torch.set_num_threads(1); s.t = torch; sd = load(path, None)
        s.net = SRVGGBurst(**shape_of(sd, rep=False)); s.net.load_state_dict(sd, strict=True); s.net.eval()
    def __call__(s, lead, raws, lo, hi):
        h, w = lead.shape; nm = lambda x: np.clip((x - lo) / max(hi - lo, 1e-6), 0, 1).astype(np.float32)
        raws = (raws + [raws[-1]] * 3)[:3]; cur = nm(raws[0]); planes, frac = [nm(lead), cur], []
        for r in map(nm, raws[1:]):
            d, ok, _ = vs.estimate(cur.astype(float), r.astype(float)); m = np.rint(d).astype(int) if ok else np.zeros(2, int)
            planes.append(moved_by(r, m, cur) if ok else cur); frac += list(d - m) if ok else [0, 0]
        x = np.stack(planes + [np.full((h, w), v, np.float32) for v in frac])[None].astype(np.float32)
        with s.t.no_grad(): o = s.net(s.t.from_numpy(x)).squeeze().numpy()
        up = lambda z: cv2.resize(z, (4 * w, 4 * h), interpolation=cv2.INTER_LINEAR)
        return np.clip(np.clip(o, up(cv2.erode(planes[0], K3)) - .002, up(cv2.dilate(planes[0], K3)) + .01), 0, 1)

def synthetic(files, regime, i):
    """(field, truth) of [N] frames, both 0..1, and the display span in °C"""
    def scene(k):
        a = cv2.imread(files[k % len(files)], 0).astype(np.float32) / 255; a = a[:a.shape[0] // 4 * 4, :a.shape[1] // 4 * 4]
        lo, hi = np.percentile(a, [1, 99]); return np.clip((a - lo) / (hi - lo), 0, 1)
    a = scene(i); H, W = a.shape; h, w = H // 4, W // 4; rng = np.random.default_rng(100 + i); span = [2., 4., 8.][i % 3]
    speed = dict(still=0., hand=.35, pan=2., object=.2)[regime]; th = rng.uniform(0, 6.28); v = np.zeros(2); at = np.zeros(2); path = []
    pan = speed * np.array([np.cos(th), np.sin(th)]) if regime == 'pan' else np.zeros(2)
    for j in range(N):
        v = .85 * v + rng.normal(0, speed * .45 if regime in ('hand', 'object') else .1 * (speed > 0), 2)
        at = at + v + pan * (1 if j < N // 2 else -1); path.append(at.copy())
    path = np.array(path) - np.mean(path, 0); fixed = (.070 * rng.normal(size=(h, w)) + .020 * rng.normal(size=(h, 1))) / span
    other = scene(i + 5) if regime == 'object' else None; th = rng.uniform(0, 6.28); go = 1.2 * np.array([np.cos(th), np.sin(th)])
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    move = lambda b, t: cv2.warpAffine(b, np.float32([[1, 0, 4 * t[0]], [0, 1, 4 * t[1]]]), (W, H),
                                       flags=cv2.INTER_CUBIC | cv2.WARP_INVERSE_MAP, borderMode=cv2.BORDER_REFLECT)
    for j in range(N):
        s = move(a, path[j])
        if other is not None:
            t = path[j] - go * (j - N * .75)
            m = np.clip((1 - np.hypot((xx - W / 2 + 4 * t[0]) / 70, (yy - H / 2 + 4 * t[1]) / 110)) * 18, 0, 1); s = m * move(other, t) + (1 - m) * s
        y = cv2.resize(cv2.GaussianBlur(s, (0, 0), 1.2), (w, h), interpolation=cv2.INTER_AREA) + fixed + rng.normal(0, .055 / span, (h, w))
        yield y.astype(np.float32), np.clip(s, 0, 1), span

def read_mgt(path):
    """°C, frames × h × w (the layout: android2's MgtFormat.kt)"""
    d = open(path, 'rb').read(); hdr, w, h = np.frombuffer(d, '<u2', 3, 6); hdr = max(int(hdr), 32); w, h = int(w), int(h); s = 4 + 2 * w * h
    return np.stack([np.frombuffer(d, '<i2', w * h, hdr + i * s + 4).reshape(h, w) / 100. for i in range((len(d) - hdr) // s)]).astype(np.float32)

def prepare(a):
    os.makedirs(a.out, exist_ok=True); net = Net(a.net); half = lambda v: np.asarray(v, np.float16)
    if a.cidis:
        files = sorted(glob.glob(a.cidis + '/*'))[::7]
        for regime in ('hand', 'pan', 'still', 'object'):
            for i in range(a.count):
                tnr, raws, r = Tnr(), [], dict(net=[], raw=[], calm=[], truth=[])
                for j, (y, gt, span) in enumerate(synthetic(files, regime, i)):
                    c = y * span; t = tnr(c); raws = [c] + raws[:2]
                    if j < SKIP: continue
                    for k, v in zip(r, (net(t, raws, 0, span), y, t / span, gt)): r[k].append(half(v))
                np.savez(f'{a.out}/syn_{regime}_{i}.npz', lo=np.zeros(len(r['net'])), hi=np.ones(len(r['net'])), **r); print(regime, i, flush=True)
    if a.mgt:
        f = read_mgt(a.mgt); lo_, hi_ = map(int, a.frames.split(':')); f = f[lo_:hi_]; med = np.median(f, (1, 2)); tnr, raws, lo = Tnr(), [], None
        r = dict(net=[], raw=[], calm=[], lo=[], hi=[])
        for i, c in enumerate(f):
            p, q = np.percentile(c, [1, 99]); q = max(q, p + 1)
            if lo is None or abs(med[i] - med[i - 1]) > 2: lo, hi = p, q
            else: lo += .15 * (p - lo); hi += .15 * (q - hi)
            t = tnr(c); raws = [c] + raws[:2]
            for k, v in zip(r, (half(net(t, raws, lo, hi)), c, t, lo, hi)): r[k].append(v)
        name = os.path.splitext(os.path.basename(a.mgt))[0]; np.savez(f'{a.out}/real_{name}.npz', **r); print(name, len(f))

# ---- the app's C++ code on them
KNOBS = dict(keep=.90, keepRes=.93, detail=1., map=1.)       # sr_accum.h's Params
VARIANTS = {'single': None, 'averaged': {}, 'no detail': dict(detail=0.), 'shift only': dict(map=0.)}
LIB = None
def library():
    so = os.path.join(tempfile.mkdtemp(), 'hd.so')
    subprocess.check_call(['g++', '-std=c++17', '-O3', '-fno-math-errno', '-mavx2', '-mfma', '-shared', '-fPIC', '-pthread', '-I', CPP,
                           os.path.join(HERE, 'hd_door.cpp'), '-o', so]); return so

class Hd:
    def __init__(s, **knobs): s.p = LIB.hd_new(); s.k = f32(list({**KNOBS, **knobs}.values())); s.info = np.zeros(7, np.float32)
    def __call__(s, z, j):
        lo, hi = float(z['lo'][j]), float(z['hi'][j]); n = lambda a: f32(np.clip((a.astype(np.float32) - lo) / (hi - lo), 0, 1)); h, w = z['raw'][j].shape
        out = np.empty((4 * h, 4 * w), np.float32); LIB.hd_picture(s.p, f32(z['net'][j]), n(z['raw'][j]), n(z['calm'][j]), w, h, lo, hi, s.k, out, s.info); return out

def load_lib(so):
    global LIB
    cv2.setNumThreads(1); LIB = C.CDLL(so); F = np.ctypeslib.ndpointer(np.float32, flags='C'); LIB.hd_new.restype = C.c_void_p
    LIB.hd_picture.argtypes = [C.c_void_p, F, F, F, C.c_int, C.c_int, C.c_float, C.c_float, F, F, F]

def slope(p): gy, gx = np.gradient(cv2.GaussianBlur(p, (0, 0), 1)); return np.hypot(gx, gy)

def one(path):
    z = {k: v for k, v in np.load(path).items()}; H = {k: None if v is None else Hd(**v) for k, v in VARIANTS.items()}; ref = Hd(detail=0.)
    r = {k: [] for k in H}; prev = {}; n = len(z['net']); inner = (slice(40, -40),) * 2
    for j in range(n):
        ref(z, j); m = ref.info; out = {k: np.clip(z['net'][j], 0, 1).astype(np.float32) if h is None else h(z, j) for k, h in H.items()}
        if 'truth' in z:
            if j < 9: continue
            gt = z['truth'][j].astype(np.float32); edge = lambda p: np.hypot(np.diff(p[inner], axis=0)[:, 1:], np.diff(p[inner], axis=1)[1:]).mean()
            for k, p in out.items(): r[k].append((10 * np.log10(1 / ((p - gt)[inner] ** 2).mean()), edge(p) / edge(gt)))
            continue
        lo, hi = z['lo'][j], z['hi'][j]; s = hi - lo; h, w = out['single'].shape
        if j >= 12 and m[0] > .6:
            g = {k: slope(p) * s for k, p in out.items()}; mean = sum(g.values()); strong = mean > np.percentile(mean, 97)
            x, y = np.meshgrid(np.arange(w, dtype=np.float32), np.arange(h, dtype=np.float32)); u, v = x + .5 - w / 2, y + .5 - h / 2
            mx, my = x + 4 * m[1] + m[3] * u + m[4] * v, y + 4 * m[2] + m[5] * u + m[6] * v
            for k, p in out.items():
                q = cv2.remap(prev[k], mx, my, cv2.INTER_CUBIC, borderMode=cv2.BORDER_CONSTANT, borderValue=-1e4)
                d = cv2.blur(p.reshape(h // 4, 4, w // 4, 4).mean((1, 3)) - np.clip((z['calm'][j] - lo) / s, 0, 1).astype(np.float32), (3, 3))
                r[k].append((np.median(np.abs(p * s + lo - q)[(q > -1e3) & (p > .02) & (p < .98)]), g[k][strong].mean(), np.percentile(np.abs(d - np.median(d)), 99.5) * s))
        prev = {k: (p * s + lo).astype(np.float32) for k, p in out.items()}
    return os.path.basename(path)[:-4], {k: np.mean(v, 0) for k, v in r.items()}

def score(a):
    files = sorted(glob.glob(a.out + '/*.npz')); so = library()
    with mp.Pool(a.jobs, load_lib, (so,)) as p: res = p.map(one, files, chunksize=1)
    syn, real = [r for r in res if r[0].startswith('syn_')], [r for r in res if r[0].startswith('real_')]
    if syn:
        regimes = sorted({n.split('_')[1] for n, _ in syn}); print('synthetic: PSNR dB / sharpness (1 = the truth\'s)'); print(f"{'':12s}" + ''.join(f'{g:>14s}' for g in regimes + ['all']))
        for k in VARIANTS: print(f'{k:12s}' + ''.join('{:>8.2f}/{:.3f}'.format(*np.mean([v[k] for n, v in syn if g in n], 0)) for g in regimes + ['']))
    if real:
        print('recordings, mK: change from frame to frame, strong edges per pixel, straying from the sensor'); 
        for n, v in real: print(f'{n}\n' + '\n'.join(f'  {k:12s}' + ''.join(f'{1e3 * q:8.1f}' for q in v[k]) for k in VARIANTS))
        for k in VARIANTS: print(f'{k:12s} of the single picture\'s: ' + ' '.join(f'{q:.3f}' for q in np.mean([v[k] / v['single'] for _, v in real], 0)))

if __name__ == '__main__':
    p = argparse.ArgumentParser(); p.add_argument('what', choices=['prepare', 'score']); p.add_argument('--out', default='seq'); p.add_argument('--net')
    p.add_argument('--cidis'); p.add_argument('--count', type=int, default=4); p.add_argument('--mgt'); p.add_argument('--frames', default='0:150'); p.add_argument('--jobs', type=int, default=4)
    a = p.parse_args(); cv2.setNumThreads(1); prepare(a) if a.what == 'prepare' else score(a)
