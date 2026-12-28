#!/usr/bin/env python3
"""Starts the v9 runs on the VM (safe to run again: --resume). On an A100 / L4 all of them at once, on a T4 one after another;
a run that gets worse stops itself, and the next ones are not started then (/content/v9/ended tells vm_status.py)."""
import os, pathlib, subprocess, sys
import torch
W = pathlib.Path('/content/v9')
RUNS = {'c3_d30': ('v9_c3_k80.pth', .8, .3), 't64_d30': ('v9_t64_k80.pth', .8, .3), 'c3_d15': ('v9_c3_k80.pth', .8, .15)}      # 12-28: on from v9, scenes out of focus
ITERS = int(os.environ.get('V9_ITERS', 6000)); gb = torch.cuda.get_device_properties(0).total_memory / 1024 ** 3
cmds = []
for tag, (init, keep, soft) in RUNS.items():
    out = W / 'runs' / tag; out.mkdir(parents=True, exist_ok=True)
    cmds.append((tag, f'{sys.executable} scripts/train_v9.py --hr /content/hr --val /content/cidis/dataset/thermal/val --init {W}/init/{init} '
                      f'--out {out} --iters {ITERS} --keep {keep} --defocus {soft} --lr 3e-5 --batch 8 --max-crops {9000 if gb > 30 else 6000} --resume >> {out}/out.log 2>&1'))
def start(tag, cmd):
    p = subprocess.Popen(cmd, shell=True, cwd=W / 'sr_train', stdin=subprocess.DEVNULL, start_new_session=True)
    (W / 'runs' / tag / 'pid').write_text(str(p.pid)); print(tag, 'pid', p.pid)
if gb > 20:
    for tag, cmd in cmds: start(tag, cmd)
else:
    start(cmds[0][0], '( ' + ' && '.join(c for _, c in cmds) + f' ) ; touch {W}/ended')
