#!/usr/bin/env python3
"""Quantization-aware fine-tune of a v9 network (colab/qat/train_qat.py's method: int8 weights, the first two layers as
two int8 convs added together, L1 to the fp32 network + its worst 0.5 % of pixels). The inputs are the ones the network
meets inside the app's averaging loop: thermal_v9.rollout on synthetic clips, recorded.

    python scripts/qat_v9.py --pth net_10000.pth --hr <pictures> --out c3_v9_a16.pth [--iters 5000]
"""
import argparse, glob, pathlib, subprocess, sys, time
import cv2, numpy as np, torch, torch.nn.functional as F, yaml
ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT), str(ROOT / 'scripts'), str(ROOT / 'colab/qat')]
from thermal_arch import thermal_v9 as v9          # noqa: E402
from train_qat import QNet, kernels, load          # noqa: E402


class Tap:
    """[QNet] as rollout takes it, keeping the inputs it was given."""
    def __init__(self, q): self.q, self.seen, self.body = q, [], [self.run]
    def run(self, x): self.seen.append(x); return self.q(x) - v9.up_near(x[:, :1])
    def upsampler(self, x): return x


def main():
    p = argparse.ArgumentParser(); p.add_argument('--pth', required=True); p.add_argument('--hr', required=True); p.add_argument('--out', required=True)
    p.add_argument('--iters', type=int, default=5000); p.add_argument('--batch', type=int, default=16); p.add_argument('--crop', type=int, default=256)
    p.add_argument('--keep', type=float, default=0.8); p.add_argument('--lr', type=float, default=5e-5); p.add_argument('--hot', type=int, default=0, help='rest while the GPU is above this many °C'); p.add_argument('--x3', action='store_true', help='for a network trained with --x3'); a = p.parse_args()
    dev = 'cuda' if torch.cuda.is_available() else 'cpu'; torch.manual_seed(0)
    opt = yaml.safe_load(open(ROOT / 'options/10_burst_iirch_x4.yml')); opt.pop('second_order', None)
    if a.x3: opt.update(sensor_noise_c=[0.01, 0.10], sensor_stripe_c=[0.0, 0.03], sensor_map_c=[0.0, 0.02], grey_levels=[20, 250])      # train_v9.py's
    fs = sorted(f for f in glob.glob(a.hr + '/**/*', recursive=True) if f.lower().endswith(('png', 'bmp', 'jpg', 'jpeg')))
    P = 448; im = [y for f in fs for x in [cv2.imread(f, 0)] for y in (x[:P, :P], x[-P:, -P:]) if y.shape == (P, P)]
    data = torch.from_numpy(np.stack(im)); hold, data = data[::24], data[[i for i in range(len(im)) if i // 2 % 12]]; print(len(data), 'pictures,', len(hold), 'held out', flush=True)
    sd = load(a.pth); T = QNet(sd).to(dev).eval(); T.quant = False; tap = Tap(T); S = QNet(sd, 16, (0, 1)).to(dev).train()

    @torch.no_grad()
    def inputs(src, b=16, steps=14, gen=None):
        i = torch.randint(len(src), (b,)); y, x = torch.randint(P - a.crop + 1, (2,)).tolist(); d = src[i, y:y + a.crop, x:x + a.crop].to(dev).float()[:, None] / 255
        if torch.rand(1) < .5: d = d.flip(-1)
        if torch.rand(1) < .5: d = d.transpose(-1, -2)
        tap.seen = []; v9.rollout(tap, v9.synth_clip(d, kernels(b, None, dev), opt, steps), keep=a.keep, burn=99)
        return torch.cat(tap.seen).cpu()
    val = torch.cat([inputs(hold)[::7] for _ in range(4)]); pool = [inputs(data) for _ in range(24)]
    ema = {k: v.detach().clone() for k, v in S.named_parameters()}; o = torch.optim.Adam(S.parameters(), a.lr); sch = torch.optim.lr_scheduler.CosineAnnealingLR(o, a.iters, a.lr * .02); t0 = time.time()

    @torch.no_grad()
    def check(it):
        keep = {k: v.detach().clone() for k, v in S.named_parameters()}
        for k, v in S.named_parameters(): v.copy_(ema[k])
        d = torch.cat([((S(x.to(dev)) - T(x.to(dev))).abs() * 255).flatten().cpu() for x in val.split(16)]).numpy()
        print(f'it {it} vs fp32: mean {d.mean():.3f} p99 {np.percentile(d, 99):.2f} p99.99 {np.percentile(d, 99.99):.2f} max {d.max():.2f} | {time.time() - t0:.0f} s', flush=True)
        torch.save({'params': S.plain(), 'act': 16, 'split': S.split, 'float': S.fl, 'it': it}, a.out)
        for k, v in S.named_parameters(): v.copy_(keep[k])
    check(0)
    for it in range(1, a.iters + 1):
        while a.hot and it % 5 == 0 and int(subprocess.run(['nvidia-smi', '--query-gpu=temperature.gpu', '--format=csv,noheader'], capture_output=True, text=True).stdout or 0) > a.hot: time.sleep(2)
        if it % 10 == 0: pool[(it // 10) % len(pool)] = inputs(data)
        q = pool[int(torch.randint(len(pool), (1,)))]; x = q[torch.randint(len(q), (a.batch,))].to(dev)
        with torch.no_grad(): t = T(x)
        d = (S(x) - t).abs(); loss = d.mean() + 0.1 * d.flatten().topk(d.numel() // 200).values.mean()
        o.zero_grad(set_to_none=True); loss.backward(); o.step(); sch.step()
        with torch.no_grad():
            m = min(.998, it / (it + 20))
            for k, v in S.named_parameters(): ema[k].mul_(m).add_(v, alpha=1 - m)
        if it % 200 == 0 or it == a.iters: check(it)
    print('DONE', flush=True)


if __name__ == '__main__': main()
