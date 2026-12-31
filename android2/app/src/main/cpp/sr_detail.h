// Detail enhancement (DDE) on the finished Thermal SR picture: what is finer than its broad shapes
// is made up to three times as strong, so faint texture shows beside something hot.
//
//   1. Two edge-keeping smoothings (self-guided filters) split the picture into fine detail,
//      coarser detail and the rest; a clear edge stays in the rest, so it gets no halo.
//   2. Each detail layer is enlarged by a limited amount (a big step is not made bigger) and by
//      its share of what is stronger there than the noise. The noise is what the denoiser took
//      out of the frame, not a guess from the picture: the DDE before this one (up to 2.29) took
//      texture for noise and set 91–95 % of the detail to zero.
//   3. What is added is averaged along with the scene's movement, as the picture itself is
//      (sr_accum.h), and held near the new frame's: flicker ×1.0–1.1 of the picture without it.
//
// It works at half the picture's size (twice the sensor's) and adds the result on. The colours no
// longer follow the temperature exactly: display only.
#pragma once

#include <algorithm>
#include <cmath>
#include <vector>

#include "sr_accum.h"
#include "sr_motion.h"

namespace srdetail {

constexpr float GAIN = 2.0f;            // of either layer, on top of what the picture has
constexpr float EDGE = 0.06f;           // a spread of this much of the display range is half an edge
constexpr float LIMIT_FINE = 0.04f;     // the most that is added, of the display range
constexpr float LIMIT_COARSE = 0.07f;
constexpr float NOISE = 0.35f;          // of the sensor's noise is left in an averaged picture …
constexpr float NOISE_SINGLE = 1.0f;    // … and in a single one
constexpr float NOISE_MIN = 0.002f;
constexpr float KEEP = 0.8f;
constexpr float SAME = 0.5f;            // of the scene kept (sraccum::State::kept): below it, what was added is not carried on
constexpr int FINE = 3, COARSE = 7;     // the smoothings' radii: pixels of 2w × 2h, of w × h

struct State {
    int w = 0, h = 0;
    std::vector<float> add;             // 2w × 2h: what the last frame got, 0..1 of its display range
    float noise = 0;                    // the sensor's, field units; 0 = not known
    void reset() { w = h = 0; add.clear(); }
};

struct Work {
    std::vector<float> p, f, b, d1, d2, q1, q2, m, v, t, small, sb, sm, sv, st, moved, sorted;
};

/** Mean of (2r + 1)² pixels, edge pixels repeated. [t]: w × h to work in; [dst] may be [src]. */
template <class Par>
void box(const std::vector<float>& src, std::vector<float>& dst, std::vector<float>& t, int w, int h, int r, int parts, Par&& par) {
    const float k = 1.f / (float)(2 * r + 1);
    const size_t n = (size_t)w * h;
    t.resize(n);
    par(parts, [&](int part) {
        for (int y = h * part / parts; y < h * (part + 1) / parts; y++) {
            const float* s = src.data() + (size_t)y * w;
            float* o = t.data() + (size_t)y * w;
            float a = (r + 1) * s[0];
            for (int i = 1; i <= r; i++) a += s[std::min(i, w - 1)];
            for (int x = 0; x < w; x++) {
                o[x] = a * k;
                a += s[std::min(x + r + 1, w - 1)] - s[std::max(x - r, 0)];
            }
        }
    });
    dst.resize(n);
    par(parts, [&](int part) {
        const int y0 = h * part / parts, y1 = h * (part + 1) / parts;
        auto row = [&](int y) { return t.data() + (size_t)std::min(std::max(y, 0), h - 1) * w; };
        std::vector<float> sum(w, 0.f);
        float* __restrict a = sum.data();
        for (int j = y0 - r; j <= y0 + r; j++) { const float* s = row(j); for (int x = 0; x < w; x++) a[x] += s[x]; }
        for (int y = y0; y < y1; y++) {
            float* __restrict o = dst.data() + (size_t)y * w;
            const float* __restrict in = row(y + r + 1);
            const float* __restrict out = row(y - r);
            for (int x = 0; x < w; x++) { o[x] = a[x] * k; a[x] += in[x] - out[x]; }
        }
    });
}

/** Rows' worth of [fn](from, to) over [n] values, on every part. */
template <class Par, class Fn>
void spans(size_t n, int parts, Par&& par, Fn&& fn) {
    par(parts, [&](int k) { fn(n * k / parts, n * (k + 1) / parts); });
}

/** The self-guided filter's two maps of [src]: smooth = a · src + b, both already averaged. */
template <class Par>
void guided(const std::vector<float>& src, std::vector<float>& a, std::vector<float>& b, std::vector<float>& t,
            int w, int h, int r, int parts, Par&& par) {
    const size_t n = (size_t)w * h;
    b.resize(n);
    spans(n, parts, par, [&](size_t i, size_t e) { for (; i < e; i++) b[i] = src[i] * src[i]; });
    box(src, a, t, w, h, r, parts, par);
    box(b, b, t, w, h, r, parts, par);
    spans(n, parts, par, [&](size_t i, size_t e) {
        for (; i < e; i++) {
            const float m = a[i], v = std::max(b[i] - m * m, 0.f), k = v / (v + EDGE * EDGE);
            a[i] = k; b[i] = m * (1.f - k);
        }
    });
    box(a, a, t, w, h, r, parts, par);
    box(b, b, t, w, h, r, parts, par);
}

/** The usual size of |raw − calm| as a normal spread; without a denoiser (no difference) that of
 *  what no smooth surface has: the field's second difference both ways. Both w × h, 0..1. */
inline float noiseOf(const float* raw, const float* calm, int w, int h, std::vector<float>& v) {
    v.clear();
    for (size_t i = 0; i < (size_t)w * h; i += 3)
        if (raw[i] > 0.001f && raw[i] < 0.999f) v.push_back(std::fabs(raw[i] - calm[i]));
    if (v.size() < 64) return 0.f;
    auto mid = [&] { auto m = v.begin() + v.size() / 2; std::nth_element(v.begin(), m, v.end()); return 1.4826f * *m; };
    const float s = mid();
    if (s > 1e-5f) return s;
    v.clear();
    for (int y = 1; y < h - 1; y += 2) for (int x = 1; x < w - 1; x += 2) {
        const float* p = raw + (size_t)y * w + x;
        v.push_back(std::fabs(4 * p[0] - 2 * (p[-1] + p[1] + p[-w] + p[w]) + p[-w - 1] + p[-w + 1] + p[w - 1] + p[w + 1]));
    }
    return v.size() < 64 ? 0.f : mid() / 6.f;
}

/** Adds the detail to [p] (4w × 4h, 0..1 on [lo, hi]).
 * raw, calm  w × h, 0..1: the frame's field as the sensor gave it, and denoised
 * m          how the scene has moved since the frame [s] is from; null: that frame does not count
 * averaged   [p] is an average over time (sr_accum.h), not one frame's picture */
template <class Par>
void enhance(State& s, Work& k, const srmotion::Motion* m, float* p, const float* raw, const float* calm, int w, int h,
             float lo, float hi, bool averaged, int parts, Par&& par) {
    const int W = 2 * w, H = 2 * h, W4 = 4 * w;
    const size_t n = (size_t)w * h, n4 = 4 * n;
    const float span = std::max(hi - lo, 1e-6f);
    const float seen = noiseOf(raw, calm, w, h, k.sorted) * span;
    s.noise = s.noise > 0 ? s.noise + 0.1f * (seen - s.noise) : seen;
    const float left = std::max((averaged ? NOISE : NOISE_SINGLE) * s.noise / span, NOISE_MIN), n2 = left * left;

    // the picture at 2w × 2h and w × h
    k.p.resize(n4); k.small.resize(n);
    par(parts, [&](int part) {
        for (int y = 2 * (h * part / parts); y < 2 * (h * (part + 1) / parts); y++) {
            const float* __restrict a = p + (size_t)2 * y * W4;
            const float* __restrict b = a + W4;
            float* __restrict o = k.p.data() + (size_t)y * W;
            for (int x = 0; x < W; x++) o[x] = 0.25f * (a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]);
        }
        for (int y = h * part / parts; y < h * (part + 1) / parts; y++) {
            const float* __restrict a = k.p.data() + (size_t)2 * y * W;
            const float* __restrict b = a + W;
            float* __restrict o = k.small.data() + (size_t)y * w;
            for (int x = 0; x < w; x++) o[x] = 0.25f * (a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]);
        }
    });
    // d1: finer than the fine smoothing; d2: between it and the coarse one
    guided(k.p, k.f, k.b, k.t, W, H, FINE, parts, par);
    guided(k.small, k.sm, k.sb, k.st, w, h, COARSE, parts, par);
    k.d1.resize(n4); k.d2.resize(n4); k.q1.resize(n4); k.q2.resize(n4);
    par(parts, [&](int part) {
        std::vector<float> t(w + 2), ua(W), ub(W);
        for (int y = 2 * (h * part / parts); y < 2 * (h * (part + 1) / parts); y++) {
            const size_t r = (size_t)y * W;
            sraccum::upRow(k.sm, w, h, y, t.data(), ua.data());
            sraccum::upRow(k.sb, w, h, y, t.data(), ub.data());
            const float* __restrict q = k.p.data() + r;
            const float* __restrict a = k.f.data() + r; const float* __restrict b = k.b.data() + r;
            const float* __restrict ca = ua.data(); const float* __restrict cb = ub.data();
            float* __restrict d1 = k.d1.data() + r; float* __restrict d2 = k.d2.data() + r;
            float* __restrict e1 = k.q1.data() + r; float* __restrict e2 = k.q2.data() + r;
            for (int x = 0; x < W; x++) {
                const float fine = a[x] * q[x] + b[x], coarse = ca[x] * q[x] + cb[x];
                d1[x] = q[x] - fine; d2[x] = fine - coarse;
                e1[x] = d1[x] * d1[x]; e2[x] = d2[x] * d2[x];
            }
        }
    });
    box(k.q1, k.q1, k.t, W, H, 2, parts, par);
    box(k.q2, k.q2, k.t, W, H, 5, parts, par);
    // d1 becomes what is added
    spans(n4, parts, par, [&](size_t i, size_t e) {
        auto lift = [](float d, float l) {       // l · tanh(d / l), nearly
            float x = d / l;
            x = x < -3.f ? -3.f : (x > 3.f ? 3.f : x);
            return l * x * (27.f + x * x) / (27.f + 9.f * x * x);
        };
        for (; i < e; i++)
            k.d1[i] = GAIN * (lift(k.d1[i], LIMIT_FINE) * k.q1[i] / (k.q1[i] + n2) +
                              lift(k.d2[i], LIMIT_COARSE) * k.q2[i] / (k.q2[i] + n2));
    });
    if (m != nullptr && s.w == w && s.h == h && s.add.size() == n4) {
        k.v.resize(n4); k.moved.resize(n4);
        spans(n4, parts, par, [&](size_t i, size_t e) { for (; i < e; i++) k.v[i] = k.d1[i] * k.d1[i]; });
        box(k.d1, k.m, k.t, W, H, 2, parts, par);
        box(k.v, k.v, k.t, W, H, 2, parts, par);
        par(parts, [&](int part) {
            std::vector<float> t(W + 4);
            for (int y = 2 * (h * part / parts); y < 2 * (h * (part + 1) / parts); y++) {
                const size_t r = (size_t)y * W;
                srmotion::movedRow(s.add.data(), W, H, 2, *m, y, t.data(), k.moved.data() + r);
                const float* __restrict was = k.moved.data() + r;
                const float* __restrict mu = k.m.data() + r; const float* __restrict sq = k.v.data() + r;
                float* __restrict o = k.d1.data() + r;
                for (int x = 0; x < W; x++) {
                    const float var = sq[x] - mu[x] * mu[x];
                    const float d = 1.6f * std::sqrt(var > 0.f ? var : 0.f) + 0.004f;
                    float c = was[x] > mu[x] - d ? was[x] : mu[x] - d;
                    c = c < mu[x] + d ? c : mu[x] + d;
                    o[x] += (was[x] > srmotion::NONE * 0.5f ? KEEP : 0.f) * (c - o[x]);
                }
            }
        });
    }
    s.w = w; s.h = h; s.add = k.d1;
    par(parts, [&](int part) {
        std::vector<float> t(W + 2), u(W4);
        for (int y = 4 * (h * part / parts); y < 4 * (h * (part + 1) / parts); y++) {
            sraccum::upRow(k.d1, W, H, y, t.data(), u.data());
            const float* __restrict a = u.data();
            float* __restrict o = p + (size_t)y * W4;
            for (int x = 0; x < W4; x++) {
                const float v = o[x] + a[x];
                o[x] = v < 0.f ? 0.f : (v > 1.f ? 1.f : v);
            }
        }
    });
}

}  // namespace srdetail
