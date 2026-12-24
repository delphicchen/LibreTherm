#!/usr/bin/env python3
"""A retrained SRVGG (folded .pth) into the ncnn .bin of a model with the same graph: weights
fp16 (to nearest; pnnx truncates, the only difference to its files) behind ncnn's flag, 4-byte
aligned; biases and PReLU slopes fp32. The .param stays as it is.

  python scripts/pth_into_ncnn.py <folded.pth> <same-graph .param> <out .bin>
"""
import re, sys
import numpy as np, torch

def blob(sd, param):
    sd = sd.get('params_ema', sd.get('params', sd)); convs, slopes, out = [], [], []
    i = 0
    while f'body.{i}.weight' in sd:
        (convs if sd[f'body.{i}.weight'].dim() == 4 else slopes).append(i); i += 1
    for line in open(param):
        t = line.split()
        if not t or t[0] not in ('Convolution', 'PReLU'): continue
        kv = dict(x.split('=') for x in t if re.fullmatch(r'-?\d+=\S+', x))
        if t[0] == 'PReLU':
            w = sd[f'body.{slopes.pop(0)}.weight'].float().numpy(); assert w.size == int(kv['0'])
            out.append(w.astype('<f4').tobytes()); continue
        k = convs.pop(0); w = sd[f'body.{k}.weight'].float().numpy(); b = sd[f'body.{k}.bias'].float().numpy()
        assert w.size == int(kv['6']) and b.size == int(kv['0']) and kv.get('5') == '1', line
        raw = w.astype('<f2').tobytes()
        out.append(np.uint32(0x01306B47).tobytes() + raw + b'\0' * (-len(raw) % 4) + b.astype('<f4').tobytes())
    assert not convs and not slopes, 'layers left over'
    return b''.join(out)

if __name__ == '__main__':
    b = blob(torch.load(sys.argv[1], map_location='cpu'), sys.argv[2])
    open(sys.argv[3], 'wb').write(b); print(len(b), 'bytes')
