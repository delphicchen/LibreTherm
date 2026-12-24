"""AI 對齊's wide look for the NPU: export_align_litert.py's encoders on the bigger window
(10×14 cells past the footprint: v 140×192), as fp32 and as int16 activations / int8 weights
(calibrated on half of the phone dumps, ranges ×2; checked on the other half).

  litert venv: python scripts/export_align_wide.py runs/align_v4/search32d/align_net.pth \
      <dump dirs...> --out ../android2/app/src/main/assets/npu
  then sr_train/scripts/a16w8_scales.py for the scales.
"""
import argparse, copy, glob, json, os, sys, warnings
warnings.filterwarnings('ignore')
import numpy as np
import torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from accept_align import bursts  # noqa: E402
from export_align_litert import Encoders, std  # noqa: E402
from guided.align_net import make  # noqa: E402
from search_probe import inputs, line, load  # noqa: E402

RY, RX, NAME = 10, 14, 'align_wide'


def match(ft, fv, k):
    """align_match.h: the shift around the softmax peak."""
    ft = ft / np.maximum(np.linalg.norm(ft, axis=-1, keepdims=True), 1e-12)
    fv = fv / np.maximum(np.linalg.norm(fv, axis=-1, keepdims=True), 1e-12)
    fh, fw, ry, rx = k['fh'], k['fw'], k['ry'], k['rx']
    s = np.array([[(ft * fv[i:i + fh, j:j + fw]).sum() for j in range(2 * rx + 1)] for i in range(2 * ry + 1)]) / (fh * fw) * k['temp']
    p = np.exp(s - s.max()); c = 1 / p.sum()
    i, j = np.unravel_index(p.argmax(), p.shape); gy, gx = np.mgrid[-ry:ry + 1, -rx:rx + 1]
    p = p * (abs(gy - gy[i, j]) <= 1) * (abs(gx - gx[i, j]) <= 1); p /= p.sum()
    return np.array([(p * gx).sum() / fw, (p * gy).sum() / fh, c])


def main():
    ap = argparse.ArgumentParser(); ap.add_argument('pth'); ap.add_argument('dumps', nargs='+'); ap.add_argument('--out', required=True)
    a = ap.parse_args()
    st = torch.load(a.pth, map_location='cpu'); net = make(st['arch']).eval(); net.load_state_dict(st['model']); enc = Encoders(net).eval()
    data = []
    for s in bursts(a.dumps):
        for n in (0, 4, 8):
            th, up, j = load(f'{s}_{n}'); D0, k0 = line(j)
            t, v, _ = inputs(th, up, j, D0 + k0 * 1.2, RY, RX); data.append((std(t)[None, ..., None], std(v)[None, ..., None]))
    import litert_torch
    from ai_edge_litert.interpreter import Interpreter
    from ai_edge_quantizer import quantizer, recipe
    fp = os.path.join(a.out, NAME + '_fp32.tflite'); q8 = os.path.join(a.out, NAME + '_a16w8.tflite')
    litert_torch.convert(enc, tuple(torch.from_numpy(x) for x in data[0])).export(fp)
    r = Interpreter(model_path=fp).get_signature_runner('serving_default'); I, O = r.get_input_details(), r.get_output_details()
    ti = next(n for n in I if I[n]['shape'][1] == 30); vi = next(n for n in I if n != ti)
    fo = next(n for n in O if O[n]['shape'][1] == net.fh); vo = next(n for n in O if n != fo)
    k = dict(fh=net.fh, fw=net.fw, ry=RY, rx=RX, c=net.enc_t[-1].out_channels, temp=float(net.temp), arch=st['arch'], it=st.get('it'),
             t_input=ti, v_input=vi, ft_output=fo, fv_output=vo, signature='serving_default')
    json.dump(k, open(os.path.join(a.out, NAME + '_fp32.json'), 'w'), indent=1)
    rc = recipe.static_wi8_ai16(); q = quantizer.Quantizer(fp); q.load_quantization_recipe(rc)
    cal = copy.deepcopy(q.calibrate({'serving_default': [{ti: t, vi: v} for t, v in data[::2]]}))
    for c in cal.values():
        for m in ('min', 'max'):
            if m in c: c[m] = c[m] * 2
    q = quantizer.Quantizer(fp); q.load_quantization_recipe(rc); q.quantize(cal).export_model(q8, overwrite=True)

    def run(p):
        r = Interpreter(model_path=p).get_signature_runner('serving_default'); I, O = r.get_input_details(), r.get_output_details()
        qz = lambda x, d: x if not d['quantization'][0] else np.clip(np.round(x / d['quantization'][0]), -32768, 32767).astype(d['dtype'])
        dz = lambda y, d: y[0] if not d['quantization'][0] else y[0].astype(np.float32) * d['quantization'][0]
        out = []
        for t, v in data[1::2]:
            o = r(**{ti: qz(t, I[ti]), vi: qz(v, I[vi])}); out.append(match(dz(o[fo], O[fo]), dz(o[vo], O[vo]), k))
        return np.array(out)
    with torch.no_grad():
        ref = np.array([match(*(x[0].numpy() for x in enc(torch.from_numpy(t), torch.from_numpy(v))), k) for t, v in data[1::2]])
    for p in (fp, q8):
        d = np.abs(run(p) - ref); m = d[:, :2].max(1)
        print(os.path.basename(p), os.path.getsize(p), f'{len(m)} inputs: shift median {np.median(m):.5f} max {m.max():.5f}  conf max {d[:, 2].max():.4f}')


if __name__ == '__main__':
    main()
