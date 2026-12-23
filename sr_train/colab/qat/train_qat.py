#!/usr/bin/env python3
"""Quantization-aware fine-tune of the shipped v8c networks for an int8-weight NPU model.

The teacher is the shipped fp32 network, the student the same one with int8 weights (per output
channel, symmetric, as the LiteRT quantizer does it). The first two layers get two int8 convs
each, added together: the first one subtracts near-equal frames, where one int8 is too coarse.
Loss: L1 to the teacher + the worst 0.5 % of the pixels. Inputs: thermal_v6.synth_burst on CIDIS.

    python train_qat.py --pth x.pth --tag c3_a16 --act 16 [--iters 8000]

--act 8: 8-bit activations as well (for the CPU). --ends: with it, the first and the last conv
stay in float (weights and activations) — the picture enters and leaves there.
"""
import argparse, glob, os, pathlib, sys, time
import cv2, numpy as np, torch, torch.nn as nn, torch.nn.functional as F, yaml
HERE = pathlib.Path(__file__).resolve().parent
for p in (HERE, HERE / 'scripts', HERE.parents[1], HERE.parents[1] / 'scripts'):
    sys.path.insert(0, str(p))
from thermal_arch.thermal_v6 import synth_burst  # noqa: E402


def qw(w, m=127):
    s = w.detach().abs().amax((1, 2, 3), keepdim=True).clamp_min(1e-8) / m
    return torch.round(w / s).clamp(-m, m) * s


