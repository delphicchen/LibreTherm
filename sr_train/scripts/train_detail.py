#!/usr/bin/env python3
"""
A second output for a v9 network that draws the detail DDE adds (PLAN_V9.md, 2027-01-01).

    python scripts/train_detail.py --init c3_v9r.pth --hr /content/hr --val cidis/dataset/thermal/val --out runs/dh
    ... --joint laplace       the whole network learns, both outputs (what is lost by leaving it alone?)

The network stays as it is: every picture of the app's loop is made without gradients, and heads of three sizes learn from
what its last layer gets, each against both targets of thermal_arch.detail, all at once. The clips, lens and noise are
train_v9.py's. Writes heads_<iter>.pth (or net_<iter>.pth), last.pt for --resume and log.txt.
"""
import pathlib, sys
ROOT = pathlib.Path(__file__).resolve().parents[1]
JOINT = sys.argv.pop(sys.argv.index('--joint') + 1) if '--joint' in sys.argv else ''
if JOINT: sys.argv.remove('--joint')
if '--optics' not in sys.argv: sys.argv += ['--optics', '0.5']
src = (ROOT / 'scripts/train_v9.py').read_text()                                   # its arguments, data, blurs and noise
exec(compile(src[:src.index('init = load(a.init)')], 'train_v9.py', 'exec'))
exec(compile(src[src.index('files = sorted('):src.index('# fixed clips to judge by')], 'train_v9.py', 'exec'))
from thermal_arch import detail as dt                                              # noqa: E402
nn, F = torch.nn, torch.nn.functional

sd = load(a.init); shp = shape_of(sd); assert shp['num_in_ch'] == v9.IN, 'a v9 network, please'
C = shp['num_feat']
net = SRVGGBurst(**shp); net.load_state_dict(sd); net.to(dev)
if not JOINT: net.eval().requires_grad_(False)
feat = []; net.body[-1].register_forward_hook(lambda m, i, o: feat.append(i[0]))      # what the last layer gets, every step


