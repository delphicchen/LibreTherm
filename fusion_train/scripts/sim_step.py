"""How fast the overlay follows a jump in distance while locked, and how much it shakes when
nothing moves: the loop's gain, fixed 0.3 against one that grows with the error.
Each burst, right visible; start locked at the settled 1/Z + step, 40 answers over its frames.

  python scripts/sim_step.py align_net.pth <part>/<parts> <dump dirs...>
"""
import glob, os, sys
import numpy as np, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from accept_align import bursts  # noqa: E402
from search_probe import Probe, line, load  # noqa: E402

torch.set_num_threads(1); P = Probe(sys.argv[1]); a, b = map(int, sys.argv[2].split('/'))
LO, HI = .2, .45
smooth = lambda t: t * t * (3 - 2 * t)
GAINS = {'fixed 0.3': lambda e, r: .3, 'fixed 0.6': lambda e, r: .6, 'fixed 1.0': lambda e, r: 1.,
         # e = the move in thermal-frame widths: still → smooth, a real move → straight there
         'adaptive 1-4%': lambda e, r: .3 + .7 * smooth(min(max((e - .01) / .03, 0), 1)),
         'adaptive 2-5%': lambda e, r: .3 + .7 * smooth(min(max((e - .02) / .03, 0), 1)),
         'adaptive .15': lambda e, r: .15 + .85 * smooth(min(max((e - .01) / .03, 0), 1))}
for i, s in enumerate(bursts(sys.argv[3:])):
    if i % b != a: continue
    fr = [load(f'{s}_{n}') for n in range(len(glob.glob(s + '_*.json')))]; j = fr[0][2]
    D0, k = line(j); kk = k @ k; z = j['zoom']; nm = s.split('/')[-1][3:18]

    def run(u, gain, n):
        h = []
        for m in range(n):
            f = fr[m % len(fr)]; q, c = P.decode(*P.scores(f[0], f[1], j, D0 + k * u), z, 1); du = (q @ k) / kk
            e = abs(du) * np.sqrt(kk) * z                       # thermal-frame fraction
            if c >= LO: u = min(max(u + gain(e, 0) * min((c - LO) / (HI - LO), 1) * du, 0), 2.5)
            h.append(u)
        return np.array(h)
    q, c = P.decode(*P.scores(fr[0][0], fr[0][1], j, D0 + k * 1.2, 10, 14), z, 1)
    u0 = run(min(max(1.2 + (q @ k) / kk, 0), 2.5), GAINS['fixed 0.3'], 20)[-8:].mean()
    q, c = P.decode(*P.scores(fr[0][0], fr[0][1], j, D0 + k * u0), z, 1)
    if c < .35: continue
    px = np.sqrt(kk) * z * max(j['thermal_w'], j['thermal_h'])       # thermal px per 1/m
    for g, fn in GAINS.items():
        for st in (-1.2, -.6, .6, 1.2):
            if not 0 <= u0 + st <= 2.5: continue
            h = run(u0 + st, fn, 24); er = np.abs(h - u0) * px; ok = er < 2.5
            settle = next((n + 1 for n in range(24) if ok[n:].all()), 99)
            print('STEP', g.replace(' ', '_'), nm, st, settle, f'{er[1]:.1f}', f'{h[-12:].std() * px:.3f}', f'{np.abs(np.diff(h[-12:])).max() * px:.3f}', flush=True)
