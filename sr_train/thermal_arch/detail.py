"""Detail enhancement (DDE) learnt by the SR network (PLAN_V9.md, 2027-01-01): what a second output is trained to draw.

`target_side` is the app's own DDE (android2/app/src/main/cpp/sr_detail.h) on the true scene, so without its guess of the
noise; `target_guided` the one of 2.30, `target_laplace` a local Laplacian filter (Paris 2011, Aubry 2014): the same lift of faint detail, on every scale up
to 32 px, which leaves edges alone without a halo. `app_dde` is the app's DDE on the network's picture: what to beat.
Everything is b x 1 x H x W on the display range 0..1 and returns what is ADDED to the picture.
"""
import torch
from torch.nn import functional as F

from thermal_arch.thermal_v9 import cubic_warp

GAIN, EDGE, FINE, COARSE = 2.0, 0.06, 0.04, 0.07


def box(x, r):
    """Mean of (2r + 1)^2 pixels, edges repeated."""
    k = 2 * r + 1
    x = F.avg_pool2d(F.pad(x, [r, r, 0, 0], mode='replicate'), (1, k), 1)
    return F.avg_pool2d(F.pad(x, [0, 0, r, r], mode='replicate'), (k, 1), 1)


def guided(x, r, k):
    """The self-guided filter of radius r, its two maps made at 1/k of the size."""
    s = F.avg_pool2d(x, k); r = max(1, r // k)
    m = box(s, r); v = (box(s * s, r) - m * m).clamp_min(0); a = v / (v + EDGE ** 2)
    up = lambda z: F.interpolate(z, scale_factor=k, mode='bilinear', align_corners=False)     # noqa: E731
    return up(box(a, r)) * x + up(box(m * (1 - a), r))


def lifted(x, noise):
    """sr_detail.h: both layers limited, and by their share of what is stronger there than [noise] (b x 1 x 1 x 1)."""
    f = guided(x, 6, 2); c = guided(x, 28, 4)

    def lift(d, top, r):
        q = box(d * d, r)
        return top * torch.tanh(d / top) * q / (q + noise * noise)
    return GAIN * (lift(x - f, FINE, 4) + lift(f - c, COARSE, 10))


def side(x, r, passes=2):
    """Side window filter (Yin 2019), sr_detail.h: of eight means with the pixel on their border, the one nearest to it."""
    for _ in range(passes):
        best = None
        for dx, dy in ((-1, 0), (1, 0), (0, -1), (0, 1), (-1, -1), (1, -1), (-1, 1), (1, 1)):
            pad = [0 if dx > 0 else r, 0 if dx < 0 else r, 0 if dy > 0 else r, 0 if dy < 0 else r]
            q = F.avg_pool2d(F.pad(x, pad, mode='replicate'), (pad[2] + pad[3] + 1, pad[0] + pad[1] + 1), 1) - x
            best = q if best is None else torch.where(q.abs() < best.abs(), q, best)
        x = x + best
    return x


def one_sided(x, noise, room=0.8):
    """The app's DDE since 2027-01-01 (sr_detail.h): worked out at half the picture's size; near black and white less is added."""
    s = F.avg_pool2d(x, 2); f, c = side(s, 2), side(s, 7)

    def lift(d, top, r):
        q = box(d * d, r)
        return top * torch.tanh(d / top) * q / (q + noise * noise)
    e = GAIN * (lift(s - f, FINE, 2) + lift(f - c, COARSE, 5))
    k = (room * torch.where(e < 0, s, 1 - s)).clamp_min(1e-3)
    return F.interpolate(k * torch.tanh(e / k), scale_factor=2, mode='bilinear', align_corners=False)


def target_side(gt):
    return one_sided(gt, torch.full((len(gt), 1, 1, 1), 0.002, device=gt.device))


def target_guided(gt):
    return lifted(gt, torch.full((len(gt), 1, 1, 1), 0.002, device=gt.device))


K5 = torch.tensor([1., 4., 6., 4., 1.]) / 16


def down(x):
    k = K5.to(x).view(1, 1, 1, 5); c = x.shape[1]
    x = F.conv2d(F.pad(x, [2, 2, 0, 0], mode='replicate'), k.expand(c, 1, 1, 5), groups=c)
    return F.conv2d(F.pad(x, [0, 0, 2, 2], mode='replicate'), k.transpose(2, 3).expand(c, 1, 5, 1), groups=c)[..., ::2, ::2]


def up(x, size):
    return F.interpolate(x, size=size, mode='bilinear', align_corners=False)


def target_laplace(gt, s=0.05, levels=5, samples=16):
    """Each level's Laplacian is taken from a picture in which values near the local grey g are spread: i + GAIN (i - g)
    exp(-(i - g)^2 / 2s^2); [samples] greys, in between linear. Monotone, so no edge turns round."""
    g = torch.linspace(0, 1, samples, device=gt.device).view(1, -1, 1, 1)
    d = gt - g; more = GAIN * d * torch.exp(-d * d / (2 * s * s))                 # only what is added: the filter is linear in it
    out, base = [], gt
    for _ in range(levels):
        small = down(more); lap = more - up(small, more.shape[2:])
        at = (base.clamp(0, 1) * (samples - 1)); i = at.floor().clamp(max=samples - 2); t = at - i; i = i.long()
        out.append(lap.gather(1, i) * (1 - t) + lap.gather(1, i + 1) * t)
        more, base = small, down(base)
    x = torch.zeros_like(base)
    for lap in reversed(out): x = up(x, lap.shape[2:]) + lap
    return x


TARGETS = {'side': target_side}      # the user's choice by eye; the other two leave bands beside edges (PLAN_V9.md)


def carried(h, clip, first):
    """sr_detail.h's averaging of what is added, along with the scene; h (b, S, H, W) from step [first] of the clip on."""
    b, S, H, W = h.shape; dev = h.device
    ys, xs = torch.meshgrid(torch.arange(H, device=dev, dtype=torch.float32), torch.arange(W, device=dev, dtype=torch.float32), indexing='ij')
    cx, cy = xs - (W - 1) / 2, ys - (H - 1) / 2; out = [h[:, :1]]
    for i in range(1, S):
        t, d = clip['turn'][:, first + i], 4 * clip['d'][:, first + i]
        c, s = torch.cos(t)[:, None, None], torch.sin(t)[:, None, None]
        was, ok = cubic_warp(out[-1], c * cx - s * cy + d[:, 0, None, None] + (W - 1) / 2, s * cx + c * cy + d[:, 1, None, None] + (H - 1) / 2)
        now = h[:, i:i + 1]; mu = box(now, 3); lim = 1.6 * (box(now * now, 3) - mu * mu).clamp_min(0).sqrt() + 0.004
        out.append(now + 0.8 * ok * (torch.minimum(torch.maximum(was, mu - lim), mu + lim) - now))
    return torch.cat(out, 1)


def app_dde(y, clip, first):
    """The app's DDE on its averaged pictures y (b, S, H, W): the noise is what the denoiser took out."""
    b, S = y.shape[:2]; i = slice(first, first + S)
    n = (clip['raw'][:, i, 0] - clip['lead'][:, i]).abs().flatten(1).median(1).values * 1.4826
    n = (0.35 * n).clamp_min(0.002).view(b, 1, 1, 1).expand(b, S, 1, 1).reshape(b * S, 1, 1, 1)
    return carried(one_sided(y.reshape(b * S, 1, *y.shape[2:]), n).reshape(y.shape), clip, first)
