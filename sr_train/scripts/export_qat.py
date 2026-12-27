#!/usr/bin/env python3
"""A QAT checkpoint (colab/qat/train_qat.py) → a16w8 .tflite, checked on real recordings against
the shipped fp32 .tflite. The first layers in `split` become two int8 convs added together.
The quantizer's activation ranges are doubled: it averages them over the calibration frames,
which clips; int16 has the room.

  litert venv: python scripts/export_qat.py --ckpt c3_a16.pth --fp32 <shipped fp32 .tflite> --out x_a16w8.tflite mgt/*.mgt
"""
import argparse, copy, os, sys
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from quant_probe import q_weight, stats, v6_inputs, v8c_inputs  # noqa: E402


class SplitSR(nn.Module):
    def __init__(self, sd, split):
        super().__init__()
        n = len([k for k in sd if k.endswith('.weight') and sd[k].dim() == 4])
        self.c, self.d, self.a, self.split = nn.ModuleList(), nn.ModuleDict(), nn.ModuleList(), split
        for k in range(n):
            w, b = sd[f'body.{2*k}.weight'].float(), sd[f'body.{2*k}.bias'].float()
            q = q_weight(w)
            def conv(w, b=None):
                c = nn.Conv2d(w.shape[1], w.shape[0], w.shape[2], padding=w.shape[2] // 2, bias=b is not None)
                c.weight.data = w.clone()
                if b is not None: c.bias.data = b.clone()
                return c
            self.c.append(conv(q, b))
            if k in split: self.d[str(k)] = conv(q_weight(w - q), torch.zeros_like(b))
            if k < n - 1:
                p = nn.PReLU(w.shape[0]); p.weight.data = sd[f'body.{2*k+1}.weight'].float().clone(); self.a.append(p)

    def forward(self, x):
        x = x.permute(0, 3, 1, 2); y = x
        for k, c in enumerate(self.c):
            y = c(y) + self.d[str(k)](y) if k in self.split else c(y)
            if k < len(self.a): y = self.a[k](y)
        y = F.pixel_shuffle(y, 4) + F.interpolate(x[:, :1], scale_factor=4, mode='nearest')
        return y.permute(0, 2, 3, 1)


def turned(x):
    """A v9 input (h, w, 25) transposed: also the shifts' x and y, and the average's places in each 4×4."""
    p = [0, 1, 2, 3, 5, 4, 7, 6] + [8 + 4 * k + j for j in range(4) for k in range(4)] + [24]
    return np.ascontiguousarray(x.transpose(1, 0, 2)[..., p])


def run(path, xs):
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=path, num_threads=2); it.allocate_tensors()
    i, o = it.get_input_details()[0], it.get_output_details()[0]; out = []
    for x in xs:
        s, z = i['quantization']; x = x[None]
        it.set_tensor(i['index'], np.clip(np.round(x / s) + z, -32768, 32767).astype(np.int16) if s else x)
        it.invoke(); y = it.get_tensor(o['index']).astype(np.float32); s, z = o['quantization']
        out.append((y - z) * s if s else y)
    return np.concatenate(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--ckpt', required=True); ap.add_argument('--fp32', required=True); ap.add_argument('--out', required=True)
    ap.add_argument('--widen', type=float, default=2.0); ap.add_argument('--test', type=int, default=6); ap.add_argument('--real', help='v9: the .npz of 25-plane inputs recorded from the app\'s loop, instead of the recordings'); ap.add_argument('mgt', nargs='*')
    a = ap.parse_args(); torch.set_num_threads(2)
    import litert_torch
    from ai_edge_quantizer import quantizer, recipe
    from ai_edge_litert.interpreter import Interpreter
    _, H, W, C = Interpreter(model_path=a.fp32).get_input_details()[0]['shape']   # a bigger model: mirror-pad the frames
    inputs = v6_inputs if C == 3 else v8c_inputs
    turn = bool(W > H)                                                           # the recordings are portrait
    ck = torch.load(a.ckpt, map_location='cpu'); net = SplitSR(ck['params'], tuple(ck.get('split', ()))).eval()
    if a.real:
        xs = list(np.load(a.real)['x'])
        if turn: xs = [turned(x) for x in xs]
        cal, test = xs[::2], xs[1::2][::max(len(xs) // 2 // a.test, 1)][:a.test]
    else: f = sorted(a.mgt); cal = [x for p in f[::2] for x in inputs(p, 60, turn=turn)[:3]]; test = [x for p in f[1::2] for x in inputs(p, 45, turn=turn)[:4]][:a.test]
    if cal[0].shape[0] != (120 if turn else 160): raise SystemExit('expects the portrait recordings')
    pad = lambda x: np.pad(x, ((0, H - x.shape[0]), (0, W - x.shape[1]), (0, 0)), mode='reflect')
    cal, test = [pad(x) for x in cal], [pad(x) for x in test]
    tmp = a.out + '.fp32'; litert_torch.convert(net, (torch.from_numpy(cal[0])[None],)).export(tmp)
    q = quantizer.Quantizer(tmp); q.load_quantization_recipe(recipe.static_wi8_ai16())
    c = q.calibrate({'serving_default': [{'args_0': x[None]} for x in cal]})
    for v in c.values():
        for m in ('min', 'max'):
            if m in v: v[m] = v[m] * a.widen
    q.quantize(c).export_model(a.out, overwrite=True); os.remove(tmp)
    print(f"{os.path.basename(a.ckpt)} it {ck.get('it')}: {os.path.getsize(a.out)} bytes, {len(test)} real frames vs fp32:", stats(run(a.out, test), run(a.fp32, test)))


if __name__ == '__main__':
    main()
