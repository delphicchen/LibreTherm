#!/usr/bin/env python3
"""
Start the v8c runs on the VM (sr_train/PLAN_V8.md), detached, both at once on the one GPU: input
[the app's IIR-denoised current frame, N raw aligned frames, shift planes], N = 3 (c3) and 5 (c5),
no teacher, warm-started by scripts/expand_v8_frames.py --iir (c3 from v8 t0, c5 from v8b f5), on
10_burst_iirch_x4.yml. Logs in /content/v8c/train_<tag>.log, checkpoints in
experiments/thermal_v8c_<tag>/. Safe to run again after a lost VM (--auto_resume).
"""
import os, pathlib, subprocess, sys
import torch, yaml

RE = pathlib.Path('/content/Real-ESRGAN')
W = pathlib.Path('/content/v8c')
RUNS = {'c3': 3, 'c5': 5}          # raw frames; + the IIR channel; f64c24, no teacher
ITERS = int(os.environ.get('V8_ITERS', 20000))
SAVE = int(os.environ.get('V8_SAVE', 2500))
FINISH = int(os.environ.get('V8_FINISH', 0))
os.chdir(RE)
gb = torch.cuda.get_device_properties(0).total_memory / 1024 ** 3
batch = 12 if gb >= 30 else 6     # 56×56 LR patches (crop 384, border 20)
workers = max(2, (os.cpu_count() or 4) // len(RUNS))
for tag, nf in RUNS.items():
    feat, conv = 64, 24
    base = f'thermal_v8c_{tag}'
    if FINISH:
        tag += '_fin'
    name = f'thermal_v8c_{tag}'
    o = yaml.safe_load(open('options/10_burst_iirch_x4.yml'))
    o['name'] = name
    o['network_g'].update(num_feat=feat, num_conv=conv, num_in_ch=3 * nf - 1)
    o['burst']['frames'] = nf
    o['path']['pretrain_network_g'] = f'experiments/pretrained_models/v8c_init_c{nf}.pth'
    if FINISH:
        o['path']['pretrain_network_g'] = f'experiments/{base}/models/net_g_{FINISH}.pth'
        o['path']['param_key_g'] = 'params_ema'
        o['train']['scheduler'] = {'type': 'CosineAnnealingRestartLR', 'periods': [ITERS],
                                   'restart_weights': [1], 'eta_min': 1e-6}
    o.pop('network_t', None); o['train'].pop('distill_opt', None)
    o['path'].pop('pretrain_network_t', None); o['path'].pop('param_key_t', None)
    # the teacher is never saved: on --auto_resume basicsr would look for net_t_<iter>.pth
    o['path']['ignore_resume_networks'] = ['network_t']
    t = o['datasets']['train']
    t['batch_size_per_gpu'], t['num_worker_per_gpu'] = batch, workers
    o['train']['total_iter'] = ITERS
    o['logger']['save_checkpoint_freq'] = SAVE
    o['logger']['print_freq'] = 100
    opt = RE / f'options/v8c_{tag}.yml'
    yaml.safe_dump(o, open(opt, 'w'), sort_keys=False)
    if (RE / 'experiments' / name / 'models' / f'net_g_{ITERS}.pth').exists():
        print(tag, 'already finished'); continue
    logf = open(W / f'train_{tag}.log', 'a')
    p = subprocess.Popen([sys.executable, 'realesrgan/train.py', '-opt', str(opt), '--auto_resume'],
                         cwd=RE, stdout=logf, stderr=subprocess.STDOUT, start_new_session=True,
                         env=dict(os.environ, PYTHONPATH=str(RE)))
    (W / f'train_{tag}.pid').write_text(str(p.pid))
    print(tag, f'{feat}/{conv}', 'pid', p.pid, f'batch {batch} workers {workers} iters {ITERS}')
