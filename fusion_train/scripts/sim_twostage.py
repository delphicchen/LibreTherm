"""Two-stage lock: the wide look proposes a 1/Z (whatever its confidence), the shipped window
looks there and decides. Right and wrong visible → the second look's confidence, cross-line
offset, how far it still moves; thresholds are then read off the table.

  python scripts/sim_twostage.py align_net.pth <part>/<parts> <dump dirs...>
"""
import glob, os, sys
import numpy as np, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from accept_align import bursts  # noqa: E402
from search_probe import Probe, line, load  # noqa: E402

torch.set_num_threads(1); P = Probe(sys.argv[1]); a, b = map(int, sys.argv[2].split('/'))
B = [(s.split('/')[-1][3:18], [load(f'{s}_{i}') for i in range(len(glob.glob(s + '_*.json')))]) for s in bursts(sys.argv[3:])]
for i, (name, fr) in enumerate(B):
    if i % b != a: continue
    j = fr[0][2]; D0, k = line(j); kk = k @ k; nk = np.array([-k[1], k[0]]) / np.sqrt(kk)
    for o, (_, fo) in enumerate(B):
        if fo[0][1].shape != fr[0][1].shape: continue
        for n in (range(0, 10, 2) if o == i else (0, 5)):
            th, vis = fr[n % len(fr)][0], fo[n % len(fo)][1]
            q, cw = P.decode(*P.scores(th, vis, j, D0 + k * 1.2, 10, 14), j['zoom'], 1)
            u = min(max(1.2 + (q @ k) / kk, 0), 2.5); xw = q @ nk
            q, c = P.decode(*P.scores(th, vis, j, D0 + k * u), j['zoom'], 1)
            print('TWO', name, 'real' if o == i else 'wrong', f'{cw:.3f} {xw:+.3f} {u:.2f} {c:.3f} {q @ nk:+.3f} {(q @ k) / kk:+.3f}', o, flush=True)
