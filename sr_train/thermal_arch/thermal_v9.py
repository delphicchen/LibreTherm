"""
v9 (sr_train/PLAN_V9.md): v8c that also sees the app's average of its own earlier pictures.

The app (2.25, android2/app/src/main/cpp/sr_accum.h) already averages the network's ×4 pictures
over time: the average S, moved onto the new frame by the camera's movement, is mixed with the
new picture R as  y = W·S + (1 − W)·R,  W = min(keep, 1 − 1/n) where the change test lets it. The
network never saw S, so all it can do is draw every frame anew and leave the rest to the mean.
Here it gets S as input: 16 planes (S minus the nearest-neighbour skip, pixel-unshuffled ×4, zero
where the average does not fit) and one with 1 − 1/n, how much of a history there is. The first
conv's new weights start at zero, so the start is the app's present picture exactly; training runs
the whole loop — average, change test, limit to the 5×5 — on synthetic clips and backpropagates
through time.

`synth_clip` is `thermal_v6.synth_burst` for a clip with the truth of every frame; the scene is
mirrored beyond the crop, so any pan stays inside it. `rollout` is the app's loop in torch.
"""
import math

import torch
from torch.nn import functional as F

from thermal_arch.thermal_v6 import (_blur, _down4, _logu, _rand, _randn, _second_order, _uni)

RAWS = 3                       # raw frames, newest first (v8c c3)
IN_V8C = 3 * RAWS - 1          # IIR frame, raws, shift planes
IN = IN_V8C + 16 + 1


def widen(sd: dict, cin: int = IN) -> dict:
    """A v8c state dict (plain or re-parameterised) with a first conv for [cin] inputs, the new at zero."""
    out = {k: v.clone() for k, v in sd.items()}
    for k in ('body.0.weight', 'body.0.conv3.weight', 'body.0.conv1.weight'):
        if k in out:
            w = out[k]
            out[k] = torch.cat([w, w.new_zeros(w.shape[0], cin - w.shape[1], *w.shape[2:])], 1)
    return out


def body(net, x):
    """The network without its skip: what it adds to the nearest-neighbour picture, b×1×4h×4w."""
    for layer in net.body:
        x = layer(x)
    return net.upsampler(x)


def up_near(x):
    return F.interpolate(x, scale_factor=4, mode='nearest')


def shift_int(x, m, fill):
    """x (b, h, w) at p + m, m (b, 2) whole pixels (x, y); [fill] where that is outside."""
    b, h, w = x.shape
    ys = torch.arange(h, device=x.device)[None] + m[:, 1:2]
    xs = torch.arange(w, device=x.device)[None] + m[:, 0:1]
    ok = ((ys >= 0) & (ys < h))[:, :, None] & ((xs >= 0) & (xs < w))[:, None]
    i = torch.arange(b, device=x.device)[:, None, None]
    return torch.where(ok, x[i, ys.clamp(0, h - 1)[:, :, None], xs.clamp(0, w - 1)[:, None]], fill)


def cubic_warp(x, px, py):
    """x (b, 1, H, W) at the pixel places px, py (b, H, W), Catmull-Rom as srmotion::movedRow, edge
    pixels repeated; and where the place is inside."""
    b, _, H, W = x.shape
    fx0, fy0 = torch.floor(px), torch.floor(py)
    fx, fy = px - fx0, py - fy0
    ix, iy = fx0.long(), fy0.long()

    def wt(f):
        return (((-0.5 * f + 1.0) * f - 0.5) * f, (1.5 * f - 2.5) * f * f + 1.0,
                ((-1.5 * f + 2.0) * f + 0.5) * f, (0.5 * f - 0.5) * f * f)
    wx, wy = wt(fx), wt(fy)
    flat = x.reshape(b, H * W)
    out = 0
    for j in range(4):
        yy = (iy + j - 1).clamp(0, H - 1) * W
        row = 0
        for i in range(4):
            row = row + wx[i] * flat.gather(1, (yy + (ix + i - 1).clamp(0, W - 1)).reshape(b, -1)).reshape(b, H, W)
        out = out + wy[j] * row
    inside = (px >= 0) & (px <= W - 1) & (py >= 0) & (py <= H - 1)
    return out[:, None], inside[:, None]


