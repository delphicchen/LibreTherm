#!/usr/bin/env python3
"""
v9 training (sr_train/PLAN_V9.md), plain PyTorch: clips from thermal_arch.thermal_v9.synth_clip, the
app's averaging loop (`rollout`) around the network, truncated backpropagation through time.

    python scripts/train_v9.py --hr datasets/thermal_hr --val cidis/dataset/thermal/val \
        --init v8c_c3_20000_folded.pth --out runs/v9_c3 --iters 10000

--init: a folded v8c (its first conv is widened with zeros, so step 0 is the app's 2.25 picture), or a folded v9
to go on from. --defocus 0.3: that share of the crops is a scene out of focus (PLAN_V9.md, 12-28).
--optics 0.5: that share is seen through a lens as blurred as the real one (12-29).
Writes net_<iter>.pth (EMA, folded: SRVGGBurst with 25 inputs), last.pt (for --resume) and log.txt;
every --eval iterations PSNR against the start on fixed clips from --val (never trained on).
"""
import argparse, copy, glob, json, os, pathlib, random, sys, time

import cv2, numpy as np, torch, yaml

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT), str(ROOT / 'scripts')]
from thermal_arch import thermal_v9 as v9                                          # noqa: E402
from thermal_arch.thermal_v5 import fold_state_dict, unfold_state_dict             # noqa: E402
from thermal_arch.thermal_v6 import RepSRVGGBurst, SRVGGBurst                      # noqa: E402

p = argparse.ArgumentParser()
p.add_argument('--hr', required=True); p.add_argument('--val', required=True); p.add_argument('--init', required=True)
p.add_argument('--out', required=True); p.add_argument('--opt', default=str(ROOT / 'options/10_burst_iirch_x4.yml'))
p.add_argument('--iters', type=int, default=10000); p.add_argument('--batch', type=int, default=8)
p.add_argument('--crop', type=int, default=256); p.add_argument('--grad', type=int, default=6, help='steps with gradients')
p.add_argument('--burn', type=int, default=12, help='up to this many steps before them')
p.add_argument('--keep', type=float, default=0.8); p.add_argument('--lr', type=float, default=5e-5); p.add_argument('--single', type=float, default=0.3, help="weight of the loss on the network's own pictures")
p.add_argument('--defocus', type=float, default=0., help='share of the crops seen out of focus (soft_scene)')
p.add_argument('--optics', type=float, default=0., help='share of the crops seen through a real lens (wide_optics)')
p.add_argument('--half', type=float, default=0.45, help='how much of a lens blur is left in the target of --optics')
p.add_argument('--x3', action='store_true', help='the Thermal Master X3: its own 8-bit picture in 20-250 grey steps, a quiet sensor')
p.add_argument('--x3sharp', action='store_true', help="with --x3: the camera's own sharpening too (camera_sharpen)")
p.add_argument('--eval', type=int, default=500); p.add_argument('--max-crops', type=int, default=9000)
p.add_argument('--resume', action='store_true'); p.add_argument('--threads', type=int, default=0)
a = p.parse_args()
if a.threads: torch.set_num_threads(a.threads)
dev = torch.device('cuda' if torch.cuda.is_available() else 'cpu')
amp = None if dev.type == 'cpu' else (torch.bfloat16 if torch.cuda.is_bf16_supported(including_emulation=False) else torch.float16)
out = pathlib.Path(a.out); out.mkdir(parents=True, exist_ok=True)
opt = yaml.safe_load(open(a.opt))
if a.x3: opt.update(sensor_noise_c=[0.01, 0.10], sensor_stripe_c=[0.0, 0.03], sensor_map_c=[0.0, 0.02], grey_levels=[20, 250])
SHARP = dict(radius=[0.6, 1.1], flat=[0.2, 0.7], gain=[1.0, 2.5], act=[0.01, 0.04])      # v9.camera_sharpen, scripts/x3_like.py
if a.x3sharp:                                 # and its real noise is a third of what the second-order degradation makes
    opt.update(camera_sharp=SHARP); opt['second_order'] = {**opt['second_order'], 'prob': 0.25}