class QNet(nn.Module):
    """SRVGGNetCompact from a plain checkpoint; quant=False runs it in float."""
    def __init__(self, sd, act=16, split=(0, 1), ends=False):
        super().__init__()
        n = len([k for k in sd if k.endswith('.weight') and sd[k].dim() == 4])
        self.w = nn.ParameterList([nn.Parameter(sd[f'body.{2*k}.weight'].float().clone()) for k in range(n)])
        self.b = nn.ParameterList([nn.Parameter(sd[f'body.{2*k}.bias'].float().clone()) for k in range(n)])
        self.a = nn.ParameterList([nn.Parameter(sd[f'body.{2*k+1}.weight'].float().clone()) for k in range(n - 1)])
        self.split, self.act, self.quant, self.observe = tuple(split), act, True, True
        self.fl = (0, n - 1) if ends else ()     # layers left in float
        self.register_buffer('lo', torch.zeros(2 * n)); self.register_buffer('hi', torch.zeros(2 * n))

    def weight(self, k):
        w = self.w[k]
        if not self.quant or k in self.fl:
            return w
        q = qw(w.detach())
        if k in self.split:
            q = q + qw(w.detach() - q)
        return w + (q - w.detach())             # straight through

    def aq(self, y, i):
        if self.act != 8 or not self.quant:     # int16 activations cost < 0.05 level: not simulated
            return y
        if self.training and self.observe:
            lo, hi = torch.quantile(y.detach().flatten()[::37].float(), torch.tensor([1e-4, 1 - 1e-4], device=y.device))
            m = 0.99 if self.hi[i] > 0 else 0.0
            self.lo[i] = m * self.lo[i] + (1 - m) * lo.clamp(max=0); self.hi[i] = m * self.hi[i] + (1 - m) * hi.clamp(min=1e-4)
        lo, hi = self.lo[i].clone(), self.hi[i].clone()
        s = (hi - lo) / 255
        c = torch.minimum(torch.maximum(y, lo), hi)
        return c + (torch.round((c - lo) / s) * s + lo - c).detach()

    def forward(self, x):
        y, n = x, len(self.w)
        for k in range(n):
            y = F.conv2d(y, self.weight(k), self.b[k], padding=self.w[k].shape[-1] // 2)
            if k < n - 1:                       # the last conv and the skip stay 16-bit
                y = y if k in self.fl else self.aq(y, 2 * k)
                y = self.aq(F.prelu(y, self.a[k]), 2 * k + 1)
        return F.pixel_shuffle(y, 4) + F.interpolate(x[:, :1], scale_factor=4, mode='nearest')

    def plain(self):
        sd = {}
        for k in range(len(self.w)):
            sd[f'body.{2*k}.weight'] = self.w[k].detach().cpu(); sd[f'body.{2*k}.bias'] = self.b[k].detach().cpu()
            if k < len(self.a): sd[f'body.{2*k+1}.weight'] = self.a[k].detach().cpu()
        return sd


def load(p):
    c = torch.load(p, map_location='cpu'); return c.get('params_ema') or c.get('params') or c


def kernels(b, gen, dev, n=21):
    s = (0.4 + 2.4 * torch.rand(b, 1, generator=gen, device=dev)); ax = torch.arange(n, device=dev) - n // 2
    g = torch.exp(-ax[None] ** 2 / (2 * s * s)); k = g[:, :, None] * g[:, None]; return k / k.sum((1, 2), keepdim=True)


def main():
    ap = argparse.ArgumentParser()
    for n, d in (('--pth', None), ('--tag', 'q'), ('--hr', '/content/cidis/dataset/thermal/train'), ('--yml', None), ('--out', '/content/qat')):
        ap.add_argument(n, default=d)
    ap.add_argument('--act', type=int, default=16); ap.add_argument('--ends', action='store_true'); ap.add_argument('--iters', type=int, default=8000)
    ap.add_argument('--batch', type=int, default=16); ap.add_argument('--lr', type=float, default=5e-5)
    a = ap.parse_args()
    dev = 'cuda' if torch.cuda.is_available() else 'cpu'
    opt = yaml.safe_load(open(a.yml)); opt.pop('second_order', None); opt['burst']['frames'] = 3
    fs = sorted(f for f in glob.glob(a.hr + '/*') if f.lower().endswith(('png', 'bmp', 'jpg', 'jpeg')))
    hr = [torch.from_numpy(cv2.imread(f, 0)) for f in fs]
    hold, hr = hr[::20], [x for i, x in enumerate(hr) if i % 20]
    print(len(hr), 'train', len(hold), 'held out', tuple(hr[0].shape), flush=True)
    C = 384
    def batch(src, b, gen=None):
        out = []
        for i in torch.randint(len(src), (b,), generator=gen).tolist():
            x = src[i]; H, W = x.shape
            t = int(torch.randint(max(H - C, 0) + 1, (1,), generator=gen)); l = int(torch.randint(max(W - C, 0) + 1, (1,), generator=gen))
            x = x[t:t + C, l:l + C]
            x = F.pad(x[None, None].float(), (0, C - x.shape[1], 0, C - x.shape[0]), mode='reflect')[0]
            if torch.rand(1, generator=gen) < .5: x = x.flip(-1)
            if torch.rand(1, generator=gen) < .5: x = x.transpose(-1, -2)
            out.append(x)
        g = None if gen is None else torch.Generator(dev).manual_seed(int(torch.randint(1 << 30, (1,), generator=gen)))
        x = torch.stack(out).to(dev) / 255
        return synth_burst(x, kernels(b, g, dev), opt, gen=g)[0]
    sd = load(a.pth)
    T = QNet(sd).to(dev).eval(); T.quant = False
    S = QNet(sd, a.act, (0,) if a.ends else (0, 1), a.ends).to(dev).train()
    ema = {k: v.detach().clone() for k, v in S.named_parameters()}
    o = torch.optim.Adam(S.parameters(), a.lr); sch = torch.optim.lr_scheduler.CosineAnnealingLR(o, a.iters, a.lr * 0.02)
    G = torch.Generator().manual_seed(1); val = [batch(hold, 8, G) for _ in range(6)]

    @torch.no_grad()
    def check(it):
        keep = {k: v.detach().clone() for k, v in S.named_parameters()}
        for k, v in S.named_parameters(): v.copy_(ema[k])
        S.eval(); d = torch.cat([((S(x) - T(x)).abs() * 255).flatten() for x in val]).cpu().numpy(); S.train()
        print(f'it {it} vs fp32: mean {d.mean():.3f} p99 {np.percentile(d, 99):.2f} p99.99 {np.percentile(d, 99.99):.2f} max {d.max():.2f} | {time.time() - t0:.0f} s', flush=True)
        torch.save({'params': S.plain(), 'lo': S.lo.cpu(), 'hi': S.hi.cpu(), 'act': a.act, 'split': S.split, 'float': S.fl, 'it': it}, f'{a.out}/{a.tag}.pth')
        for k, v in S.named_parameters(): v.copy_(keep[k])
    t0 = time.time()
    if a.act == 8:                              # ranges first
        with torch.no_grad():
            for _ in range(50): S(batch(hr, a.batch))
    check(0)
    for it in range(1, a.iters + 1):
        x = batch(hr, a.batch)
        with torch.no_grad(): t = T(x)
        if it > a.iters * 0.7: S.observe = False
        d = (S(x) - t).abs()
        loss = d.mean() + 0.1 * d.flatten().topk(d.numel() // 200).values.mean()
        o.zero_grad(set_to_none=True); loss.backward(); o.step(); sch.step()
        with torch.no_grad():
            m = min(0.998, it / (it + 20))
            for k, v in S.named_parameters(): ema[k].mul_(m).add_(v, alpha=1 - m)
        if it % 500 == 0 or it == a.iters: check(it)
    print('DONE', a.tag, flush=True)


if __name__ == '__main__':
    main()
