#!/usr/bin/env python3
"""
v8h on the VM (sr_train/PLAN_V8.md): t64 (v8c, 10 convs x 64) fine-tuned for frames without a
history — a stream's start, after the shutter, history refused. There t64 drew twice v6's fake hot
spots; v8t had such samples at 10 %, and never with the IIR frame still raw, which is what the app
feeds then. Both runs on the one GPU: h = more of them, the raw IIR frame included; hk = the same
with v8c c3 (64/24, the full model) as a burst teacher. Safe to run again after a lost VM.
"""
import os, pathlib, subprocess, sys
import torch, yaml

RE = pathlib.Path('/content/Real-ESRGAN')
W = pathlib.Path('/content/v8h')
RUNS = {'h': False, 'hk': True}      # with the c3 teacher?
ITERS = int(os.environ.get('V8_ITERS', 12000))
SAVE = int(os.environ.get('V8_SAVE', 2000))
FINISH = int(os.environ.get('V8_FINISH', 0))
os.chdir(RE)
gb = torch.cuda.get_device_properties(0).total_memory / 1024 ** 3
batch = 12 if gb >= 30 else 6     # 56×56 LR patches (crop 384, border 20)
workers = max(2, (os.cpu_count() or 4) // len(RUNS))
for tag, teach in RUNS.items():
    nf, feat, conv = 3, 64, 10
    base = f'thermal_v8h_{tag}'
    if FINISH:
        tag += '_fin'
    name = f'thermal_v8h_{tag}'
    o = yaml.safe_load(open('options/10_burst_iirch_x4.yml'))
    o['name'] = name
    o['network_g'].update(num_feat=feat, num_conv=conv, num_in_ch=3 * nf - 1)
    o['burst'].update(frames=nf, dup_prob=0.35, fresh_prob=0.6)
    o['path']['pretrain_network_g'] = 'experiments/pretrained_models/v8h_init.pth'
    o['path']['param_key_g'] = 'params_ema'
    if FINISH:
        o['path']['pretrain_network_g'] = f'experiments/{base}/models/net_g_{FINISH}.pth'
        o['path']['param_key_g'] = 'params_ema'
        o['train']['scheduler'] = {'type': 'CosineAnnealingRestartLR', 'periods': [ITERS],
                                   'restart_weights': [1], 'eta_min': 1e-6}
    if teach:
        o['network_t'] = {'type': 'SRVGGBurst', 'num_in_ch': 3 * nf - 1, 'num_out_ch': 1, 'num_feat': 64,
                          'num_conv': 24, 'upscale': 4, 'act_type': 'prelu'}
        o['train']['teacher_burst'] = True
        o['path'].update(pretrain_network_t='experiments/pretrained_models/v8h_teacher.pth', param_key_t='params')
    else:
        o.pop('network_t', None); o['train'].pop('distill_opt', None)
        o['path'].pop('pretrain_network_t', None); o['path'].pop('param_key_t', None)
    # the teacher is never saved: on --auto_resume basicsr would look for net_t_<iter>.pth
    o['path']['ignore_resume_networks'] = ['network_t']
    t = o['datasets']['train']
    t['batch_size_per_gpu'], t['num_worker_per_gpu'] = batch, workers
    o['train']['total_iter'] = ITERS
    o['train']['optim_g']['lr'] = 5e-5
    if not FINISH:
        o['train']['scheduler'] = {'type': 'CosineAnnealingRestartLR', 'periods': [ITERS],
                                   'restart_weights': [1], 'eta_min': 1e-6}
    o['logger']['save_checkpoint_freq'] = SAVE
    o['logger']['print_freq'] = 100
    opt = RE / f'options/v8h_{tag}.yml'
    yaml.safe_dump(o, open(opt, 'w'), sort_keys=False)
    if (RE / 'experiments' / name / 'models' / f'net_g_{ITERS}.pth').exists():
        print(tag, 'already finished'); continue
    logf = open(W / f'train_{tag}.log', 'a')
    p = subprocess.Popen([sys.executable, 'realesrgan/train.py', '-opt', str(opt), '--auto_resume'],
                         cwd=RE, stdout=logf, stderr=subprocess.STDOUT, start_new_session=True,
                         env=dict(os.environ, PYTHONPATH=str(RE)))
    (W / f'train_{tag}.pid').write_text(str(p.pid))
    print(tag, f'{feat}/{conv}', 'pid', p.pid, f'batch {batch} workers {workers} iters {ITERS}')
