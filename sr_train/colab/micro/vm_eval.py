#!/usr/bin/env python3
"""
Judge the micro runs on the VM (sr_train/PLAN_MICRO.md): waits until every run has its last
checkpoint, folds some checkpoints of each (rep_fold.py --burst) and scores them with
guard_eval.py against v5 and v6 lite (the tier above) and v7 (the teacher) — PSNR (plain +
second-order, still + handheld), heat above the GT, edges on the real .mgt frames, with and
without the range guard — and eval_burst.py once for the bicubic floor. Run detached;
progress in /content/micro/eval_status.log, results in /content/micro/eval/.
"""
import json, os, pathlib, subprocess, sys, time

RE = pathlib.Path('/content/Real-ESRGAN'); W = pathlib.Path('/content/micro')
TAGS = os.environ.get('MICRO_EVAL_TAGS', 'm16c8,m16c10,m24c8').split(',')
ITERS = [int(i) for i in os.environ.get('MICRO_EVAL_ITERS', '20000,30000,40000').split(',')]
OUT = W / os.environ.get('MICRO_EVAL_OUT', 'eval')
ST = W / 'eval_status.log'
HR = '/content/cidis/dataset/thermal/val'
env = dict(os.environ, PYTHONPATH=str(RE))


def log(s):
    with open(ST, 'a') as f:
        f.write(time.strftime('%H:%M ') + s + '\n')


ck = lambda t, i: RE / f'experiments/thermal_micro_{t}/models/net_g_{i}.pth'
log('waiting for the last checkpoints')
while not all(ck(t, ITERS[-1]).exists() for t in TAGS):
    time.sleep(60)
time.sleep(60)                                   # let the last save finish
# every micro is scored as size 'lite': guard_eval's reference for a size is v5_<size>
spec = [['v7_f64c24', 'burst', str(W / 'init/teacher_v7_f64c24.pth'), 'lite'],
        ['v5_lite', 'srvgg', str(W / 'init/v5_lite_from_ncnn.pth'), 'lite'],
        ['v6_lite', 'burst', str(W / 'init/v6_lite_from_ncnn.pth'), 'lite']]
(W / 'folded').mkdir(exist_ok=True)
for t in TAGS:
    for i in ITERS:
        if not ck(t, i).exists():
            continue
        out = W / f'folded/micro_{t}_{i}.pth'
        r = subprocess.run([sys.executable, 'scripts/rep_fold.py', '--burst', '--src', str(ck(t, i)),
                            '--out', str(out)], cwd=RE, env=env, capture_output=True, text=True)
        if r.returncode:
            log(f'fold {t} {i} FAILED {r.stdout[-300:]} {r.stderr[-300:]}')
            continue
        spec.append([f'micro_{t}_{i}', 'burst', str(out), 'lite'])
OUT.mkdir(exist_ok=True)
json.dump(spec, open(OUT.with_suffix('.models.json'), 'w'))
log(f'folded, scoring {len(spec)} models')
# the bicubic floor, plain and second-order (eval_burst prints it next to the v6 lite)
for chain in ('plain', 'second_order'):
    r = subprocess.run([sys.executable, 'scripts/eval_burst.py', '--hr', HR, '--chain', chain,
                        '--model', f'v6_lite=burst:{W}/init/v6_lite_from_ncnn.pth'],
                       cwd=RE, env=env, capture_output=True, text=True)
    (OUT / f'bicubic_{chain}.txt').write_text(r.stdout[-6000:] + r.stderr[-2000:])
log('bicubic floor done')
r = subprocess.run([sys.executable, 'scripts/guard_eval.py', '--models', str(OUT.with_suffix('.models.json')),
                    '--hr', HR, '--real', str(W / 'real_mgt'), '--out', str(OUT), '--status', str(ST)],
                   cwd=RE, env=env, capture_output=True, text=True)
(OUT / 'eval_out.txt').write_text(r.stdout[-20000:] + r.stderr[-5000:])
log('EVAL DONE' if r.returncode == 0 else f'EVAL FAILED rc {r.returncode}')
