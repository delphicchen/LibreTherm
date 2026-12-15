#!/usr/bin/env python3
"""
Start the micro runs on the VM (sr_train/PLAN_MICRO.md), detached, all on the one GPU: a
Thermal SR tier below lite for the slow phones with a Tiny's 256×192 (issue #58) —
SRVGGBurst narrower and shallower than v6 lite (32/10), 3 frames, trained re-parameterised
from scratch (no smaller model to grow from) with v7 (f64c24_fin 10k, folded to
SRVGGBurst) as the teacher on the whole burst, and v6b/v6c's data and degradations
(05_burst_rep_x4.yml). LR on a cosine from MICRO_LR to 1e-6 over MICRO_ITERS. Returns at
once; logs in /content/micro/train_<tag>.log, checkpoints in experiments/thermal_micro_<tag>/.
Safe to run again after a lost VM: --auto_resume picks up an uploaded checkpoint + state.

MICRO_KD=<w>: the distillation weight (default 0.5, as v6/v6c).
MICRO_ROUND=2 (12-16): round 1's 16/8 came out below bicubic on the plain 4× down — trained on
second-order bursts only, it is too small to also keep clean detail and smooths it away. Round 2
fine-tunes it (from its 40k) for 20k with a share of plain bursts, and one run with KD 1.0.
"""
import os, pathlib, subprocess, sys
import torch, yaml

RE = pathlib.Path('/content/Real-ESRGAN')
W = pathlib.Path('/content/micro')
# tag: (num_feat, num_conv). m16c8 is the one to ship (PLAN_MICRO.md); the others show what
# a little more work would buy.
ROUND = int(os.environ.get('MICRO_ROUND', 1))
KD = float(os.environ.get('MICRO_KD', 0.5))
# tag: (num_feat, num_conv, share of second-order bursts, KD weight)
if ROUND == 1:
    RUNS = {'m16c8': (16, 8, 1.0, KD), 'm16c10': (16, 10, 1.0, KD), 'm24c8': (24, 8, 1.0, KD)}
    INIT = None
else:
    RUNS = {'m16c8_p75': (16, 8, 0.75, KD), 'm16c8_p50': (16, 8, 0.5, KD),
            'm16c8_p75k1': (16, 8, 0.75, 1.0)}
    INIT = RE / 'experiments/thermal_micro_m16c8/models/net_g_40000.pth'
ITERS = int(os.environ.get('MICRO_ITERS', 40000 if ROUND == 1 else 20000))
SAVE = int(os.environ.get('MICRO_SAVE', 5000))
LR = float(os.environ.get('MICRO_LR', 2e-4 if ROUND == 1 else 1e-4))
TEACHER = W / 'init/teacher_v7_f64c24.pth'

os.chdir(RE)
gb = torch.cuda.get_device_properties(0).total_memory / 1024 ** 3
batch = 12 if gb >= 30 else 8
workers = max(2, (os.cpu_count() or 4) // len(RUNS))
for tag, (feat, conv, so, kd) in RUNS.items():
    name = f'thermal_micro_{tag}'
    o = yaml.safe_load(open('options/05_burst_rep_x4.yml'))
    o['name'] = name
    o['network_g'].update(num_feat=feat, num_conv=conv, num_in_ch=3)
    o['network_t'] = {'type': 'SRVGGBurst', 'num_in_ch': 3, 'num_out_ch': 1, 'num_feat': 64,
                      'num_conv': 24, 'upscale': 4, 'act_type': 'prelu'}
    o['second_order']['prob'] = so
    o['path']['pretrain_network_g'] = str(INIT) if INIT else None   # round 1 from scratch
    o['path']['param_key_g'] = 'params_ema'
    o['path']['pretrain_network_t'] = str(TEACHER)
    o['path']['param_key_t'] = 'params'
    # the teacher is never saved: on --auto_resume basicsr would look for net_t_<iter>.pth
    o['path']['ignore_resume_networks'] = ['network_t']
    o['train']['teacher_burst'] = True
    o['train']['distill_opt']['loss_weight'] = kd
    o['train']['optim_g']['lr'] = LR
    o['train']['scheduler'] = {'type': 'CosineAnnealingRestartLR', 'periods': [ITERS],
                               'restart_weights': [1], 'eta_min': 1e-6}
    t = o['datasets']['train']
    t['batch_size_per_gpu'], t['num_worker_per_gpu'] = batch, workers
    o['train']['total_iter'] = ITERS
    o['logger']['save_checkpoint_freq'] = SAVE
    o['logger']['print_freq'] = 100
    opt = RE / f'options/micro_{tag}.yml'
    yaml.safe_dump(o, open(opt, 'w'), sort_keys=False)
    if (RE / 'experiments' / name / 'models' / f'net_g_{ITERS}.pth').exists():
        print(tag, 'already finished'); continue
    logf = open(W / f'train_{tag}.log', 'a')
    p = subprocess.Popen([sys.executable, 'realesrgan/train.py', '-opt', str(opt), '--auto_resume'],
                         cwd=RE, stdout=logf, stderr=subprocess.STDOUT, start_new_session=True,
                         env=dict(os.environ, PYTHONPATH=str(RE)))
    (W / f'train_{tag}.pid').write_text(str(p.pid))
    print(tag, f'{feat}/{conv}', 'pid', p.pid, f'batch {batch} workers {workers} iters {ITERS} lr {LR} kd {kd} so {so}')
