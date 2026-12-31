#!/usr/bin/env python3
"""A QAT checkpoint (colab/qat/train_qat.py) → a quantised .onnx for AMD's Ryzen AI NPU (the
desktop app's WinMl.kt): int16 activations, int8 weights, symmetric, in the
layout AMD's own Quark writes for A16W8. Checked on real recordings against the shipped fp32 network.

The NPU's compiler has no PReLU: it is written as Max(x, slope · x), the same for slopes up to 1; a
channel with a larger one is negated, which turns its slope into 1 / slope, and undone in the next
layer's weights. Two files: <out>.onnx has a scale for each channel of the weights, as trained;
<out>_t.onnx one for each tensor, coarser, should the compiler refuse the first.
Input and output (xq, yq) are the int16 values themselves; their scales are in the metadata.
Height and width are the calibration's: WinMl.kt writes the camera's in.

A v9 network's inputs come ready made: an .npz with x = frames × h × w × 25, in place of the recordings.

  python sr_train/scripts/export_onnx_a16w8.py --ckpt t64h_a16.pth --fp32 <fp32 .onnx> --out thermal_v8t_a16w8 mgt/*.mgt
"""
import argparse, os, sys
import numpy as np, onnx, onnxruntime as ort, torch
from onnx import helper as H, numpy_helper as N, TensorProto as T
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from quant_probe import stats, v6_inputs, v8c_inputs  # noqa: E402

MS = 'com.microsoft'                 # its Q/DQ take int16 below opset 21


def layers(path):
    ck = torch.load(path, map_location='cpu'); sd = ck['params']
    n = len([k for k in sd if k.endswith('.weight') and sd[k].dim() == 4])
    W = [sd[f'body.{2*k}.weight'].double().numpy() for k in range(n)]
    B = [sd[f'body.{2*k}.bias'].double().numpy() for k in range(n)]
    S = [sd[f'body.{2*k+1}.weight'].double().numpy() for k in range(n - 1)]
    return W, B, S, tuple(ck.get('split', ()))


def rewrite(W, B, S):
    """Slopes to at most 1."""
    W, B, S = [w.copy() for w in W], [b.copy() for b in B], [s.copy() for s in S]
    for k, s in enumerate(S):
        f = s > 1
        W[k][f] *= -1; B[k][f] *= -1; W[k + 1][:, f] *= -s[f][None, :, None, None]
        S[k] = np.where(f, 1 / np.where(f, s, 1), s)
    return W, B, S


def build(W, B, S, split, h, w, scale=None, per_channel=False):
    """The graph: float without [scale] (tensor name → activation scale), else quantised."""
    nodes, inits, q = [], [], scale is not None
    const = lambda name, a: (inits.append(N.from_array(a, name)), name)[1]
    def dq(x, sc, name, kind=np.int16, **axis):
        const(name + '_s', np.asarray(sc, np.float32)); const(name + '_z', np.zeros(np.shape(sc), kind))
        nodes.append(H.make_node('DequantizeLinear', [x, name + '_s', name + '_z'], [name], name=name + '_dq', domain=MS, **axis))
        return name
    def act(x, sc):                   # a node's float output → its int16 → float again
        if not q: return x
        const(x + '_qs', np.float32(sc)); const(x + '_qz', np.int16(0))
        nodes.append(H.make_node('QuantizeLinear', [x, x + '_qs', x + '_qz'], [x + '_q'], name=x + '_ql', domain=MS))
        return dq(x + '_q', sc, x + '_d')
    def conv(x, xs, w, b, name):
        """Its output, and what int8 leaves of the weights."""
        if not q: i, left = [x, const('w' + name, w.astype(np.float32)), const('b' + name, b.astype(np.float32))], None
        else:
            sw = np.maximum(np.abs(w).max((1, 2, 3)) if per_channel else np.abs(w).max(), 1e-9) / 127
            e = sw[:, None, None, None] if per_channel else sw; ax = {'axis': 0} if per_channel else {}
            wq = np.clip(np.round(w / e), -127, 127); left = w - wq * e; bq = np.round(b / (xs * sw))
            assert np.abs(bq).max() < 2 ** 31 - 1, name
            i = [x, dq(const('w' + name, wq.astype(np.int8)), sw, 'w' + name + '_d', np.int8, **ax),
                 dq(const('b' + name, bq.astype(np.int32)), xs * sw, 'b' + name + '_d', np.int32, **ax)]
        nodes.append(H.make_node('Conv', i, ['c' + name], name='conv' + name, kernel_shape=[3, 3], pads=[1] * 4, strides=[1, 1], dilations=[1, 1], group=1))
        return 'c' + name, left
    xs = scale['x'] if q else 0; x = dq('xq', xs, 'x_d') if q else 'x'
    for k in range(len(W)):
        sc = scale[f'c{k}'] if q else 0
        y, left = conv(x, xs, W[k], B[k], str(k))
        if q and k in split:          # int8 is too coarse here: a second one for the rest
            r, _ = conv(x, xs, left, np.zeros_like(B[k]), f'{k}r')
            nodes.append(H.make_node('Add', [act(y, sc), act(r, sc)], [f't{k}'], name=f'add{k}')); y = f't{k}'
        if k == len(W) - 1: break
        x = act(y, sc)
        if q:
            sl = max(np.abs(S[k]).max(), 1e-6) / 32767
            s = dq(const(f's{k}', np.round(S[k] / sl).astype(np.int16)[:, None, None]), sl, f's{k}_d')
        else: s = const(f's{k}', S[k].astype(np.float32)[:, None, None])
        nodes.append(H.make_node('Mul', [x, s], [f'm{k}'], name=f'mul{k}'))
        nodes.append(H.make_node('Max', [x, act(f'm{k}', sc)], [f'p{k}'], name=f'max{k}'))
        x, xs = act(f'p{k}', sc), sc
    if q: act(y, sc); nodes.pop()     # the int16 itself goes out
    nodes[-1].output[0] = 'yq' if q else 'y'
    used = {i for n in nodes for i in n.input}; t = T.INT16 if q else T.FLOAT
    g = H.make_graph(nodes, 'thermal_sr', [H.make_tensor_value_info('xq' if q else 'x', t, [1, W[0].shape[1], h, w])],
                     [H.make_tensor_value_info('yq' if q else 'y', t, [1, 16, h, w])], [i for i in inits if i.name in used])
    m = H.make_model(g, producer_name='LibreTherm', ir_version=8, opset_imports=[H.make_opsetid('', 17)] + ([H.make_opsetid(MS, 1)] if q else []))
    if q: H.set_model_props(m, {'x_scale': repr(float(np.float32(scale['x']))), 'y_scale': repr(float(np.float32(sc)))})
    return m