def head(kind):
    c = lambda i, o: nn.Conv2d(i, o, 3, 1, 1)                                       # noqa: E731
    m = {'one': lambda: [c(C, 16)], 'two': lambda: [c(C, C // 2), nn.PReLU(C // 2), c(C // 2, 16)],
         'three': lambda: [c(C, C), nn.PReLU(C), c(C, C // 2), nn.PReLU(C // 2), c(C // 2, 16)]}[kind]()
    nn.init.zeros_(m[-1].weight); nn.init.zeros_(m[-1].bias)
    return nn.Sequential(*m, nn.PixelShuffle(4))


names = [f'one-{JOINT}'] if JOINT else [f'{k}-{t}' for t in dt.TARGETS for k in ('one', 'two', 'three')]
heads = nn.ModuleDict({n: head(n.split('-')[0]) for n in names}).to(dev)
ema = copy.deepcopy(heads).eval(); ema_net = copy.deepcopy(net).eval() if JOINT else net
if JOINT: ema_net.body[-1]._forward_hooks.clear(); ema_net.body[-1].register_forward_hook(lambda m, i, o: feat.append(i[0]))
groups = [dict(params=heads.parameters(), lr=5e-4)] + ([dict(params=net.parameters(), lr=a.lr)] if JOINT else [])
opti = torch.optim.Adam(groups, betas=(0.9, 0.99))
sched = torch.optim.lr_scheduler.LambdaLR(opti, lambda i: min((i + 1) / 200, 1) * (0.01 + 0.99 * 0.5 * (1 + np.cos(np.pi * min(i / a.iters, 1)))))
scaler = torch.amp.GradScaler('cuda', enabled=amp == torch.float16); first = 0
if a.resume and (out / 'last.pt').exists():
    s = torch.load(out / 'last.pt', map_location=dev, weights_only=False)
    heads.load_state_dict(s['heads']); ema.load_state_dict(s['ema']); net.load_state_dict(s['net']); ema_net.load_state_dict(s['ema_net'])
    opti.load_state_dict(s['opt']); sched.load_state_dict(s['sched']); scaler.load_state_dict(s['scaler']); first = s['iter']

# fixed clips from pictures never trained on
vf = sorted(glob.glob(a.val + '/*')); vf = vf[::max(1, len(vf) // 16)][:16 if dev.type == 'cuda' else 2]
ims = torch.stack([torch.from_numpy(cv2.imread(f, 0)[:320, :320])[None].float() / 255 for f in vf]).to(dev); val = []
with torch.no_grad():
    for g, (reg, span) in enumerate((('still', [1.5, 4.]), ('hand', [1.5, 4.]), ('hand', [4., 12.]), ('pan', [1.5, 12.]), ('lens', [1.5, 12.]))):
        gen = torch.Generator(dev).manual_seed(177 + g); kg = torch.Generator('cpu').manual_seed(5)
        o = copy.deepcopy(opt); o['sensor_span_c'] = span; o['sensor_prob'] = 1.; o['burst']['iir_prob'] = 1.; o['burst']['iir_strength'] = [.85, .86]
        for c in range(0, len(ims), 4):
            q = ims[c:c + 4]; i = torch.randint(0, len(K1), (len(q),), generator=kg); k1 = K1[i]
            if reg == 'lens': q, k1 = wide_optics(q, k1, 1., a.half, gen, 2., 4.5)
            val.append((f'{reg} {span[0]:g}-{span[1]:g}', v9.synth_clip(q, k1, o, 18, gen, K2[i], regime=reg if reg != 'lens' else 'hand')))
band = lambda x: gauss(x, torch.full((len(x),), 1., device=x.device)) - gauss(x, torch.full((len(x),), 5., device=x.device))      # noqa: E731


@torch.no_grad()
def judge():
    """Against the true scene with its true detail: PSNR, how much of that detail is there (regression on it), false texture
    on smooth parts in grey levels, flicker (change from frame to frame beyond the scene's own, levels)."""
    T = {}
    for reg, clip in val:
        feat.clear(); y, _ = v9.rollout(ema_net, clip, keep=a.keep, burn=99, amp=amp); B = 6; f = feat[B:]
        y = y[:, B:]; gt = clip['gt'][:, B:]; b, S = y.shape[:2]; flat = lambda z: z.reshape(b * S, 1, *z.shape[2:])              # noqa: E731
        act = gauss(band(flat(gt)).abs(), torch.full((b * S,), 4., device=dev)); calm = act < torch.quantile(act.flatten(1)[:, ::16], .4, dim=1)[:, None, None, None]
        e = slice(24, -24); res = {'none': ('both', torch.zeros_like(y)), 'app 2.30': ('both', dt.app_dde(y, clip, B))}
        for n in names:
            with torch.autocast(dev.type, dtype=amp or torch.float16, enabled=amp is not None): h = torch.stack([ema[n](z)[:, 0] for z in f], 1)
            res[n] = (n.split('-')[1], dt.carried(h.float(), clip, B))
        for t, fn in dt.TARGETS.items():
            true = fn(flat(gt)); want = flat(gt) + true; bt = band(true)[..., e, e]
            for n, (on, h) in res.items():
                if on not in ('both', t): continue
                z = flat((y + h).clamp(0, 1)); err = z - want; be = band(err)
                ps = -10 * torch.log10((err[..., e, e] ** 2).mean((1, 2, 3)))
                share = (band(flat(h))[..., e, e] * bt).sum((1, 2, 3)) / (bt * bt).sum((1, 2, 3)).clamp_min(1e-9)
                fk = torch.stack([(be[j][calm[j]] ** 2).mean().sqrt() * 255 for j in range(b * S)])
                d = err.reshape(b, S, *err.shape[2:]); fl = (d[:, 1:] - d[:, :-1])[..., e, e].abs().mean() * 255
                T.setdefault(t, {}).setdefault(n, {}).setdefault(reg, []).append(torch.stack([ps.mean(), share.mean(), fk.mean(), fl]))
    for t in T:
        say(f'  -- truth: {t}: PSNR / share of the true detail / false texture / flicker'); say(' ' * 16 + ''.join(f'{k:>26s}' for k in dict.fromkeys(r for r, _ in val)))
        for n in T[t]: say(f'  {n:14s}' + ''.join('%26s' % ('%.2f %.2f %.2f %.2f' % tuple(torch.stack(v).mean(0).tolist())) for v in T[t][n].values()))


par = lambda m: sum(p.numel() for p in m.parameters())      # noqa: E731
say(json.dumps(dict(vars(a), joint=JOINT, shape=shp, crops=len(files), gpu=torch.cuda.get_device_name(0) if dev.type == 'cuda' else 'cpu', amp=str(amp),
                    weights={'net': par(net), **{n: par(h) for n, h in heads.items()}})))
if not first: judge()
t0 = time.time(); run = {n: 0. for n in names + ['net']}
for it in range(first, a.iters):
    hr, k1, k2 = batch(a.batch, a.crop); S = a.grad; burn = 0 if random.random() < 0.25 else random.randint(1, a.burn)
    with torch.no_grad():
        clip = v9.synth_clip(hr, k1, opt, burn + S, kernel2=k2)
        true = {t: fn(clip['gt'][:, burn:].flatten(0, 1)[:, None]) for t, fn in dt.TARGETS.items()}
    feat.clear(); b = slice(12, -12); loss = 0.
    if JOINT:
        y, _, own = v9.rollout(net, clip, keep=a.keep, burn=burn, amp=amp, singles=True); cut = lambda z: z[:, burn:, b, b].flatten(0, 1)[:, None]      # noqa: E731
        loss = loss_fn(cut(y), cut(clip['gt'])) + a.single * loss_fn(cut(own), cut(clip['gt'])); run['net'] += loss.item()
    else:
        with torch.no_grad(): v9.rollout(net, clip, keep=a.keep, burn=99, amp=amp)
    f = torch.stack(feat[burn:], 1).flatten(0, 1)
    for n in names:
        with torch.autocast(dev.type, dtype=amp or torch.float16, enabled=amp is not None): h = heads[n](f)
        l = loss_fn(h.float()[..., b, b], true[n.split('-')[1]][..., b, b]); loss = loss + l; run[n] += l.item()
    opti.zero_grad(set_to_none=True); scaler.scale(loss).backward(); scaler.unscale_(opti)
    torch.nn.utils.clip_grad_norm_([p for g in opti.param_groups for p in g['params']], 1.0 if JOINT else 5.0)
    scaler.step(opti); scaler.update(); sched.step()
    with torch.no_grad():
        for m, e in ((heads, ema),) + (((net, ema_net),) if JOINT else ()):
            for q, p_ in zip(e.parameters(), m.parameters()): q.lerp_(p_, 0.005)
    if (it + 1) % 100 == 0 or it - first < 2:
        n = 100 if (it + 1) % 100 == 0 else it - first + 1; per = (time.time() - t0) / (it + 1 - first)
        say(f'iter {it + 1} loss ' + ' '.join(f'{k}={v / n:.5f}' for k, v in run.items() if v) + f' {per:.3f} s/it eta {(a.iters - it - 1) * per / 60:.0f} min')
        if n == 100: run = dict.fromkeys(run, 0.)
    if (it + 1) % a.eval == 0 or it + 1 == a.iters:
        cpu = lambda m: {k: v.cpu() for k, v in m.state_dict().items()}      # noqa: E731
        torch.save({'heads': cpu(ema), 'params': cpu(ema_net), 'keep': a.keep}, out / f'net_{it + 1}.pth')
        torch.save(dict(heads=heads.state_dict(), ema=ema.state_dict(), net=net.state_dict(), ema_net=ema_net.state_dict(), opt=opti.state_dict(), sched=sched.state_dict(), scaler=scaler.state_dict(), iter=it + 1), out / 'last.tmp')
        os.replace(out / 'last.tmp', out / 'last.pt'); say(f'eval {it + 1}'); judge()
say('TRAIN DONE')