torch.manual_seed(0); random.seed(0); np.random.seed(0)


def say(*s):
    s = ' '.join(map(str, s)); print(s, flush=True)
    with open(out / 'log.txt', 'a') as f: f.write(s + '\n')


def shape_of(sd):
    convs = sorted(int(k.split('.')[1]) for k in sd if k.endswith('.weight') and sd[k].dim() == 4)
    w = sd['body.0.weight']; return dict(num_in_ch=w.shape[1], num_out_ch=1, num_feat=w.shape[0], num_conv=len(convs) - 2)


SOB = torch.tensor([[1., 0., -1.], [2., 0., -2.], [1., 0., -1.]]) / 8


def loss_fn(y, gt):
    """thermal_degradation.L1FFTLoss (fft 1.0, grad 0.5), which needs basicsr: L1 + L1 of the spectra + ½ L1 of the gradients."""
    k = torch.stack([SOB, SOB.t()])[:, None].to(y); f = lambda z: torch.view_as_real(torch.fft.rfft2(z, norm='ortho'))     # noqa: E731
    l1 = torch.nn.functional.l1_loss; c = lambda z: torch.nn.functional.conv2d(z, k)     # noqa: E731
    return l1(y, gt) + l1(f(y), f(gt)) + 0.5 * l1(c(y), c(gt))


def load(path):
    sd = torch.load(path, map_location='cpu', weights_only=True)
    for k in ('params_ema', 'params'):
        if k in sd: return sd[k]
    return sd


init = load(a.init); shp = shape_of(init); again = shp['num_in_ch'] == v9.IN      # again: from a v9
net = RepSRVGGBurst(**{**shp, 'num_in_ch': v9.IN}); net.load_state_dict(unfold_state_dict(init if again else v9.widen(init))); net.to(dev)
ema = copy.deepcopy(net).eval()
start = SRVGGBurst(**shp); start.load_state_dict(init); start.to(dev).eval()
opti = torch.optim.Adam(net.parameters(), lr=a.lr, betas=(0.9, 0.99))
sched = torch.optim.lr_scheduler.LambdaLR(opti, lambda i: min((i + 1) / 200, 1) * (0.01 + 0.99 * 0.5 * (1 + np.cos(np.pi * min(i / a.iters, 1)))))
scaler = torch.amp.GradScaler('cuda', enabled=amp == torch.float16)
first = 0
if a.resume and (out / 'last.pt').exists():
    s = torch.load(out / 'last.pt', map_location=dev, weights_only=False)
    net.load_state_dict(s['net']); ema.load_state_dict(s['ema']); opti.load_state_dict(s['opt']); sched.load_state_dict(s['sched']); scaler.load_state_dict(s['scaler']); first = s['iter']

files = sorted(glob.glob(a.hr + '/**/*.png', recursive=True)); random.shuffle(files); files = files[:a.max_crops]
data = [cv2.imread(f, 0)[:480, :480] for f in files]; side = min(min(d.shape) for d in data)      # 480; 448 with CIDIS
def part(d): y, x = (random.randint(0, n - side) if n > side else 0 for n in d.shape); return d[y:y + side, x:x + side]
data = torch.from_numpy(np.stack([part(d) for d in data]))
if dev.type == 'cuda' and data.numel() < 0.35 * torch.cuda.get_device_properties(0).total_memory: data = data.to(dev)
t = opt['datasets']['train']


