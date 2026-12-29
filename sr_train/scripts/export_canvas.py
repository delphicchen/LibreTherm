#!/usr/bin/env python3
"""The one-size-for-all NPU models (NpuCanvas.net): each Thermal SR size at a fixed 320x240 and
240x320 "canvas", and at 384x288 / 288x384 (Thermal Master X3). The full one comes from export_v9.py
since v9; rename the files to .npu. The app pads any smaller frame that has no model of its own shape onto it.
fp32 straight from the ncnn files the APK ships, a16w8 from the QAT checkpoints (export_qat.py).

  The light full model (t64) has its own files the same way: `full` at 256x192 / 192x256, and
`light` = the same network at 160x120 / 120x160, where `full` is the deeper c3.

  litert venv: python scripts/export_canvas.py <full|light|medium|lite|micro> <WxH> <out dir> mgt/*.mgt
"""
import os, subprocess, sys
import numpy as np, torch
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE)
from export_litert import ThermalSR, read_ncnn  # noqa: E402
A = os.path.join(HERE, '../../android2/app/src/main/assets')
AR = os.path.join(HERE, '../models/archive')
NCNN = {'full': 'model/thermal_256x192_fp16', 'light': 'model/thermal_256x192_fp16', 'medium': 'model-medium/thermal_160x120_fp16',
        'lite': 'model-lite/thermal_160x120_fp16', 'micro': 'model-micro/thermal_160x120_fp16'}
CK = {'full': 'v8h_qat/t64h_a16.pth', 'light': 'v8h_qat/t64h_a16.pth', 'medium': 'v6_qat/medium_a16.pth', 'lite': 'v6_qat/lite_a16.pth', 'micro': 'v6_qat/micro_a16.pth'}

if __name__ == '__main__':
    tier, size, out, mgt = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4:]
    torch.set_num_threads(2)
    import litert_torch
    w, h = map(int, size.split('x')); p = os.path.join(A, NCNN[tier])
    m = ThermalSR(*read_ncnn(p + '.param', p + '.bin')).eval()
    stem = os.path.join(out, 'thermal_sr_' + ('' if tier == 'full' else tier + '_') + size)
    litert_torch.convert(m, (torch.zeros(1, h, w, m.frames),)).export(stem + '_fp32.tflite')
    subprocess.run([sys.executable, os.path.join(HERE, 'export_qat.py'), '--ckpt', os.path.join(AR, CK[tier]),
                    '--fp32', stem + '_fp32.tflite', '--out', stem + '_a16w8.tflite', '--test', '2' if w * h > 256 * 192 else '6', *mgt], check=True)
