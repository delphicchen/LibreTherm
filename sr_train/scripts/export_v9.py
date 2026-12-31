#!/usr/bin/env python3
"""The app's v9 NPU / GPU files of one shape (sr_train/PLAN_V9.md): fp32 from the ncnn files the APK ships, a16w8 from
the QAT checkpoint (qat_v9.py) when there is one, and the .json next to them.

  litert venv: python scripts/export_v9.py <full|light|canvas|medium|lite|micro> <WxH> <assets dir> <real25 .npz> <out dir> [qat .pth]
"""
import json, os, subprocess, sys
import numpy as np, torch
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE)
from export_litert import ThermalSR, read_ncnn  # noqa: E402
from export_qat import run, stats, turned  # noqa: E402

if __name__ == '__main__':
    kind, size, assets, real, out = sys.argv[1:6]; qat = sys.argv[6] if len(sys.argv) > 6 else None
    torch.set_num_threads(2); w, h = map(int, size.split('x'))
    deep = kind == 'full' and w * h == 160 * 120                  # c3; every other shape and `light`: t64
    small = kind in ('medium', 'lite', 'micro')                   # one network for every camera but the X3
    p = os.path.join(assets, f'model-{kind}/thermal_160x120_fp16' if small else 'model/thermal_%s_fp16' % ('160x120' if deep else '256x192'))
    m = ThermalSR(*read_ncnn(p + '.param', p + '.bin')).eval()
    stem = os.path.join(out, 'thermal_sr_' + (kind + '_' if small or kind == 'light' else '') + size); large = w * h > 256 * 192; ext = '.npu' if large else '.tflite'
    if not os.path.exists(stem + '_fp32' + ext):
        import litert_torch
        litert_torch.convert(m, (torch.zeros(1, h, w, m.frames),)).export(stem + '_fp32.tflite')
        xs = [turned(x) if w > h else x for x in np.load(real)['x'][::9]][:3]
        xs = [np.pad(x, ((0, h - x.shape[0]), (0, w - x.shape[1]), (0, 0)), mode='reflect') for x in xs]
        with torch.no_grad(): ref = np.concatenate([m(torch.from_numpy(x)[None]).numpy() for x in xs])
        print(os.path.basename(stem), 'fp32 vs PyTorch:', stats(run(stem + '_fp32.tflite', xs), ref), flush=True)
        if ext != '.tflite': os.rename(stem + '_fp32.tflite', stem + '_fp32' + ext)
        f = lambda *s: {'dtype': 'float32', 'scale': 0.0, 'zero_point': 0, 'shape': list(s)}
        json.dump({'fp32': {'in': f(1, h, w, m.frames), 'out': f(1, 4 * h, 4 * w, 1)}, 'model': 'v9'}, open(stem + '.json', 'w'), indent=1)
    if qat:
        subprocess.run([sys.executable, os.path.join(HERE, 'export_qat.py'), '--ckpt', qat, '--fp32', stem + '_fp32' + ext, '--real', real,
                        '--out', stem + '_a16w8.tflite', '--test', '3' if large else '8'], check=True)
        if ext != '.tflite': os.rename(stem + '_a16w8.tflite', stem + '_a16w8' + ext)