def kernels(n, s):
    """basicsr's random_mixed_kernels for the yml's list: Gaussian, generalised (exp(-q^β/2)) and plateau (1/(1+q^β)), round or stretched."""
    q = {k[:-len(s)] if s else k: v for k, v in t.items() if (k.endswith('2') if s else not k.endswith('2'))}
    size, r = q['blur_kernel_size'], np.random.uniform
    g = np.arange(size) - size // 2; X, Y = np.meshgrid(g, g); out = []
    for _ in range(n):
        kind = np.random.choice(q['kernel_list'], p=np.array(q['kernel_prob']) / sum(q['kernel_prob']))
        sx = r(*q['blur_sigma']); sy, th = (sx, 0) if 'aniso' not in kind else (r(*q['blur_sigma']), r(-np.pi, np.pi))
        u, v = X * np.cos(th) + Y * np.sin(th), -X * np.sin(th) + Y * np.cos(th); d = (u / sx) ** 2 + (v / sy) ** 2
        lo, hi = q['betap_range' if 'plateau' in kind else 'betag_range']; be = r(lo, 1) if r() < 0.5 else r(1, hi)
        k = 1 / (d ** be + 1) if 'plateau' in kind else np.exp(-0.5 * (d ** be if 'generalized' in kind else d))
        out.append(k / k.sum())
    return torch.from_numpy(np.stack(out)).float().to(dev)


K1, K2 = kernels(2000 if dev.type == 'cuda' else 60, ''), kernels(2000 if dev.type == 'cuda' else 60, '2')


def gauss(x, sigma):
    """x (b, 1, H, W), one Gaussian per sample, separable."""
    r = int(3 * float(sigma.max())) + 1; g = torch.arange(-r, r + 1, device=x.device, dtype=torch.float32)
    k = torch.exp(-0.5 * (g[None] / sigma[:, None]) ** 2); k = k / k.sum(1, keepdim=True); q = x.transpose(0, 1)
    q = torch.nn.functional.conv2d(torch.nn.functional.pad(q, (r, r, 0, 0), mode='reflect'), k[:, None, None, :], groups=len(x))
    return torch.nn.functional.conv2d(torch.nn.functional.pad(q, (0, 0, r, r), mode='reflect'), k[:, None, :, None], groups=len(x)).transpose(0, 1)


def soft_scene(d, prob, gen=None):
    """Something close to the lens is out of focus: edges of sigma 2-12 HR px, where the optics blur of the training is at
    most 1.5. The blurred scene is itself the target: a wide edge stays an even ramp (v9 drew steps into the edges of a
    hand, 12 % of them). In half of these crops a warm smooth shape (a hand) lies on the dimmed scene. Contrast is kept."""
    n, dv = len(d), d.device; u = lambda lo, hi: lo + (hi - lo) * torch.rand(n, device=dv, generator=gen)     # noqa: E731
    v = lambda z: z[:, None, None, None]     # noqa: E731
    on, blob = u(0, 1) < prob, u(0, 1) < 0.5
    if not on.any(): return d
    m = gauss(torch.randn(d.shape, device=dv, generator=gen), u(12, 40)); m = (m / m.flatten(1).std(1).view(n, 1, 1, 1) > v(u(-0.3, 0.8))).float()
    s = torch.where(v(blob), v(u(0.0, 0.4)) + 0.2 * d + m * (v(u(0.3, 0.6)) - 0.1 * d), d)
    s = gauss(s, torch.exp(u(np.log(2.0), np.log(12.0)))); lo, hi = s.flatten(1).amin(1), s.flatten(1).amax(1)
    a0, a1 = d.flatten(1).amin(1), d.flatten(1).amax(1); g = ((a1 - a0) / (hi - lo).clamp_min(1e-3)).clamp(1, 4)
    return torch.where(v(on), (v(a0) + (s - v(lo)) * v(g)).clamp(0, 1), d)


PAD = 12      # wide_optics' blur reaches this far, so every kernel is 25 x 25


def left(s, half):
    """The blur the network may leave of a lens blur s (sigma, HR px): [half] of it up to 3, all of it from 8 on."""
    return s * (half + (1 - half) * ((s - 3) / 5).clamp(0, 1))


