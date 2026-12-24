"""AI align's loop over each burst's frames, as in the app: the probe ladder (old, to 2.22)
against a wide look (same weights, 10x14-cell margins) confirmed by the usual window (new).
Right visible: where it ends and after how many answers; wrong visible: false locks.

  python scripts/sim_acquire.py align_net.pth <part>/<parts> <dump dirs...>     (part for running side by side)
"""
import glob, os, sys, time
import numpy as np, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from accept_align import bursts  # noqa: E402
from search_probe import Probe, line, load  # noqa: E402

G, GO, MAXZ, SCAN, LADDER, LO, HI, ACQ = .3, .05, 2.5, 8, [0, .8, 1.6, 2.4], .2, .45, .4


def loop(P, fr, up, seed, new, acq, xlim, n=60):
    """(1/Z it ends on or None, cross-line offset, answers until the lock)."""
    j = fr[0][2]; D0, k = line(j); kk = k @ k; nk = np.array([-k[1], k[0]]) / np.sqrt(kk)
    img, c0, c1, low, probe, lock, first = None, 0., 0., 0, None, False, None
    for a in range(n):
        f = fr[a % len(fr)]; vis = up[a % len(up)][1]
        if new and not lock:                       # WideAlign.kt: wide look, then the usual window there
            wide = probe is None; u = 1.2 if wide else probe
            S, tr = P.scores(f[0], vis, j, D0 + k * u + nk * (c0 + c1 * u), *((10, 14) if wide else (5, 7)))
            q, c = P.decode(S, tr, j['zoom'], 1); du, near = (q @ k) / kk, abs(q @ nk) <= xlim
            if wide: probe = min(max(u + du, 0), MAXZ) if near else None; continue
            probe = None
            if c >= acq and near and abs(du) <= .25:
                lock, low, img = True, 0, min(max(u + du, 0), MAXZ)
                if first is None: first = a + 1
            continue
        u = min(max(probe if probe is not None else (img if img is not None else seed), 0), MAXZ)
        S, tr = P.scores(f[0], vis, j, D0 + k * u + nk * (c0 + c1 * u)); q, c = P.decode(S, tr, j['zoom'], 1 if new else 0)
        if c < (LO if lock else ACQ):
            low += 1
            if low >= SCAN: lock = False
            if low % SCAN == 0 and not new: probe = LADDER[(low // SCAN - 1) % 4]
            c0 *= .989; c1 *= .989; continue
        if first is None: first = a + 1
        low, probe, lock = 0, None, True
        g = min(max((c - LO) / (HI - LO), 0), 1)
        t = min(max((abs(q @ k) / np.sqrt(kk) * j['zoom'] - .01) / .03, 0), 1)      # new: alignGain
        img = min(max(u + (.15 + .85 * t * t * (3 - 2 * t) if new else G) * g * (q @ k) / kk, 0), MAXZ); e = q @ nk; w = 1 + u * u
        c0 = float(np.clip(c0 + GO * g * e / w, -.05, .05)); c1 = float(np.clip(c1 + GO * g * e * u / w, -.04, .04))
    return (img if lock else None), c0 + c1 * (img or 0), first


def main():
    torch.set_num_threads(1); P = Probe(sys.argv[1]); a, b = map(int, sys.argv[2].split('/'))
    B = [(s.split('/')[-1][3:18], [load(f'{s}_{i}') for i in range(len(glob.glob(s + '_*.json')))]) for s in bursts(sys.argv[3:])]
    for i, (name, fr) in enumerate(B):
        if i % b != a: continue
        j = fr[0][2]; D0, k = line(j); nk = np.array([-k[1], k[0]]) / np.linalg.norm(k)
        seed = j['align'].get('src_invz', j['invZ']) if 'align' in j else j['invZ']; seed = seed if np.isfinite(seed) else 0
        for new in (0, 1):
            im, x, first = loop(P, fr, fr, seed, new, .35, .04)
            print('LOOP', name, 'new' if new else 'old', 'none' if im is None else f'{im:.2f}', f'{x:+.3f}', first, flush=True)
            for o in [(i + x) % len(B) for x in (2, 3, 5, 7, 8, 11, 13)]:
                if B[o][1][0][1].shape != fr[0][1].shape: continue
                im, x, first = loop(P, fr, B[o][1], seed, new, .35, .04, 40)
                print('FALSE', name, 'new' if new else 'old', 'none' if im is None else f'{im:.2f}', first, flush=True)


if __name__ == '__main__':
    main()
