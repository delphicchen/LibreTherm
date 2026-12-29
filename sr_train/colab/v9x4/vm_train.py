#!/usr/bin/env python3
"""Starts the v9 runs on the VM (safe to run again: --resume). On an A100 / L4 all of them at once, on a T4 one after another;
a run that gets worse stops itself, and the next ones are not started then (/content/v9/ended tells vm_status.py)."""
import os, pathlib, subprocess, sys
import torch
W = pathlib.Path('/content/v9')
RUNS = {'x48': ('x48.pth', .8, .45), 'x32': ('x32.pth', .8, .45)}      # 12-30: the v9x3 networks once more, on pictures the camera has sharpened itself (issue #104's recording)
ITERS = int(os.environ.get('V9_ITERS', 8000)); gb = torch.cuda.get_device_properties(0).total_memory / 1024 ** 3
cmds = []
for tag, (init, keep, half) in RUNS.items():
    out = W / 'runs' / tag; out.mkdir(parents=True, exist_ok=True)
    cmds.append((tag, f'{sys.executable} scripts/train_v9.py --hr /content/hr --val /content/cidis/dataset/thermal/val --init {W}/init/{init} '
                      f'--out {out} --iters {ITERS} --keep {keep} --x3 --x3sharp --optics 0.5 --half {half} --lr 6e-5 --batch 8 --max-crops {9000 if gb > 30 else 6000} --resume >> {out}/out.log 2>&1'))
def start(tag, cmd):
    p = subprocess.Popen(cmd, shell=True, cwd=W / 'sr_train', stdin=subprocess.DEVNULL, start_new_session=True)
    (W / 'runs' / tag / 'pid').write_text(str(p.pid)); print(tag, 'pid', p.pid)
if gb > 20:
    for tag, cmd in cmds: start(tag, cmd)
else:
    start(cmds[0][0], '( ' + ' && '.join(c for _, c in cmds) + f' ) ; touch {W}/ended')
