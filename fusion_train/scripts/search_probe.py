"""What limits AI align's lock: the search range, the decoding, or the match itself?
Same weights throughout (the encoders are convolutions, any window size runs).

  python scripts/search_probe.py align_net.pth <dump dirs...>

1. Reference per burst: search the whole parallax line x cross-line offsets, polish, and
   keep the best position; "agree" = how many of the burst's frames land within 4 % on it.
2. From starts a known distance off the reference: error of the net's answer, for the shipped
   window and wider ones, global soft-argmax (shipped) against one around the peak only.
3. Confidence, real against wrong visible, one frame against the scores of N averaged.
"""
import glob, json, os, sys
import numpy as np, torch
import torch.nn.functional as F
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from accept_align import bursts, grid, pool, make  # noqa: E402
from guided.align_net import _std  # noqa: E402

FH, FW = 15, 20


def load(s):
    j = json.load(open(s + '.json'))
    return (np.fromfile(s + '.dn.f32', np.float32).reshape(j['thermal_h'], j['thermal_w']),
            np.fromfile(s + '.u8', np.uint8).reshape(j['visible_h'], j['visible_w']), j)


def inputs(th, up, j, d, ry, rx):
    """The app's inputs at registration offset d (visible-frame fractions), any margins."""
    ow, oh, uw, uh, z = j['thermal_w'], j['thermal_h'], j['visible_w'], j['visible_h'], j['zoom']
    tr = oh > ow
    lo, hi = np.percentile(th, 1), np.percentile(th, 99)
    fx, fy = grid(40, 30, tr)
    t = np.clip((th[np.clip((fy * oh).astype(int), 0, oh - 1), np.clip((fx * ow).astype(int), 0, ow - 1)] - lo) / max(hi - lo, .01), 0, 1)
    ux, uy = (ry / FH, rx / FW) if tr else (rx / FW, ry / FH)
    W, H = uw / z * (1 + 2 * ux), uh / z * (1 + 2 * uy)
    L, T = (.5 + d[0]) * uw - W / 2, (.5 + d[1]) * uh - H / 2
    vw, vh = 4 * (FW + 2 * rx), 4 * (FH + 2 * ry)
    fx, fy = grid(vw, vh, tr)
    X, Y = L + fx * W, T + fy * H
    v = up[np.clip(Y.astype(int), 0, uh - 1), np.clip(X.astype(int), 0, uw - 1)] / 255.0
    return pool(t, 40, 30), pool(v, vw, vh), tr


class Probe:
    def __init__(self, ck):
        st = torch.load(ck, map_location='cpu'); self.m = make(st['arch']).eval(); self.m.load_state_dict(st['model'])
        self.temp = float(self.m.temp)

    def scores(self, th, up, j, d, ry=5, rx=7):
        t, v, tr = inputs(th, up, j, d, ry, rx)
        with torch.no_grad():
            ft = F.normalize(self.m.enc_t(_std(torch.from_numpy(t).float()[None, None])), dim=1)
            fv = F.normalize(self.m.enc_v(_std(torch.from_numpy(v).float()[None, None])), dim=1)
            return F.conv2d(fv, ft)[0, 0].numpy() / (FH * FW), tr      # cosine per shift

    def decode(self, s, tr, z, local=0):
        """(offset in visible-frame fractions, confidence)."""
        ry, rx = s.shape[0] // 2, s.shape[1] // 2
        p = np.exp((s - s.max()) * self.temp); p /= p.sum(); c = p.max()
        gy, gx = np.mgrid[-ry:ry + 1, -rx:rx + 1]
        if local:
            i, k = np.unravel_index(p.argmax(), p.shape)
            p = p * ((abs(gy - gy[i, k]) <= local) & (abs(gx - gx[i, k]) <= local)); p /= p.sum()
        q = np.array([(p * gx).sum() / FW, (p * gy).sum() / FH])
        return (q[::-1] if tr else q) / z, c


def line(j):
    pts = {}
    for c in j['calib']: pts.setdefault(c['invZ'], []).append((c['dx'], c['dy']))
    iz = sorted(pts); D = np.array([np.mean(pts[k], 0) for k in iz])
    k = (D[-1] - D[0]) / max(iz[-1] - iz[0], 1e-6)
    return D[0] - k * iz[0], k


