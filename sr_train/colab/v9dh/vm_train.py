#!/usr/bin/env python3
"""Starts the detail-output runs on the VM (safe to run again: --resume). On an A100 / L4 both at once, on a T4 one after another."""
import pathlib, subprocess, sys
import torch
W = pathlib.Path('/content/v9')
# dh: the v9r network left alone, six heads; dj: network and head learn together, to see what leaving it alone costs
RUNS = {'dh': ('', 8000), 'dj': ('--joint laplace --lr 5e-5', 8000)}
gb = torch.cuda.get_device_properties(0).total_memory / 1024 ** 3; cmds = []
for tag, (more, iters) in RUNS.items():
    out = W / 'runs' / tag; out.mkdir(parents=True, exist_ok=True)
    cmds.append((tag, f'{sys.executable} scripts/train_detail.py --hr /content/hr --val /content/cidis/dataset/thermal/val --init {W}/init/c3_v9r.pth '
                      f'--out {out} --iters {iters} --keep .8 --half .45 --batch 8 --eval 1000 --max-crops {9000 if gb > 30 else 6000} --resume {more} >> {out}/out.log 2>&1'))
def start(tag, cmd):
    p = subprocess.Popen(cmd, shell=True, cwd=W / 'sr_train', stdin=subprocess.DEVNULL, start_new_session=True)
    (W / 'runs' / tag / 'pid').write_text(str(p.pid)); print(tag, 'pid', p.pid)
if gb > 20:
    for tag, cmd in cmds: start(tag, cmd)
else:
    start(cmds[0][0], '( ' + ' ; '.join(c for _, c in cmds) + f' ) ; touch {W}/ended')