def camera_sharpen(x, so, gen, dev):
    """What a Thermal Master X3 does to its picture before it sends it (measured on issue #104's recording, PLAN_V9.md 12-30):
    flat parts smoothed, detail beside edges amplified, so edges come 1 to 2 pixels wide with a dip along them and the noise
    there is about four times that of the flat parts. x (b, L, h, w); so: ranges of radius, flat, gain, act."""
    b, L, h, w = x.shape
    v = lambda r: _uni(b, r, gen, dev)[:, None, None, None]                          # noqa: E731
    s = _uni(b, so['radius'], gen, dev)
    g = torch.arange(-4, 5, device=dev, dtype=torch.float32)
    k = torch.exp(-0.5 * (g[None] / s[:, None]) ** 2); k = k / k.sum(1, keepdim=True)

    def blur(z):
        q = F.pad(z.transpose(0, 1), (4, 4, 4, 4), mode='replicate')
        q = F.conv2d(q, k[:, None, None, :], groups=b)
        return F.conv2d(q, k[:, None, :, None], groups=b).transpose(0, 1)

    low = blur(x)
    det = x - low
    act = blur(det.abs())                                                            # edges nearby
    r = (act / v(so['act'])).clamp(0, 1)
    flat, gain = v(so['flat']), v(so['gain'])
    return (low + det * (flat + (gain - flat) * r)).clamp(0, 1)


