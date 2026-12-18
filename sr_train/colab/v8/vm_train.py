#!/usr/bin/env python3
"""
Start the v8 runs on the VM (sr_train/PLAN_V8.md), detached, both at once on the one GPU:
v7 f64c24 (expanded to 7 inputs by scripts/expand_burst_input.py) on 08_burst_align_x4.yml —
raw, aligned history + its sub-pixel shift planes — with v5's teacher at 0.5 (t05) and without
it (t0). Returns at once; logs in /content/v8/train_<tag>.log, checkpoints in
experiments/thermal_v8_<tag>/. Safe to run again after a lost VM (--auto_resume).

V8_FINISH=<iter>: a finishing run instead, thermal_v8_<tag>_fin — starts from that
checkpoint's EMA weights and decays the LR on a cosine from 1e-4 to 1e-6 over V8_ITERS.
"""
import os, pathlib, subprocess, sys
import torch, yaml

RE = pathlib.Path('/content/Real-ESRGAN')
W = pathlib.Path('/content/v8')
RUNS = {'t05': 0.5, 't0': 0.0}      # v5 teacher weight; both f64c24 (v7's size)
ITERS = int(os.environ.get('V8_ITERS', 20000))
SAVE = int(os.environ.get('V8_SAVE', 2500))
FINISH = int(os.environ.get('V8_FINISH', 0))
TEACHER = W / 'init/teacher_v5_ema_fp16.pth'
# the teacher under the key 'params' as well: on --auto_resume basicsr turns every param_key
# 'params_ema' into 'params', and the teacher file has only params_ema
TEACHER_P = W / 'init/teacher_v5_fp16_params.pth'
if not TEACHER_P.exists():
    _sd = torch.load(TEACHER, map_location='cpu')
    torch.save({'params': _sd.get('params', _sd.get('params_ema'))}, TEACHER_P)

os.chdir(RE)
gb = torch.cuda.get_device_properties(0).total_memory / 1024 ** 3
batch = 12 if gb >= 30 else 6     # 56×56 LR patches (border 12)
workers = max(2, (os.cpu_count() or 4) // len(RUNS))
for tag, kd in RUNS.items():
    feat, conv = 64, 24
    base = f'thermal_v8_{tag}'
    if FINISH:
        tag += '_fin'
    name = f'thermal_v8_{tag}'
    o = yaml.safe_load(open('options/08_burst_align_x4.yml'))
    o['name'] = name
    o['network_g'].update(num_feat=feat, num_conv=conv, num_in_ch=7)
    o['path']['pretrain_network_g'] = 'experiments/pretrained_models/v8_rep_init_f64c24.pth'
    if FINISH:
        o['path']['pretrain_network_g'] = f'experiments/{base}/models/net_g_{FINISH}.pth'
        o['path']['param_key_g'] = 'params_ema'
        o['train']['scheduler'] = {'type': 'CosineAnnealingRestartLR', 'periods': [ITERS],
                                   'restart_weights': [1], 'eta_min': 1e-6}
    if kd > 0:
        o['path']['pretrain_network_t'] = str(TEACHER_P)
        o['path']['param_key_t'] = 'params'
        o['train']['distill_opt']['loss_weight'] = kd
    else:                           # t0: no single-frame teacher pulling the history weights back
        o.pop('network_t', None); o['train'].pop('distill_opt', None)
        o['path'].pop('pretrain_network_t', None); o['path'].pop('param_key_t', None)
    # the teacher is never saved: on --auto_resume basicsr would look for net_t_<iter>.pth
    o['path']['ignore_resume_networks'] = ['network_t']
    t = o['datasets']['train']
    t['batch_size_per_gpu'], t['num_worker_per_gpu'] = batch, workers
    o['train']['total_iter'] = ITERS
    o['logger']['save_checkpoint_freq'] = SAVE
    o['logger']['print_freq'] = 100
    opt = RE / f'options/v8_{tag}.yml'
    yaml.safe_dump(o, open(opt, 'w'), sort_keys=False)
    if (RE / 'experiments' / name / 'models' / f'net_g_{ITERS}.pth').exists():
        print(tag, 'already finished'); continue
    logf = open(W / f'train_{tag}.log', 'a')
    p = subprocess.Popen([sys.executable, 'realesrgan/train.py', '-opt', str(opt), '--auto_resume'],
                         cwd=RE, stdout=logf, stderr=subprocess.STDOUT, start_new_session=True,
                         env=dict(os.environ, PYTHONPATH=str(RE)))
    (W / f'train_{tag}.pid').write_text(str(p.pid))
    print(tag, f'{feat}/{conv}', 'pid', p.pid, f'batch {batch} workers {workers} iters {ITERS}')