def main():
    P = Probe(sys.argv[1]); torch.set_num_threads(4)
    B = []
    for stem in bursts(sys.argv[2:]):
        n = len(glob.glob(stem + '_*.json'))
        B.append((stem.split('/')[-1][3:18], [load(f'{stem}_{i}') for i in range(n) if os.path.exists(f'{stem}_{i}.dn.f32')]))
    refs = {}
    print('1. reference                 best at 1/Z  cross  conf  agree  | conf at the line itself')
    for name, fr in B:
        j = fr[0][2]; D0, k = line(j); nk = np.array([-k[1], k[0]]) / np.linalg.norm(k); found = []
        for th, up, jj in fr[::max(1, len(fr) // 3)][:3]:
            best = (0, None); on = 0
            for u in np.arange(0, 2.51, .5):
                for c in (-.2, -.1, 0, .1, .2):
                    d = D0 + k * u + nk * c
                    for it in range(3):
                        q, cf = P.decode(*P.scores(th, up, jj, d), jj['zoom'], 1); d = d + q
                    if c == 0: on = max(on, cf)
                    if cf > best[0]: best = (cf, d)
            found.append((best[0], best[1], on))
        cf, d, on = max(found, key=lambda x: x[0])
        lim = .04 / j['zoom'] * 2
        agree = sum(np.abs(f[1] - d).max() < lim for f in found)
        u = (d - D0) @ k / (k @ k); x = (d - D0) @ nk
        print(f'{name:<18} {len(fr):2d} frames   {u:6.2f}  {x:+.3f}  {cf:.2f}  {agree}/{len(found)}   | {on:.2f}')
        if cf > .4 and agree == len(found): refs[name] = d
    print(f'references kept: {len(refs)}\n2. error of one answer (share within 5 % of the thermal frame), start off by e of the thermal frame')
    sizes = {'shipped 5x7': (5, 7), 'wide 8x11': (8, 11), 'wider 10x14': (10, 14)}
    dirs = [np.array([np.cos(a), np.sin(a)]) for a in np.arange(0, 2 * np.pi, np.pi / 4)]
    for nm, (ry, rx) in sizes.items():
        for loc in (0, 1, 2):
            row = []
            for e in (0, .1, .2, .3, .45, .6):
                er = []
                for name, fr in B:
                    if name not in refs: continue
                    th, up, j = fr[0]
                    for a in (dirs if e else dirs[:1]):
                        q, c = P.decode(*P.scores(th, up, j, refs[name] + a * e / j['zoom'], ry, rx), j['zoom'], loc)
                        er.append(np.linalg.norm(q + a * e / j['zoom']) * j['zoom'])
                er = np.array(er); row.append(f'{e:.2f}: {100 * (er < .05).mean():3.0f}% med {np.median(er):.3f}')
            print(f'{nm:<12} {"global" if not loc else "peak±" + str(loc):<7}', '  '.join(row))
    print('3. confidence at the reference (all bursts: at the best found), real / wrong visible')
    for nm, (ry, rx) in sizes.items():
        for N in (1, 3, 6):
            real, bad = [], []
            for i, (name, fr) in enumerate(B):
                if len(fr) < N: continue
                j = fr[0][2]
                if name in refs:
                    S = np.mean([P.scores(*f, refs[name], ry, rx)[0] for f in fr[:N]], 0); real.append(P.decode(S, 0, 1)[1])
                D0, k = line(j)
                for o in (1, 5, 9):
                    fo = B[(i + o) % len(B)][1]
                    if len(fo) < N or fo[0][1].shape != fr[0][1].shape: continue
                    for u in (0, .8, 1.6, 2.4):
                        S = np.mean([P.scores(fr[n][0], fo[n][1], fr[n][2], D0 + k * u, ry, rx)[0] for n in range(N)], 0)
                        bad.append(P.decode(S, 0, 1)[1])
            print(f'{nm:<12} N={N}: real min {min(real):.2f} median {np.median(real):.2f} | wrong p90 {np.percentile(bad, 90):.2f} p99 {np.percentile(bad, 99):.2f} max {max(bad):.2f} ({len(bad)})')


if __name__ == '__main__':
    main()
