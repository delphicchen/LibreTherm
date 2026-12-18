# Prototype of the app's global shift estimate for v8 (PLAN_V8.md A3), numpy only so it ports
# 1:1 to Kotlin/C++. Finds d with hist(p + d) ≈ cur(p) (DIS(cur → hist) convention, the sign the
# training uses: whole = round(d), hist rolled by −whole, frac = d − whole).
#   1. pyramid 1, 1/2, 1/4 by 2×2 box means
#   2. integer search at 1/4 (±R), zero-mean SAD over the overlap
#   3. Lucas–Kanade per level, params (dx, dy, c): hist(p + d) ≈ cur(p) + c (a mean jump, e.g.
#      the shutter), gradient of cur (fixed Hessian), Huber IRLS against moving objects
# Returns d (full-res px) and ok (False: flat scene / no convergence → the app drops history).
import numpy as np

def down2(a):
    h, w = a.shape[0] // 2 * 2, a.shape[1] // 2 * 2
    a = a[:h, :w]
    return 0.25 * (a[0::2, 0::2] + a[1::2, 0::2] + a[0::2, 1::2] + a[1::2, 1::2])

def bilinear(b, xs, ys):
    h, w = b.shape
    x0 = np.floor(xs).astype(int); y0 = np.floor(ys).astype(int)
    fx = xs - x0; fy = ys - y0
    x0 = np.clip(x0, 0, w - 2); y0 = np.clip(y0, 0, h - 2)
    return ((b[y0, x0] * (1 - fx) + b[y0, x0 + 1] * fx) * (1 - fy) +
            (b[y0 + 1, x0] * (1 - fx) + b[y0 + 1, x0 + 1] * fx) * fy)

def int_search(a, b, R):
    h, w = a.shape; best = (np.inf, 0, 0)
    for dy in range(-R, R + 1):
        for dx in range(-R, R + 1):
            ya, yb = max(0, -dy), max(0, dy); xa, xb = max(0, -dx), max(0, dx)
            hh, ww = h - abs(dy), w - abs(dx)
            if hh < h // 2 or ww < w // 2: continue
            pa = a[ya:ya + hh, xa:xa + ww]; pb = b[yb:yb + hh, xb:xb + ww]   # pb(p) = b(p + d)
            e = np.abs((pb - pb.mean()) - (pa - pa.mean())).mean()
            if e < best[0]: best = (e, dx, dy)
    return np.array([best[1], best[2]], float)

def lk(a, b, d, c, iters, huber, m=2):
    h, w = a.shape
    gx = np.zeros_like(a); gy = np.zeros_like(a)
    gx[:, 1:-1] = (a[:, 2:] - a[:, :-2]) / 2; gy[1:-1] = (a[2:] - a[:-2]) / 2
    yy, xx = np.mgrid[0:h, 0:w].astype(float)
    lam = 0.0
    for _ in range(iters):
        xs, ys = xx + d[0], yy + d[1]
        ok = (xs >= m) & (xs <= w - 1 - m) & (ys >= m) & (ys <= h - 1 - m)
        ok[:m] = ok[-m:] = False; ok[:, :m] = ok[:, -m:] = False
        r = (bilinear(b, xs, ys) - c - a)[ok]            # want 0
        Gx, Gy = gx[ok], gy[ok]
        wgt = np.minimum(1.0, huber / np.maximum(np.abs(r), 1e-9))
        J = np.stack([Gx, Gy, -np.ones_like(Gx)], 1)     # ∂r/∂(dx, dy, c), cur's gradient for b's
        H = (J * wgt[:, None]).T @ J; g = (J * wgt[:, None]).T @ r
        try: step = -np.linalg.solve(H, g)
        except np.linalg.LinAlgError: return d, c, 0.0
        d = d + step[:2]; c = c + step[2]
        lam = np.linalg.eigvalsh(H[:2, :2])[0] / max(ok.sum(), 1)
        if np.abs(step[:2]).max() < 1e-3: break
    return d, c, lam

def estimate(cur, hist, R=4, huber=0.03, iters=(4, 4, 6), min_lam=2e-5):
    """cur, hist: frames on the display scale (0…1). → (d[2] full-res px, ok)."""
    pa = [cur]; pb = [hist]
    for _ in range(2): pa.append(down2(pa[-1])); pb.append(down2(pb[-1]))
    d = int_search(pa[2], pb[2], R)
    c = float(np.median(pb[2] - pa[2]))
    lam = 0.0
    for lvl in (2, 1, 0):
        d, c, lam = lk(pa[lvl], pb[lvl], d, c, iters[2 - lvl], huber)
        if lvl: d = d * 2
    ok = lam > min_lam and np.all(np.abs(d) < 4 * (R + 1) * 1.0)
    return d, ok, lam
