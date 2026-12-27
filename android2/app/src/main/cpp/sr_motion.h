// How a hand moves the picture between two frames: a shift, and with it a turn, a step closer, a
// tilt, a sensor read out row by row while it pans. One affine map about the picture's middle
// holds them all. The shift comes from v8_align.h; [refine] finds the rest, [movedRow] moves a
// picture by it. Without it only the middle of a hand-held picture fits its predecessor: on real
// recordings the corners were 0.2 to 1.5 sensor pixels off from one frame to the next.
#pragma once

#include <algorithm>
#include <cmath>
#include <vector>

#include "v8_align.h"

namespace srmotion {

/** out(p) = in(p + d + M·(p − the middle)); [dx], [dy] in sensor pixels. */
struct Motion {
    float dx = 0, dy = 0;
    float xx = 0, xy = 0, yx = 0, yy = 0;      // M: what a pixel to the right / below adds to x and y
    bool plain() const { return xx == 0 && xy == 0 && yx == 0 && yy == 0; }
};

constexpr float NONE = -1e30f;                 // nothing there (moved in from outside)

/** Catmull-Rom weights for the position [f] (0..1) between the middle two of four samples. */
inline void cubic(float f, float* c) {
    c[0] = ((-0.5f * f + 1.0f) * f - 0.5f) * f;
    c[1] = (1.5f * f - 2.5f) * f * f + 1.0f;
    c[2] = ((-1.5f * f + 2.0f) * f + 0.5f) * f;
    c[3] = (0.5f * f - 0.5f) * f * f;
}

/** out[x] = the cubic between p0..p3 (pointers to four samples' rows) at f0 + slope · x, x in [a, b). */
inline void cubicRun(const float* __restrict p0, const float* __restrict p1, const float* __restrict p2,
                     const float* __restrict p3, float f0, float slope, int a, int b, float* __restrict out) {
    for (int x = a; x < b; x++) {
        const float f = f0 + slope * (float)x;
        const float c0 = ((-0.5f * f + 1.0f) * f - 0.5f) * f;
        const float c1 = (1.5f * f - 2.5f) * f * f + 1.0f;
        const float c2 = ((-1.5f * f + 2.0f) * f + 0.5f) * f;
        const float c3 = (0.5f * f - 0.5f) * f * f;
        out[x] = c0 * p0[x] + c1 * p1[x] + c2 * p2[x] + c3 * p3[x];
    }
}

/** Calls run(a, b, k) for the stretches of [from, to) where floor(p0 + slope · x) is k. */
template <class Fn>
inline void stretches(float p0, float slope, int from, int to, Fn&& run) {
    int a = from;
    while (a < to) {
        const float k = std::floor(p0 + slope * (float)a);
        int b = to;
        if (slope > 0) b = std::min((float)to, std::ceil((k + 1 - p0) / slope));
        else if (slope < 0) b = std::min((float)to, std::floor((k - p0) / slope) + 1);
        b = std::max(b, a + 1);
        run(a, b, (int)k);
        a = b;
    }
}

/** [from, to) cut to where lo <= p0 + slope · x < hi. */
inline void inside(float p0, float slope, float lo, float hi, int& from, int& to) {
    auto in = [&](int x) { const float v = p0 + slope * (float)x; return v >= lo && v < hi; };
    if (slope != 0) {
        const float u = (lo - p0) / slope, v = (hi - p0) / slope;
        from = std::max((float)from, std::min((float)to, std::floor(std::min(u, v))));
        to = std::min((float)to, std::max((float)from, std::ceil(std::max(u, v)) + 1));
    }
    while (from < to && !in(from)) from++;
    while (to > from && !in(to - 1)) to--;
}

/**
 * Row [y] of the W×H picture [in], [s] times the sensor's size, moved by [m] (cubic, edge pixels
 * repeated); [NONE] where it would come from outside. Two passes of one direction each: down the
 * columns at the places the row's own pixels need, then along. [tmp]: W + 4 to work in.
 */
inline void movedRow(const float* in, int W, int H, int s, const Motion& m, int y, float* tmp, float* out) {
    const float cx = 0.5f * W - 0.5f, cy = y + 0.5f - 0.5f * H;       // from the middle: x − cx, cy
    // out(x) comes from column x · (1 + xx) + qx, and the column u from row py + vy · u
    const float qx = s * m.dx - m.xx * cx + m.xy * cy;
    const float vy = m.yx / (1 + m.xx);
    const float py = y + s * m.dy + m.yy * cy - vy * qx - m.yx * cx;
    int a = 0, b = W;
    inside(qx, 1 + m.xx, 0.f, (float)W, a, b);
    inside(py + vy * qx, vy * (1 + m.xx), 0.f, (float)H, a, b);
    if (a >= b) { std::fill(out, out + W, NONE); return; }
    float* t = tmp + 2;
    const int ua = std::max(0, (int)std::floor(qx + (1 + m.xx) * a) - 1);
    const int ub = std::min(W, (int)std::floor(qx + (1 + m.xx) * (b - 1)) + 3);
    auto row = [&](int r) { return in + (size_t)std::min(std::max(r, 0), H - 1) * W; };
    stretches(py, vy, ua, ub, [&](int x0, int x1, int k) {
        cubicRun(row(k - 1), row(k), row(k + 1), row(k + 2), py - k, vy, x0, x1, t);
    });
    if (ua == 0) t[-2] = t[-1] = t[0];
    if (ub == W) t[W] = t[W + 1] = t[W - 1];
    std::fill(out, out + a, NONE);
    std::fill(out + b, out + W, NONE);
    stretches(qx, m.xx, a, b, [&](int x0, int x1, int k) {
        const float* p = t + k;
        cubicRun(p - 1, p, p + 1, p + 2, qx - k, m.xx, x0, x1, out);
    });
}

/** The sums one row (or a few) adds to the 7 equations: products of the gradients with 1, x, x². */
struct Sums {
    double xx[3] = {}, xy[3] = {}, yy[3] = {}, x[2] = {}, y[2] = {}, one = 0;      // left side
    double rx[2] = {}, ry[2] = {}, r = 0, cost = 0;                                // right side
};

/** Row [a, b) of the residual in − c − cur with its Huber weights, added to [S]. [xs]: 1 / half the width. */
inline void addRow(const float* in, const float* cur, const float* gx, const float* gy, float c, float x0,
                   float xs, int a, int b, Sums& S) {
    constexpr float HUBER = v8align::HUBER;
    float xx0 = 0, xx1 = 0, xx2 = 0, xy0 = 0, xy1 = 0, xy2 = 0, yy0 = 0, yy1 = 0, yy2 = 0, x0s = 0, x1s = 0;
    float y0s = 0, y1s = 0, one = 0, rx0 = 0, rx1 = 0, ry0 = 0, ry1 = 0, rs = 0, cost = 0;
    int x = a;
#ifdef V8_ALIGN_VEC
    using namespace v8align;
    {
        f32x4 a0{}, a1{}, a2{}, b0{}, b1{}, b2{}, d0{}, d1{}, d2{}, e0{}, e1{}, f0{}, f1{}, o{}, p0{}, p1{}, q0{}, q1{}, rr{}, co{};
        const f32x4 ramp = {0.f, 1.f, 2.f, 3.f};
        for (; x + 4 <= b; x += 4) {
            const f32x4 u = ((float)x + ramp + x0) * xs;
            const f32x4 r = load4(in + x) - c - load4(cur + x);
            const f32x4 ab = abs4(r);
            const i32x4 big = ab > HUBER;
            const f32x4 w = (f32x4)((big & (i32x4)(HUBER / ab)) | (~big & (i32x4)((f32x4){} + 1.0f)));
            const f32x4 g = load4(gx + x), h = load4(gy + x), wg = w * g, wh = w * h, wr = w * r;
            const f32x4 gg = wg * g, gh = wg * h, hh = wh * h, rg = wr * g, rh = wr * h;
            a0 += gg; a1 += gg * u; a2 += gg * u * u; b0 += gh; b1 += gh * u; b2 += gh * u * u;
            d0 += hh; d1 += hh * u; d2 += hh * u * u; e0 += wg; e1 += wg * u; f0 += wh; f1 += wh * u; o += w;
            p0 += rg; p1 += rg * u; q0 += rh; q1 += rh * u; rr += wr; co += wr * r;
        }
        xx0 = sum4(a0); xx1 = sum4(a1); xx2 = sum4(a2); xy0 = sum4(b0); xy1 = sum4(b1); xy2 = sum4(b2);
        yy0 = sum4(d0); yy1 = sum4(d1); yy2 = sum4(d2); x0s = sum4(e0); x1s = sum4(e1); y0s = sum4(f0); y1s = sum4(f1);
        one = sum4(o); rx0 = sum4(p0); rx1 = sum4(p1); ry0 = sum4(q0); ry1 = sum4(q1); rs = sum4(rr); cost = sum4(co);
    }
#endif
    for (; x < b; x++) {
        const float u = ((float)x + x0) * xs, r = in[x] - c - cur[x], ab = std::fabs(r), w = ab > HUBER ? HUBER / ab : 1.f;
        const float g = gx[x], h = gy[x], wg = w * g, wh = w * h, wr = w * r;
        xx0 += wg * g; xx1 += wg * g * u; xx2 += wg * g * u * u; xy0 += wg * h; xy1 += wg * h * u; xy2 += wg * h * u * u;
        yy0 += wh * h; yy1 += wh * h * u; yy2 += wh * h * u * u; x0s += wg; x1s += wg * u; y0s += wh; y1s += wh * u; one += w;
        rx0 += wr * g; rx1 += wr * g * u; ry0 += wr * h; ry1 += wr * h * u; rs += wr; cost += wr * r;
    }
    S.xx[0] += xx0; S.xx[1] += xx1; S.xx[2] += xx2; S.xy[0] += xy0; S.xy[1] += xy1; S.xy[2] += xy2;
    S.yy[0] += yy0; S.yy[1] += yy1; S.yy[2] += yy2; S.x[0] += x0s; S.x[1] += x1s; S.y[0] += y0s; S.y[1] += y1s;
    S.one += one; S.rx[0] += rx0; S.rx[1] += rx1; S.ry[0] += ry0; S.ry[1] += ry1; S.r += rs; S.cost += cost;
}

/** The 7 normal equations of a level: dx, dy, xx, xy, yx, yy (these per half the width), c. */
struct Normal {
    double A[7][7] = {}, b[7] = {}, cost = 0, n = 0;
    /** One row's sums, at [v] = its distance below the middle, per half the width. */
    void add(const Sums& s, double v) {
        auto put = [&](int i, int j, double q) { A[i][j] += q; };
        put(0, 0, s.xx[0]); put(0, 1, s.xy[0]); put(1, 1, s.yy[0]);
        put(0, 2, s.xx[1]); put(0, 3, s.xx[0] * v); put(0, 4, s.xy[1]); put(0, 5, s.xy[0] * v);
        put(1, 2, s.xy[1]); put(1, 3, s.xy[0] * v); put(1, 4, s.yy[1]); put(1, 5, s.yy[0] * v);
        put(2, 2, s.xx[2]); put(2, 3, s.xx[1] * v); put(2, 4, s.xy[2]); put(2, 5, s.xy[1] * v);
        put(3, 3, s.xx[0] * v * v); put(3, 4, s.xy[1] * v); put(3, 5, s.xy[0] * v * v);
        put(4, 4, s.yy[2]); put(4, 5, s.yy[1] * v); put(5, 5, s.yy[0] * v * v);
        put(0, 6, -s.x[0]); put(1, 6, -s.y[0]); put(2, 6, -s.x[1]); put(3, 6, -s.x[0] * v);
        put(4, 6, -s.y[1]); put(5, 6, -s.y[0] * v); put(6, 6, s.one);
        b[0] += s.rx[0]; b[1] += s.ry[0]; b[2] += s.rx[1]; b[3] += s.rx[0] * v; b[4] += s.ry[1]; b[5] += s.ry[0] * v;
        b[6] -= s.r; cost += s.cost; n += s.one;
    }
    /** Solves for the step (Cholesky); false = the scene does not say. */
    bool solve(double* x) {
        double L[7][7] = {};
        for (int i = 0; i < 7; i++) for (int j = 0; j <= i; j++) {
            double q = A[j][i];
            for (int k = 0; k < j; k++) q -= L[i][k] * L[j][k];
            if (i == j) { if (!(q > 1e-12 * (A[i][i] + 1e-9))) return false; L[i][i] = std::sqrt(q); }
            else L[i][j] = q / L[j][j];
        }
        for (int i = 0; i < 7; i++) { double q = -b[i]; for (int k = 0; k < i; k++) q -= L[i][k] * x[k]; x[i] = q / L[i][i]; }
        for (int i = 6; i >= 0; i--) { double q = x[i]; for (int k = i + 1; k < 7; k++) q -= L[k][i] * x[k]; x[i] = q / L[i][i]; }
        return true;
    }
};

constexpr float M_MAX = 0.10f;       // a turn of 6°, 10 % closer: more than a frame's time allows
constexpr float BETTER = 0.98f;      // the map has to leave this much less unexplained than the shift
constexpr float PRIOR = 2e-3f;       // per pixel, holds back what the scene does not say (px at the picture's side)

/**
 * The whole map for the shift [m] v8align::estimateAgainst has just found for the frame [hist]
 * against [cur] (both 0..1; the pyramids it left in [cur] and [hb] are used): Gauss–Newton on
 * hist(p + d + M (p − middle)) ≈ cur(p) + c at half and at full size, with the same Huber weights.
 * The shift stays as it was where the map does not fit clearly better. true = [m] has more than a shift.
 */
template <class Par>
bool refine(const v8align::Scratch& cur, const float* hist, const v8align::Hist& hb, Motion& m, int parts, Par&& par) {
    const Motion shift = m;
    float c = 0;
    // the equations of level [l] at [q]; cost per pixel
    auto equations = [&](int l, const Motion& q, Normal& N) {
        const v8align::Level& L = cur.lv[l];
        const float* in = l == 0 ? hist : hb.b1.data();
        const int w = L.w, h = L.h, m2 = 2;
        const float half = 0.5f * w;
        std::vector<Normal> part(parts);
        par(parts, [&](int k) {
            std::vector<float> t(w + 4), r(w);
            for (int y = std::max(m2, h * k / parts); y < std::min(h - m2, h * (k + 1) / parts); y++) {
                movedRow(in, w, h, 1, q, y, t.data(), r.data());
                int a = m2, b = w - m2;
                while (a < b && r[a] <= NONE) a++;
                while (b > a && r[b - 1] <= NONE) b--;
                if (b - a < 8) continue;
                Sums S;
                const size_t o = (size_t)y * w;
                addRow(r.data(), L.a.data() + o, L.gx.data() + o, L.gy.data() + o, c, 0.5f - half, 1.f / half, a, b, S);
                part[k].add(S, (y + 0.5f - 0.5f * h) / half);
            }
        });
        for (const Normal& p : part) {
            for (int i = 0; i < 7; i++) { for (int j = i; j < 7; j++) N.A[i][j] += p.A[i][j]; N.b[i] += p.b[i]; }
            N.cost += p.cost; N.n += p.n;
        }
    };
    auto at = [](Motion q, int l) { const float f = 1.f / (1 << l); q.dx *= f; q.dy *= f; return q; };
    for (int l = 1; l >= 0; l--) {
        const float half = 0.5f * cur.lv[l].w, f = (float)(1 << l);
        for (int it = 0; it < 3; it++) {
            Normal N;
            equations(l, at(m, l), N);
            if (N.n < 64) { m = shift; return false; }
            const double keep = PRIOR * PRIOR * N.n;
            const double now[4] = {m.xx * half, m.xy * half, m.yx * half, m.yy * half};
            for (int i = 0; i < 4; i++) { N.A[2 + i][2 + i] += keep; N.b[2 + i] += keep * now[i]; }
            double x[7] = {};
            if (!N.solve(x)) { m = shift; return false; }
            m.dx += (float)x[0] * f; m.dy += (float)x[1] * f; c += (float)x[6];
            m.xx += (float)x[2] / half; m.xy += (float)x[3] / half; m.yx += (float)x[4] / half; m.yy += (float)x[5] / half;
            const float most = std::max(std::max(std::fabs(m.xx), std::fabs(m.xy)), std::max(std::fabs(m.yx), std::fabs(m.yy)));
            if (!(most < M_MAX) || !std::isfinite(m.dx) || !std::isfinite(m.dy)) { m = shift; return false; }
            double big = 0;
            for (int i = 0; i < 6; i++) big = std::max(big, std::fabs(x[i]));
            if (big * f < 0.02) break;
        }
    }
    // against the shift alone, each with the brightness that suits it
    auto cost = [&](const Motion& q) {
        const float keep = c;
        Normal N; equations(0, q, N);
        c += (float)(-N.b[6] / std::max(N.A[6][6], 1e-9));
        Normal M; equations(0, q, M);
        c = keep;
        return M.cost / std::max(M.n, 1.0);
    };
    if (!(cost(m) < BETTER * cost(shift))) { m = shift; return false; }
    return true;
}

}  // namespace srmotion
