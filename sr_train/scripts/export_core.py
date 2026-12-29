#!/usr/bin/env python3
"""Thermal SR's NPU files for a large frame (Thermal Master X3): the network alone. What it adds to the
nearest-neighbour picture comes out as 16 planes on the sensor's grid; the app lays them into the 4x picture and adds
the skip (cpp/npu_io.cpp). Each PReLU is one multiplication and one maximum: a slope over 1 has its layer's
sign turned and its scale with it (weights per channel: int8 stays exact), and the next layer's turned back.
  litert venv: core.py <ckpt a16 .pth | ncnn stem> <WxH> <out stem> <real25.npz | mgt ...>"""
import os, sys
import numpy as np, torch, torch.nn as nn
S = os.environ['SR_SCRIPTS']; sys.path.insert(0, S)
from export_litert import ThermalSR, read_ncnn
from export_qat import SplitSR, turned
from quant_probe import stats, v6_inputs
torch.set_num_threads(2)

class Act(nn.Module):
    def __init__(self, a): super().__init__(); self.a = nn.Parameter(a.reshape(1, -1, 1, 1))
    def forward(self, x): return torch.maximum(x, x * self.a)

class Core(nn.Module):
    def __init__(self, convs, twins, slopes):
        super().__init__(); self.c, self.d, self.a = nn.ModuleList(), nn.ModuleDict(), nn.ModuleList(); sign = None
        for k, c in enumerate(convs):
            g = torch.ones(c.weight.shape[0]); a = None
            if k < len(slopes):
                a = slopes[k].clone(); big = a > 1; g[big] = -a[big]; a[big] = 1 / a[big]
            for src, dst in ((c, None), (twins.get(k), k)):
                if src is None: continue
                n = nn.Conv2d(src.weight.shape[1], src.weight.shape[0], src.weight.shape[2], padding=src.weight.shape[2] // 2)
                w = src.weight.data.clone()
                if sign is not None: w = w * sign.reshape(1, -1, 1, 1)
                n.weight.data = w * g.reshape(-1, 1, 1, 1); n.bias.data = (src.bias.data if src.bias is not None else torch.zeros(len(g))) * g
                if dst is None: self.c.append(n)
                else: self.d[str(k)] = n
            if a is not None: self.a.append(Act(a)); sign = torch.where(g < 0, -1., 1.)
    def forward(self, x):
        y = x.permute(0, 3, 1, 2)
        for k, c in enumerate(self.c):
            y = c(y) + self.d[str(k)](y) if str(k) in self.d else c(y)
            if k < len(self.a): y = self.a[k](y)
        return y.permute(0, 2, 3, 1)

def whole(core, x):     # what the app makes of it
    h, w = x.shape[:2]; o = core.reshape(h, w, 4, 4).transpose(0, 2, 1, 3).reshape(4 * h, 4 * w)
    return o + np.repeat(np.repeat(x[..., 0], 4, 0), 4, 1)

def run(path, xs):
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=path, num_threads=2); it.allocate_tensors()
    i, o = it.get_input_details()[0], it.get_output_details()[0]; out = []
    for x in xs:
        s, z = i['quantization']; it.set_tensor(i['index'], np.clip(np.round(x[None] / s) + z, -32768, 32767).astype(np.int16) if s else x[None])
        it.invoke(); y = it.get_tensor(o['index']).astype(np.float32); s, z = o['quantization']; out.append(((y - z) * s if s else y)[0])
    return out

if __name__ == '__main__':
    src, size, stem, real = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4:]
    import litert_torch
    from ai_edge_quantizer import quantizer, recipe
    w, h = map(int, size.split('x')); turn = w > h; q8 = src.endswith('.pth')
    if q8:
        ck = torch.load(src, map_location='cpu'); m = SplitSR(ck['params'], tuple(ck.get('split', ()))).eval()
        core = Core(m.c, {int(k): v for k, v in m.d.items()}, [p.weight.data for p in m.a]).eval()
    else:
        m = ThermalSR(*read_ncnn(src + '.param', src + '.bin')).eval(); core = Core(m.convs, {}, [p.weight.data for p in m.acts]).eval()
    ch = core.c[0].in_channels
    if ch == 25:
        xs = [turned(x) if turn else x for x in np.load(real[0])['x']]; cal, test = xs[::2], xs[1::2][::max(len(xs) // 6, 1)][:3]
    else:
        f = sorted(real); cal = [x for p in f[::2] for x in v6_inputs(p, 60, turn=turn)[:3]]; test = [x for p in f[1::2] for x in v6_inputs(p, 45, turn=turn)[:4]][:3]
    pad = lambda x: np.pad(x, ((0, h - x.shape[0]), (0, w - x.shape[1]), (0, 0)), mode='reflect')
    def pad2(x):
        while x.shape[0] < h or x.shape[1] < w: x = np.pad(x, ((0, min(h - x.shape[0], x.shape[0] - 1)), (0, min(w - x.shape[1], x.shape[1] - 1)), (0, 0)), mode='reflect')
        return x.astype(np.float32)
    cal, test = [pad2(x) for x in cal], [pad2(x) for x in test]
    with torch.no_grad():
        ref = [m(torch.from_numpy(x)[None]).numpy()[0, ..., 0] for x in test]
        alt = [whole(core(torch.from_numpy(x)[None]).numpy()[0], x) for x in test]
    print(os.path.basename(stem), 'rewritten vs original, PyTorch: max |d| %.2e' % max(np.abs(a - b).max() for a, b in zip(ref, alt)), flush=True)
    out = stem + ('_a16w8' if q8 else '_fp32') + '.tflite'; tmp = out + '.fp32'
    litert_torch.convert(core, (torch.from_numpy(cal[0])[None],)).export(tmp)
    if q8:
        q = quantizer.Quantizer(tmp); q.load_quantization_recipe(recipe.static_wi8_ai16())
        c = q.calibrate({'serving_default': [{'args_0': x[None]} for x in cal]})
        for v in c.values():
            for k in ('min', 'max'):
                if k in v: v[k] = v[k] * 2.0
        q.quantize(c).export_model(out, overwrite=True); os.remove(tmp)
    else: os.replace(tmp, out)
    print(os.path.basename(out), os.path.getsize(out), 'bytes, vs PyTorch:', stats(np.stack([whole(a, x) for a, x in zip(run(out, test), test)]), np.stack(ref)), flush=True)