def synth_clip(hr, kernel, opt, steps, gen=None, kernel2=None, regime=None):
    """A clip of [steps] frames from HR crops (b, 1, H, W) in [0, 1].

    Returns a dict, oldest step first, all on one display range per clip:
      lead (b, S, h, w)   the app's temporal IIR's frame (TemporalDenoise.kt, moved by whole pixels)
      raw  (b, S, 3, h, w) the frame as the sensor gave it and the two before, moved by whole pixels
      frac (b, S, 4)      what is left of those moves
      gt   (b, S, H, W)   the scene, sharp
      d, turn (b, S, 2), (b, S)   the camera's step since the frame before: field pixels, radians;
                                  as the app estimates it, so with a small error
    regime: None = mixed; 'still', 'hand', 'pan' for evaluation (without moving objects), 'object'
    """
    bo = opt.get('burst', {})
    warm = int(bo.get('warmup', 10))
    L = steps + RAWS - 1 + warm
    b, _, H, W = hr.shape
    dev = hr.device
    hr = hr.float()

    # -- the camera: held still, by hand (a random walk with memory), or panned ----------------
    kind = _rand((b,), gen, dev)
    still, pan = kind < 0.2, kind > 0.7
    if regime is not None:
        still, pan = torch.full_like(still, regime == 'still'), torch.full_like(pan, regime == 'pan')
    hand = _logu(b, [0.05, 1.2], gen, dev) * (~still).float()
    v = _randn((b, 2), gen, dev) * hand[:, None] * 0.6
    ang = _uni(b, [0, 2 * math.pi], gen, dev)
    vel = _logu(b, [1.0, 12.0], gen, dev) * pan.float()
    base = torch.stack([vel * torch.cos(ang), vel * torch.sin(ang)], 1)
    turn_s = _uni(b, [0.0, 0.25], gen, dev) * math.pi / 180 * (~still).float()
    p, th = [torch.zeros(b, 2, device=dev)], [torch.zeros(b, device=dev)]
    w = torch.zeros(b, device=dev)
    for _ in range(L - 1):
        v = 0.85 * v + _randn((b, 2), gen, dev) * hand[:, None] * 0.45
        w = 0.8 * w + _randn((b,), gen, dev) * turn_s * 0.6
        p.append(p[-1] + v + base)
        th.append(th[-1] + w)
    p, th = torch.stack(p, 1), torch.stack(th, 1)                              # (b, L, 2) field px, (b, L)

    def grid(pos, angle):
        c, s = torch.cos(angle), torch.sin(angle)
        m = torch.zeros(b * L, 2, 3, device=dev)
        m[:, 0, 0], m[:, 0, 1] = c.flatten(), -s.flatten() * H / W
        m[:, 1, 0], m[:, 1, 1] = s.flatten() * W / H, c.flatten()
        m[:, 0, 2] = (8.0 * pos[..., 0] / W).flatten()
        m[:, 1, 2] = (8.0 * pos[..., 1] / H).flatten()
        return F.affine_grid(m, (b * L, 1, H, W), align_corners=False)

    src = hr.repeat_interleave(L, 0)
    kw = dict(mode='bicubic', padding_mode='reflection', align_corners=False)
    frames = F.grid_sample(src, grid(p, th), **kw).clamp(0, 1)
    has = (_rand((b,), gen, dev) < (bo.get('object_prob', 0.3) if regime is None else float(regime == 'object'))).float()
    if has.any():
        ospeed = _logu(b, [0.2, 4.0], gen, dev)
        oang = _uni(b, [0, 2 * math.pi], gen, dev)
        ov = torch.stack([ospeed * torch.cos(oang), ospeed * torch.sin(oang)], 1)
        i = torch.arange(L, device=dev, dtype=torch.float32) - (L - steps / 2)       # in the middle half-way
        # the object keeps to the middle of the view: it follows the camera's path at that time
        mid = p[:, int(L - steps / 2)]
        go = grid(p - mid[:, None] - ov[:, None] * i[None, :, None], th)
        rep = lambda q: q.repeat_interleave(L, 0)                                    # noqa: E731
        cen = (_rand((b, 2), gen, dev) - 0.5) * 0.9
        rad, asp = _uni(b, [0.15, 0.45], gen, dev), _uni(b, [0.5, 2.0], gen, dev)
        off = (_rand((b, 2), gen, dev) - 0.5) * 1.0
        gx = (go[..., 0] - rep(cen[:, 0])[:, None, None]) / rep(rad * asp.sqrt())[:, None, None]
        gy = (go[..., 1] - rep(cen[:, 1])[:, None, None]) / rep(rad / asp.sqrt())[:, None, None]
        edge = 2.0 * 4.0 / min(H, W)
        mask = torch.clamp((1.0 - torch.sqrt(gx * gx + gy * gy)) / edge, 0, 1)[:, None] * rep(has)[:, None, None, None]
        tex = F.grid_sample(src, go + rep(off)[:, None, None, :], **kw).clamp(0, 1)
        frames = mask * tex + (1 - mask) * frames
    frames = frames.reshape(b, L, H, W)
    gt = frames[:, L - steps:]

    # -- optics and sensor, as synth_burst ------------------------------------------------------
    lr = _blur(frames, kernel)
    so = opt.get('second_order') or {}
    if so.get('enabled', False) and float(_rand((1,), gen, dev)) < float(so.get('prob', 1.0)):
        lr = _second_order(lr, kernel2, so, gen, dev)
    else:
        r = float(_rand((1,), gen, dev))
        lr = _down4(lr, 'area' if r < 0.6 else ('bicubic' if r < 0.8 else 'bilinear'))
    h, wd = lr.shape[-2:]
    span = _logu(b, opt.get('sensor_span_c', [0.5, 40.0]), gen, dev)
    hit = (_rand((b,), gen, dev) < opt.get('sensor_prob', 0.9)).float()
    disp = (hit / span)[:, None, None, None]
    sig = _logu(b, opt.get('sensor_noise_c', [0.04, 0.25]), gen, dev)[:, None, None, None]
    st = opt.get('sensor_stripe_c', [0.0, 0.10])
    fpn = (_uni(b, st, gen, dev)[:, None, None, None] * _randn((b, 1, 1, wd), gen, dev)
           + _uni(b, st, gen, dev)[:, None, None, None] * _randn((b, 1, h, 1), gen, dev)
           + _uni(b, opt.get('sensor_map_c', [0.0, 0.05]), gen, dev)[:, None, None, None] * _randn((b, 1, h, wd), gen, dev))
    lr = lr + disp * (fpn + sig * _randn((b, L, h, wd), gen, dev))
    if opt.get('camera_sharp') and float(_rand((1,), gen, dev)) < opt.get('camera_sharp_prob', 0.85):
        lr = camera_sharpen(lr, opt['camera_sharp'], gen, dev)
    if opt.get('grey_levels'):                                   # a camera that sends its own 8-bit picture (X3): steps
        lv = _logu(b, opt['grey_levels'], gen, dev)[:, None, None, None]
        lr = torch.where(_rand((b,), gen, dev)[:, None, None, None] < 0.85, torch.round(lr * lv) / lv, lr)

    # -- the app's temporal IIR, its history moved by whole pixels ------------------------------
    step = torch.zeros_like(p)
    step[:, 1:] = p[:, 1:] - p[:, :-1]                           # hist(x + step) ≈ cur(x)
    seen = step + _randn((b, L, 2), gen, dev) * float((bo.get('align') or {}).get('flow_noise_px', 0.1))
    s_iir = (_uni(b, bo.get('iir_strength', [0.5, 0.95]), gen, dev)
             * (_rand((b,), gen, dev) < bo.get('iir_prob', 0.85)).float())[:, None, None]
    sd = 2.5 * (sig * disp)[:, :, 0].clamp_min(1e-4)
    hist, lag, lead = lr[:, 0], torch.zeros(b, 2, device=dev), []
    for i in range(1, L):
        f = lr[:, i]
        d = lag + seen[:, i]
        m = torch.round(d)
        near = (d.abs().amax(1) < 20)[:, None, None]
        old = torch.where(near, shift_int(hist, m.long(), f), f)
        lag = 0.8 * (d - m) * near[:, :, 0]
        q = ((f - old) / sd) ** 2
        hist = f + torch.where(q >= 6.0, torch.zeros_like(q), s_iir * torch.exp(-q)) * (old - f)
        if i >= L - steps:
            lead.append(hist)
    lead = torch.stack(lead, 1)

    # -- the raw frames before each step, moved by whole pixels ---------------------------------
    raw, frac = [], []
    for i in range(L - steps, L):
        cur, planes, rest = lr[:, i], [lr[:, i]], []
        for k in range(1, RAWS):
            d = p[:, i] - p[:, i - k] + _randn((b, 2), gen, dev) * float((bo.get('align') or {}).get('flow_noise_px', 0.1))
            m = torch.round(d)
            near = d.abs().amax(1) < 20
            planes.append(torch.where(near[:, None, None], shift_int(lr[:, i - k], m.long(), cur), cur))
            rest.append((d - m) * near[:, None])
        raw.append(torch.stack(planes, 1))
        frac.append(torch.cat(rest, 1))
    raw, frac = torch.stack(raw, 1), torch.stack(frac, 1)

    # -- one display range per clip -------------------------------------------------------------
    pick = lead[:, steps // 2].flatten(1)
    qs = torch.quantile(pick, torch.tensor([0.01, 0.99], device=dev), dim=1)
    lo = qs[0].view(b, 1, 1, 1)
    inv = 1.0 / (qs[1].view(b, 1, 1, 1) - lo).clamp_min(1e-3)
    fit = lambda x: ((x - lo) * inv).clamp(0, 1)                                     # noqa: E731
    err = _randn((b, steps, 2), gen, dev) * 0.05
    return dict(lead=fit(lead), raw=fit(raw.flatten(1, 2)).reshape(raw.shape), frac=frac, gt=fit(gt),
                d=step[:, L - steps:] + err,
                turn=(th - torch.roll(th, 1, 1))[:, L - steps:] + _randn((b, steps), gen, dev) * 0.0005)


def box3(x):
    return F.avg_pool2d(F.pad(x, [1] * 4, mode='replicate'), 3, 1)


def rollout(net, clip, keep=0.9, burn=0, state_in=True, clamp=True, amp=None, g=1.6, eps=0.015, singles=False):
    """The app's loop over a clip: the pictures y (b, S, H, W), and per step the frames averaged n.
    The first [burn] steps run without gradients. state_in False: a v8c network (8 inputs).
    [singles]: also the network's own pictures before the range guard. The guard and the limit pass no gradient where
    they cut, so a loss on y alone cannot pull such a value back: train on both (straight-through gradients drove the
    first run into ever harder edges)."""
    b, S, h, w = clip['lead'].shape
    H, W = 4 * h, 4 * w
    dev = clip['lead'].device
    ys, xs = torch.meshgrid(torch.arange(H, device=dev, dtype=torch.float32), torch.arange(W, device=dev, dtype=torch.float32),
                            indexing='ij')
    cx, cy = xs - (W - 1) / 2, ys - (H - 1) / 2
    lys, lxs = torch.meshgrid(torch.arange(h, device=dev), torch.arange(w, device=dev), indexing='ij')
    state, n, outs, ns, own = None, None, [], [], []

    def one(i, state, n):
        lead = clip['lead'][:, i:i + 1]
        base = up_near(lead)
        if state is None:
            W_, S_ = torch.zeros(b, 1, H, W, device=dev), torch.zeros(b, 1, H, W, device=dev)
            nn = torch.ones(b, 1, h, w, device=dev)
        else:
            c, s = torch.cos(clip['turn'][:, i])[:, None, None], torch.sin(clip['turn'][:, i])[:, None, None]
            d = 4 * clip['d'][:, i]
            px = c * cx - s * cy + d[:, 0, None, None] + (W - 1) / 2
            py = s * cx + c * cy + d[:, 1, None, None] + (H - 1) / 2
            moved, inside = cubic_warp(state, px, py)
            ok = -F.max_pool2d(-inside.float(), 4)                              # sensor pixels wholly inside
            diff = (lead - F.avg_pool2d(moved, 4).clamp(0, 1)) * ok
            bx = box3(diff)
            med = bx.flatten(1).median(1).values.view(b, 1, 1, 1)
            mad = 1.4826 * (bx - med).abs().flatten(1).median(1).values.view(b, 1, 1, 1)
            conf = (2.0 - bx.abs() / (2.5 * (mad + 0.0015))).clamp(0, 1)
            conf = (-F.max_pool2d(-conf, 3, 1, 1) * ok).detach()
            m = torch.round(clip['d'][:, i]).long()
            iy, ix = lys[None] + m[:, 1, None, None], lxs[None] + m[:, 0, None, None]
            had = n[torch.arange(b, device=dev)[:, None, None], 0, iy.clamp(0, h - 1), ix.clamp(0, w - 1)][:, None]
            nn = (had * conf).clamp(max=64) + 1
            wl = torch.where(conf > 0, (1 - 1 / nn).clamp(max=keep), torch.zeros_like(nn))
            W_ = F.interpolate(wl, scale_factor=4, mode='bilinear', align_corners=False) * inside
            S_ = moved
        x = torch.cat([lead, clip['raw'][:, i], clip['frac'][:, i][:, :, None, None].expand(-1, -1, h, w)], 1)
        if state_in:
            gate = F.interpolate((W_ > 0).float() if state is None else (-F.max_pool2d(-(W_ > 0).float(), 4)),
                                 size=(H, W), mode='nearest')
            x = torch.cat([x, F.pixel_unshuffle((S_ - base) * gate, 4), 1 - 1 / nn], 1)
        with torch.autocast(dev.type, dtype=amp or torch.float16, enabled=amp is not None):
            r = body(net, x)
        raw = r = r.float() + base
        if clamp:                                                                # the app's range guard
            lo = -F.max_pool2d(F.pad(-lead, [1] * 4, mode='replicate'), 3, 1)
            hi = F.max_pool2d(F.pad(lead, [1] * 4, mode='replicate'), 3, 1)
            up = lambda z: F.interpolate(z, scale_factor=4, mode='bilinear', align_corners=False)      # noqa: E731
            r = torch.minimum(torch.maximum(r, up(lo) - 0.002), up(hi) + 0.01).clamp(0, 1)
        if state is None:
            return r, nn, raw
        pad = F.pad(r.detach(), [2] * 4, mode='replicate')
        mu = F.avg_pool2d(pad, 5, 1)
        sg = (F.avg_pool2d(pad * pad, 5, 1) - mu * mu).clamp_min(0).sqrt() * g + eps
        S_ = torch.minimum(torch.maximum(S_, mu - sg), mu + sg)
        return r + W_ * (S_ - r), nn, raw

    for i in range(S):
        if i < burn:
            with torch.no_grad():
                state, n, raw = one(i, state, n)
        else:
            state, n, raw = one(i, state, n)
        outs.append(state); own.append(raw)
        ns.append(n.mean().detach())
    return (torch.cat(outs, 1), torch.stack(ns)) + ((torch.cat(own, 1),) if singles else ())