def wide_optics(d, k, prob, half, gen=None, lo=1.5, hi=12.0):
    """The lens as measured (PLAN_V9.md, 12-29): the MAG160's sharpest edges are sigma 2-2.5 HR px, a hand near it 3.5 or more,
    where the training's optics end at 1.5. The scene gets sigma [lo, hi]; the target keeps [left] of it, so a wide edge is
    made narrower but stays one even ramp. Returns the target and, padded, the kernels that take it to what the lens shows."""
    n, dv = len(d), d.device; u = lambda a, b: a + (b - a) * torch.rand(n, device=dv, generator=gen)     # noqa: E731
    v = lambda z: z[:, None, None, None]     # noqa: E731
    k = torch.nn.functional.pad(k, (PAD - k.shape[-1] // 2,) * 4)
    on, blob = u(0, 1) < prob, u(0, 1) < 0.5
    if not on.any(): return d, k
    m = gauss(torch.randn(d.shape, device=dv, generator=gen), u(12, 40)); m = (m / m.flatten(1).std(1).view(n, 1, 1, 1) > v(u(-0.3, 0.8))).float()
    s = torch.where(v(blob), v(u(0.0, 0.4)) + 0.2 * d + m * (v(u(0.3, 0.6)) - 0.1 * d), d)
    sig = torch.exp(u(np.log(lo), np.log(hi))); t = left(sig, half); e = (sig ** 2 - t ** 2).clamp_min(1e-4).sqrt()
    g = torch.arange(-PAD, PAD + 1, device=dv, dtype=torch.float32); g = torch.exp(-0.5 * (g[None] / e[:, None].clamp_min(0.05)) ** 2); g = g / g.sum(1, keepdim=True)
    s = gauss(s, t); a0, a1 = d.flatten(1).amin(1), d.flatten(1).amax(1); b0, b1 = s.flatten(1).amin(1), s.flatten(1).amax(1)
    c = ((a1 - a0) / (b1 - b0).clamp_min(1e-3)).clamp(1, 4)
    return torch.where(v(on), (v(a0) + (s - v(b0)) * v(c)).clamp(0, 1), d), torch.where(on[:, None, None], g[:, :, None] * g[:, None, :], k)


def batch(n, crop):
    i = torch.randint(0, len(data), (n,)); y, x = torch.randint(0, side - crop + 1, (2,)).tolist()
    d = data[i.to(data.device), y:y + crop, x:x + crop].to(dev).float()[:, None] / 255
    if random.random() < 0.5: d = d.flip(-1)
    if a.defocus > 0: d = soft_scene(d, a.defocus)
    k = K1[torch.randint(0, len(K1), (n,))]
    if a.optics > 0: d, k = wide_optics(d, k, a.optics, a.half)
    return d, k, K2[torch.randint(0, len(K2), (n,))]


# fixed clips to judge by: the app's present picture (v8c, keep 0.9) against the network in training
vf = sorted(glob.glob(a.val + '/*')); vf = vf[::max(1, len(vf) // 24)][:24]
val = []
for g, reg in enumerate(('still', 'hand', 'pan', 'object') + (('lens', 'far') if a.optics > 0 else ('soft',))):      # hand-held: soft = out of focus, lens / far = wide_optics
    gen = torch.Generator(dev).manual_seed(77 + g); ims = []
    for f in vf[:: 1 if dev.type == 'cuda' else 12]:
        im = cv2.imread(f, 0)[:320, :320]; ims.append(torch.from_numpy(im)[None].float() / 255)
    o = copy.deepcopy(opt); o['sensor_span_c'] = [1.5, 12.0]; o['sensor_prob'] = 1.0; o['burst']['iir_prob'] = 1.0; o['burst']['iir_strength'] = [0.85, 0.86]
    if reg == 'pan': pass
    ims = torch.stack(ims).to(dev); k = torch.Generator('cpu').manual_seed(5)
    with torch.no_grad():
        for c in range(0, len(ims), 8):
            i = torch.randint(0, len(K1), (len(ims[c:c + 8]),), generator=k)
            q, k1 = ims[c:c + 8], K1[i]
            if reg == 'soft': q = soft_scene(q, 1.0, gen)
            if reg in ('lens', 'far'): q, k1 = wide_optics(q, k1, 1.0, a.half, gen, *((2.0, 4.5) if reg == 'lens' else (4.5, 12.0)))
            val.append((reg, v9.synth_clip(q, k1, o, 24, gen, K2[i], regime=reg if reg in ('still', 'hand', 'pan', 'object') else 'hand')))


@torch.no_grad()
def judge(m, state_in, keep):
    r = {}
    for reg, clip in val:
        y, _ = v9.rollout(m, clip, keep=keep, burn=99, state_in=state_in, amp=amp)
        e = ((y - clip['gt'])[..., 24:-24, 24:-24] ** 2).mean((2, 3)); q = -10 * torch.log10(e)
        dy = lambda z: torch.cat([(z[..., 1:, :] - z[..., :-1, :])[..., 24:-24, 24:-24].abs().flatten(2), (z[..., 1:] - z[..., :-1])[..., 24:-24, 24:-24].abs().flatten(2)], 2).mean(2)   # noqa: E731
        r.setdefault(reg, []).append(torch.stack([q[:, 0], q[:, 3:6].mean(1), q[:, 12:].mean(1), (dy(y) / dy(clip['gt']))[:, 12:].mean(1)], 1))
    return {k: torch.cat(v).mean(0).tolist() for k, v in r.items()}


show = lambda d: '  '.join(f"{k} {v[0]:.2f}/{v[1]:.2f}/{v[2]:.2f} s{v[3]:.3f}" for k, v in d.items())      # noqa: E731
say(json.dumps(dict(vars(a), shape=shp, crops=len(files), gpu=torch.cuda.get_device_name(0) if dev.type == 'cuda' else 'cpu', amp=str(amp))))
say('PSNR of frame 1 / 4-6 / 13-24, sharpness'); 
if not again: say('one picture', show(judge(start, False, 0.0))); say('app 2.25  ', show(judge(start, False, 0.9)))
base = judge(ema, True, a.keep); say(f'start k{a.keep}', show(base))
t0 = time.time(); run = 0.
for it in range(first, a.iters):
    hr, k1, k2 = batch(a.batch, a.crop)
    burn = 0 if random.random() < 0.25 else random.randint(1, a.burn)
    with torch.no_grad(): clip = v9.synth_clip(hr, k1, opt, burn + a.grad, kernel2=k2)
    y, _, own = v9.rollout(net, clip, keep=a.keep, burn=burn, amp=amp, singles=True)
    b = slice(12, -12); cut = lambda z: z[:, burn:, b, b].flatten(0, 1)[:, None]       # noqa: E731
    loss = loss_fn(cut(y), cut(clip['gt'])) + a.single * loss_fn(cut(own), cut(clip['gt']))
    opti.zero_grad(set_to_none=True); scaler.scale(loss).backward(); scaler.unscale_(opti)
    gn = torch.nn.utils.clip_grad_norm_(net.parameters(), 1.0)
    scaler.step(opti); scaler.update(); sched.step()
    with torch.no_grad():
        for e, q in zip(ema.parameters(), net.parameters()): e.lerp_(q, 0.002)
    run += loss.item()
    if (it + 1) % 100 == 0 or it - first < 2:
        n = 100 if (it + 1) % 100 == 0 else it - first + 1
        say(f'iter {it + 1} loss {run / n:.5f} grad {float(gn):.3f} {(time.time() - t0) / (it + 1 - first):.3f} s/it eta {(a.iters - it - 1) * (time.time() - t0) / (it + 1 - first) / 60:.0f} min')
        if n == 100: run = 0.
    if (it + 1) % a.eval == 0 or it + 1 == a.iters:
        sd = {k: v.cpu() for k, v in fold_state_dict(ema.state_dict()).items()}
        torch.save({'params': sd, 'keep': a.keep}, out / f'net_{it + 1}.pth')
        torch.save(dict(net=net.state_dict(), ema=ema.state_dict(), opt=opti.state_dict(), sched=sched.state_dict(), scaler=scaler.state_dict(), iter=it + 1), out / 'last.tmp')
        os.replace(out / 'last.tmp', out / 'last.pt')
        now = judge(ema, True, a.keep); say(f'eval {it + 1}', show(now))
        if np.mean([now[k][2] - base[k][2] for k in now]) < -0.5: say('DIVERGED: worse than the start by over 0.5 dB, stopped'); sys.exit(3)
say('TRAIN DONE')