def session(m):
    o = ort.SessionOptions(); o.intra_op_num_threads = 4; o.log_severity_level = 3
    return ort.InferenceSession(m if isinstance(m, str) else m.SerializeToString(), o, providers=['CPUExecutionProvider'])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--ckpt', required=True); ap.add_argument('--fp32', required=True); ap.add_argument('--out', required=True)
    ap.add_argument('--widen', type=float, default=2.0); ap.add_argument('mgt', nargs='+')
    a = ap.parse_args()
    W0, B0, S0, split = layers(a.ckpt); inputs = v8c_inputs if W0[0].shape[1] > 3 else v6_inputs
    f = sorted(a.mgt); chw = lambda x: x.transpose(2, 0, 1)[None]
    if f[0].endswith('.npz'): x = np.load(f[0])['x']; cal, test = [chw(v) for v in x[::2]], [chw(v) for v in x[1::2]]
    else: cal = [chw(x) for p in f[::2] for x in inputs(p, 60, turn=True)[:2]]
    if not f[0].endswith('.npz'): test = [chw(x) for p in f[1::2] for x in inputs(p, 45, turn=True)[:2]]
    h, w = cal[0].shape[2:]
    ref = session(a.fp32)
    if tuple(ref.get_inputs()[0].shape[2:]) != (h, w): raise SystemExit(f'fp32 is for {ref.get_inputs()[0].shape}')
    end = lambda x, y: np.clip(y + x[:, :1], 0, 1)          # the native side's fixed end
    want = np.concatenate([end(x, ref.run(None, {'x': x})[0]) for x in test])
    def one(per_channel):
        W, B, S = rewrite(W0, B0, S0)
        fl = build(W, B, S, (), h, w)
        for n in fl.graph.node:
            if n.op_type == 'Conv' and n.output[0] != 'y': fl.graph.output.append(H.make_tensor_value_info(n.output[0], T.FLOAT, None))
        s = session(fl); top = {}
        for x in cal:
            for o, v in zip(s.get_outputs(), s.run(None, {'x': x})): top[o.name] = max(top.get(o.name, 0), float(np.abs(v).max()))
        last = len(W) - 1
        sc = {'x': 1 / 32767, **{f'c{k}': top['y' if k == last else f'c{k}'] * a.widen / 32767 for k in range(len(W))}}
        m = build(W, B, S, split, h, w, sc, per_channel); q = session(m)
        got = np.concatenate([end(x, q.run(None, {'xq': np.round(x * 32767).astype(np.int16)})[0].astype(np.float32) * np.float32(sc[f'c{last}'])) for x in test])
        return m, got
    for per_channel, to in (True, a.out + '.onnx'), (False, a.out + '_t.onnx'):
        m, got = one(per_channel); onnx.save(m, to)
        print(f'{os.path.basename(to)}: {os.path.getsize(to)} bytes, {len(test)} real frames against fp32:', stats(got, want), flush=True)


if __name__ == '__main__':
    main()
