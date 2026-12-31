// The Thermal SR picture averaged over time at its own ×4 resolution. A hand never holds still:
// every frame samples the scene at another sub-pixel place and carries other noise (and the
// sensor's fixed pattern on other parts of it), so the network's pictures, each moved onto the
// newest one, average to more detail and less sand than any one of them.
//
//   1. The average ("model") is kept scene-locked in the field's own units, so a gliding display
//      range does not matter. Shrunk back to the sensor's grid it is what the new frame is
//      registered against (v8_align.h for the shift, sr_motion.h for a hand's turn and tilt):
//      errors do not add up from frame to frame, and the sensor's fixed pattern, averaged away in
//      it, cannot hold the estimate back.
//   2. The model is moved there (bicubic) and each pixel is limited to what the new picture has
//      around it (mean ± G·σ of 5×5).
//   3. Where the sensor-size difference between the two is more than noise — something moved by
//      itself, warmed up, or the shutter closed — the model is dropped and starts again there.
//
// No estimate (a flat scene, a jump of over 16 px that no steady pan announced), or the two differ everywhere: the picture
// passes as it is and the model starts again. Rows can be spread over threads ([Par], as v8align::alignBurst).
// Measured with sr_train/scripts/hd_eval.py, on bursts with truth and on recordings.
#pragma once

#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

#include "sr_motion.h"
#include "v8_align.h"

namespace sraccum {

using srmotion::NONE;
using srmotion::movedRow;

struct Params {
    float keep = 0.90f;        // the model's largest share: about the last 19 frames count
    float g = 1.6f;            // clip to mean ± g·σ of the new picture's 5×5 …
    float eps = 0.015f;        // … and this much of the display range more
    float kMove = 2.5f;        // a 3×3 mean this many σ apart starts to count as a change;
    float soft = 1.0f;         // (1 + soft) times that is one for certain
    float ends = 0.05f;        // the share of the display range at either end where it fades out
    // what the sensor measured and the network left out ([detail])
    float keepRes = 0.93f;     // its average's largest share: about the last 27 frames count
    float core = 2.0f;         // Wiener: this much noise variance expected in the average
    float detail = 1.0f;       // share of it added back, 0 = off
    float still = 0.1f;        // none of it while the camera wandered less than this many sensor
    float moved = 0.4f;        // pixels, all of it from here on: see [detail]
    bool fast = true;          // a pan's last step tells where to look for the next one
    bool map = true;           // registered with turn, zoom and tilt (sr_motion.h), not the shift alone
};
constexpr float SIGMA_MIN = 0.0015f;
constexpr int BOX = 2;              // the 5×5's radius
constexpr size_t LARGE = 256 * 192; // a frame of more pixels than this (384×288) has its medians from a sample

struct State {
    int w = 0, h = 0;
    bool have = false;
    std::vector<float> model, moved, pic;  // 4w × 4h, field units
    std::vector<float> n, nn;              // w × h: frames averaged so far
    v8align::Scratch v8;
    v8align::Hist hb;
    std::vector<float> small, diff, box, conf, wl, sorted;
    std::vector<float> res, resMoved, now, wres, e2, e2b;  // 2w × 2h, field units; w × h
    float noise = 0;                       // usual spread of the difference, field units; 0 = not known
    srmotion::Motion m;                    // how the last frame had moved
    float kept = 0;                        // … and its share kept (diagnostics)
    float pan[2] = {};                     // the last shift found, also of a frame that started again
    float at[2] = {}, var[2] = {};         // where the camera points, from its mean over [keepRes]'s frames; the spread
    float wander = 0;                      // 0 = held dead still … 1 = the fixed pattern averages away
    void reset() { have = false; }
};

/** Each 4×4 block's mean, rows [y0, y1) of the w×h [dst]. */
inline void down4(const float* s, int w, float* dst, int y0, int y1) {
    const int W = 4 * w;
    for (int y = y0; y < y1; y++) {
        const float* r = s + (size_t)4 * y * W;
        float* d = dst + (size_t)y * w;
        for (int x = 0; x < w; x++) {
            float a = 0;
            for (int j = 0; j < 4; j++) {
                const float* q = r + (size_t)j * W + 4 * x;
                a += (q[0] + q[1]) + (q[2] + q[3]);
            }
            d[x] = a * (1.f / 16.f);
        }
    }
}

/** 3×3 mean, edge pixels repeated. */
inline void box3(const float* s, int w, int h, float* dst) {
    for (int y = 0; y < h; y++) {
        const float* a = s + (size_t)std::max(0, y - 1) * w;
        const float* b = s + (size_t)y * w;
        const float* c = s + (size_t)std::min(h - 1, y + 1) * w;
        for (int x = 0; x < w; x++) {
            const int l = std::max(0, x - 1), r = std::min(w - 1, x + 1);
            dst[(size_t)y * w + x] = ((a[l] + a[x] + a[r]) + (b[l] + b[x] + b[r]) + (c[l] + c[x] + c[r])) * (1.f / 9.f);
        }
    }
}

/** Between rows [a] and [b] (n long) at [fy], doubled sideways into the 2n of [out], bilinear
 *  about the pixels' middles, edge pixels repeated. [t]: n + 2 to work in. */
inline void upRow(const float* a, const float* b, float fy, int n, float* __restrict t, float* __restrict out) {
    float* __restrict m = t + 1;
    for (int x = 0; x < n; x++) m[x] = a[x] + fy * (b[x] - a[x]);
    m[-1] = m[0]; m[n] = m[n - 1];
    for (int x = 0; x < n; x++) {
        out[2 * x] = 0.75f * m[x] + 0.25f * m[x - 1];
        out[2 * x + 1] = 0.75f * m[x] + 0.25f * m[x + 1];
    }
}

/** Row [y] of [v] (n × rows) doubled in both directions. */
inline void upRow(const std::vector<float>& v, int n, int rows, int y, float* t, float* out) {
    const int ya = std::max((y - 1) >> 1, 0), yb = y > 0 ? std::min(ya + 1, rows - 1) : 0;
    upRow(v.data() + (size_t)ya * n, v.data() + (size_t)yb * n, (y & 1) ? 0.25f : 0.75f, n, t, out);
}

/**
 * The scene's own faint texture — grass, bark, a wall's — that the network took for noise and
 * smoothed away. What it left out of this frame is the field minus its picture shrunk back to
 * the sensor's grid: mostly noise, but averaged along with the scene's movement (at twice the
 * sensor's grid) the noise and the sensor's fixed pattern go and what belongs to the scene stays.
 * Added to [pic] by a Wiener share: all of it where the average holds clearly more than the noise
 * left in it, nothing on a plain surface. A camera held dead still sees its own fixed pattern at
 * the same places of the scene all the time, and nothing tells the two apart: no detail then
 * (synthetic scenes: up to −0.8 dB still, +0.3 to +0.8 dB once it wanders by half a pixel).
 * [s].pic is the frame's own picture, [s].wres the average's share per pixel, [share] of it all.
 */
template <class Par>
void detail(State& s, float* pic, const float* field, int w, int h, float lo, float hi, const Params& P,
            float share, int parts, Par&& par) {
    const size_t n = (size_t)w * h;
    const int W2 = 2 * w, H2 = 2 * h, W = 4 * w;
    const float span = std::max(hi - lo, 1e-6f), inv = 1.f / span;
    s.now.resize(n); s.resMoved.resize(4 * n); s.e2.resize(n); s.e2b.resize(n);
    par(parts, [&](int k) {
        const int y0 = h * k / parts, y1 = h * (k + 1) / parts;
        down4(s.pic.data(), w, s.now.data(), y0, y1);
        for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; i++) {
            const float f = field[i], d = f * span + lo - s.now[i];
            s.now[i] = f > 0.001f && f < 0.999f ? d : 0.f;          // at an end of the range: not known
        }
        std::vector<float> tmp(W2 + 4);
        for (int y = 2 * y0; y < 2 * y1; y++)
            movedRow(s.res.data(), W2, H2, 2, s.m, y, tmp.data(), s.resMoved.data() + (size_t)y * W2);
    });
    // the noise of one frame's share (every third pixel says it as well as all)
    s.sorted.resize(n / 3);
    for (size_t i = 0; i < n / 3; i++) s.sorted[i] = std::fabs(s.now[3 * i]);
    std::nth_element(s.sorted.begin(), s.sorted.begin() + n / 6, s.sorted.end());
    const float sd = 1.4826f * s.sorted[n / 6], var = sd * sd, lim = 4 * sd;
    par(parts, [&](int k) {
        const int y0 = h * k / parts, y1 = h * (k + 1) / parts;
        std::vector<float> t(w + 2), r(W2), u(W2);
        for (int y = 2 * y0; y < 2 * y1; y++) {
            upRow(s.now, w, h, y, t.data(), r.data());
            upRow(s.wres, w, h, y, t.data(), u.data());
            const float* __restrict m = s.resMoved.data() + (size_t)y * W2;
            const float* __restrict rr = r.data();
            const float* __restrict ur = u.data();
            float* __restrict o = s.res.data() + (size_t)y * W2;
            for (int x = 0; x < W2; x++) {
                float v = rr[x] > -lim ? rr[x] : -lim;
                v = v < lim ? v : lim;
                o[x] = v + (m[x] > NONE * 0.5f ? ur[x] : 0.f) * (m[x] - v);
            }
        }
        for (int y = y0; y < y1; y++) {
            const float* a = s.res.data() + (size_t)(2 * y) * W2;
            const float* b = a + W2;
            float* e = s.e2.data() + (size_t)y * w;
            for (int x = 0; x < w; x++)
                e[x] = 0.25f * (a[2 * x] * a[2 * x] + a[2 * x + 1] * a[2 * x + 1] +
                                b[2 * x] * b[2 * x] + b[2 * x + 1] * b[2 * x + 1]);
        }
    });
    box3(s.e2.data(), w, h, s.e2b.data()); box3(s.e2b.data(), w, h, s.e2.data());
    for (size_t i = 0; i < n; i++) {
        const float k = s.wres[i], left = var * (1 - k) / (1 + k) * 0.5f;      // ×½: interpolated
        s.e2b[i] = share * inv * std::max(0.f, 1.f - P.core * left / std::max(s.e2[i], 1e-12f));
    }
    // its share of the average, in the picture's units ([s].resMoved has served), then doubled on to it
    par(parts, [&](int k) {
        std::vector<float> t(w + 2), u(W2);
        for (int y = 2 * (h * k / parts); y < 2 * (h * (k + 1) / parts); y++) {
            upRow(s.e2b, w, h, y, t.data(), u.data());
            const float* __restrict r = s.res.data() + (size_t)y * W2;
            float* __restrict o = s.resMoved.data() + (size_t)y * W2;
            const float* __restrict ur = u.data();
            for (int x = 0; x < W2; x++) o[x] = ur[x] * r[x];
        }
    });
    par(parts, [&](int k) {
        std::vector<float> t(W2 + 2), d(W);
        for (int y = 4 * (h * k / parts); y < 4 * (h * (k + 1) / parts); y++) {
            upRow(s.resMoved, W2, H2, y, t.data(), d.data());
            const float* __restrict q = d.data();
            float* __restrict o = pic + (size_t)y * W;
            for (int x = 0; x < W; x++) {
                const float v = o[x] + q[x];
                o[x] = v < 0.f ? 0.f : (v > 1.f ? 1.f : v);
            }
        }
    });
}

/**
 * What the average brings to a frame, before the network has drawn it: [s].moved the model on the
 * frame's place, [s].wl / wres its share per pixel, [s].n the frames averaged there, this one
 * included. false: nothing (the model starts again with this frame). [blend] is the other half.
 * field  w×h, the frame's field (0..1 on [lo, hi]) the shift is measured on: as raw as there is
 * calm   w×h, the field (0..1) for the change test: its denoised form, or [field] again
 * par    runs par(parts, fn), fn(0 .. parts−1), on as many threads as it likes
 */
template <class Par = v8align::Serial>
bool recall(State& s, const float* field, const float* calm, int w, int h, float lo, float hi,
            const Params& P = Params(), int parts = 4, Par&& par = Par()) {
    const size_t n = (size_t)w * h;
    const int W = 4 * w, H = 4 * h;
    const float span = std::max(hi - lo, 1e-6f), inv = 1.f / span;
    if (!s.have || s.w != w || s.h != h) return false;

    s.small.resize(n);
    par(parts, [&](int k) { down4(s.model.data(), w, s.small.data(), h * k / parts, h * (k + 1) / parts); });
    for (float& v : s.small) v = std::min(std::max((v - lo) * inv, 0.f), 1.f);
    s.m = {};
    if (!v8align::setCurrent(field, w, h, s.v8) ||
        !v8align::estimateAgainst(s.small.data(), s.v8, s.hb, s.m.dx, s.m.dy, P.fast ? s.pan : nullptr)) {
        s.pan[0] = s.pan[1] = 0;
        return false;
    }
    s.pan[0] = s.m.dx; s.pan[1] = s.m.dy;
    if (P.map) srmotion::refine(s.v8, s.small.data(), s.hb, s.m, parts, par);

    // the model on the new frame's place, and its sensor-size mean against the new field
    s.moved.resize(16 * n);
    s.diff.resize(n); s.box.resize(n);
    par(parts, [&](int k) {
        const int y0 = h * k / parts, y1 = h * (k + 1) / parts;
        std::vector<float> tmp(W + 4);
        for (int y = 4 * y0; y < 4 * y1; y++)
            movedRow(s.model.data(), W, H, 4, s.m, y, tmp.data(), s.moved.data() + (size_t)y * W);
        for (int y = y0; y < y1; y++) for (int x = 0; x < w; x++) {
            float a = 0, least = 0;
            for (int j = 0; j < 4; j++) {
                const float* q = s.moved.data() + (size_t)(4 * y + j) * W + 4 * x;
                a += (q[0] + q[1]) + (q[2] + q[3]);
                least = std::min(least, std::min(std::min(q[0], q[1]), std::min(q[2], q[3])));
            }
            const float m = std::min(std::max((a * (1.f / 16.f) - lo) * inv, 0.f), 1.f);
            s.diff[(size_t)y * w + x] = least <= NONE ? 0.f : calm[(size_t)y * w + x] - m;
        }
    });
    box3(s.diff.data(), w, h, s.box.data());
    // (of a large frame every third pixel, which says it as well)
    const size_t each = n > LARGE ? 3 : 1, m = n / each;
    s.sorted.resize(m);
    for (size_t i = 0; i < m; i++) s.sorted[i] = s.box[each * i];
    const auto mid = s.sorted.begin() + m / 2;
    std::nth_element(s.sorted.begin(), mid, s.sorted.end());
    const float med = *mid;
    for (size_t i = 0; i < m; i++) s.sorted[i] = std::fabs(s.box[each * i] - med);
    std::nth_element(s.sorted.begin(), mid, s.sorted.end());
    const float mad = 1.4826f * *mid;
    // far more than usual, all over: the shift is wrong (a fast pan, another scene) or the whole
    // picture changed. The usual level follows, so a noisier scene is taken for one soon.
    const float usual = s.noise * inv;
    if (s.noise > 0 && mad > 2.5f * usual + 2 * SIGMA_MIN) { s.noise *= 1.5f; return false; }
    s.noise = s.noise > 0 ? s.noise + (mad * span < s.noise ? 0.3f : 0.1f) * (mad * span - s.noise) : mad * span;
    const float q = 1.f / (P.kMove * (mad + SIGMA_MIN));
    s.conf.resize(n); s.wl.resize(n); s.nn.resize(n); s.wres.resize(n);
    for (size_t i = 0; i < n; i++)
        s.conf[i] = std::min(std::max((1.f + P.soft - std::fabs(s.box[i]) * q) / P.soft, 0.f), 1.f);
    // the least trust around each pixel; how many frames the model has there, moved along
    std::vector<double> keptOf(parts);
    par(parts, [&](int k) {
    const int first = h * k / parts, end = h * (k + 1) / parts;
    std::vector<float> least(w + 2);
    float* down = least.data() + 1;            // the least of three rows, per column
    double kept = 0;
    for (int y = first; y < end; y++) {
        const float* r0 = s.conf.data() + (size_t)std::max(0, y - 1) * w;
        const float* r1 = s.conf.data() + (size_t)y * w;
        const float* r2 = s.conf.data() + (size_t)std::min(h - 1, y + 1) * w;
        for (int x = 0; x < w; x++) down[x] = std::min(std::min(r0[x], r1[x]), r2[x]);
        down[-1] = down[0]; down[w] = down[w - 1];
    for (int x = 0; x < w; x++) {
        const float ox = x + 0.5f - 0.5f * w, oy = y + 0.5f - 0.5f * h;        // from the middle
        const float c = std::min(1.f, std::min(std::min(down[x - 1], down[x]), down[x + 1]));
        const int xs = (int)std::floor(x + 0.5f + s.m.dx + s.m.xx * ox + s.m.xy * oy);
        const int ys = (int)std::floor(y + 0.5f + s.m.dy + s.m.yx * ox + s.m.yy * oy);
        const float had = xs >= 0 && xs < w && ys >= 0 && ys < h ? s.n[(size_t)ys * w + xs] : 0.f;
        const float now = std::min(had * c, 64.f) + 1.f;
        s.nn[(size_t)y * w + x] = now;
        s.wl[(size_t)y * w + x] = c > 0 ? std::min(P.keep, 1.f - 1.f / now) : 0.f;
        s.wres[(size_t)y * w + x] = c > 0 ? std::min(P.keepRes, 1.f - 1.f / now) : 0.f;
        kept += c;
    }
    }
    keptOf[k] = kept;
    });
    double kept = 0;
    for (double k : keptOf) kept += k;
    s.n.swap(s.nn);
    s.kept = (float)(kept / (double)n);
    return true;
}

/**
 * The network's picture joins the average [recall] has moved to its place.
 * pic    4w×4h in and out: the picture after the range guard, 0..1 on [lo, hi]
 * have   what [recall] returned for this frame; false: the model starts again with it
 * the rest as [recall]'s
 */
template <class Par = v8align::Serial>
bool blend(State& s, float* pic, const float* field, int w, int h, float lo, float hi, bool have,
           const Params& P = Params(), int parts = 4, Par&& par = Par()) {
    const size_t n = (size_t)w * h;
    const int W = 4 * w, H = 4 * h;
    const float span = std::max(hi - lo, 1e-6f), inv = 1.f / span;
    if (!have) {
        s.w = w; s.h = h; s.have = true; s.kept = 0;
        s.model.resize(16 * n);
        for (size_t i = 0; i < 16 * n; i++) s.model[i] = pic[i] * span + lo;
        s.n.assign(n, 1.f);
        s.res.assign(4 * n, 0.f);
        s.at[0] = s.at[1] = s.var[0] = s.var[1] = s.wander = 0;
        return false;
    }
    s.pic.resize(16 * n);
    par(parts, [&](int k) {
        const size_t i0 = (size_t)4 * (h * k / parts) * W, i1 = (size_t)4 * (h * (k + 1) / parts) * W;
        for (size_t i = i0; i < i1; i++) s.pic[i] = pic[i] * span + lo;
    });

    // the picture: the moved model limited to the new picture's 5×5, mixed in by its weight, less
    // and less towards the ends of the display range: a pixel at one stays there, as beyond it the
    // model knows only where an earlier frame's range ended. Plain loops over whole rows: the
    // compiler vectorises them.
    par(parts, [&](int k) {
        const int y0 = 4 * (h * k / parts), y1 = 4 * (h * (k + 1) / parts);
        const float ep = P.eps * span, g = P.g, fade = inv / P.ends;
        auto row = [&](int y) { return s.pic.data() + (size_t)std::min(std::max(y, 0), H - 1) * W; };
        // each column's sum and sum of squares over the 5 rows, about [lo] (small numbers)
        std::vector<float> c1(W + 2 * BOX), c2(W + 2 * BOX), wr(w), ww(W), muB(W), dB(W);
        float* __restrict a1 = c1.data() + BOX;
        float* __restrict a2 = c2.data() + BOX;
        float* __restrict mu = muB.data();
        float* __restrict dv = dB.data();
        float* __restrict wt = ww.data();
        for (int y = y0; y < y1; y++) {
            const float* r0 = row(y - 2); const float* r1 = row(y - 1); const float* r2 = row(y);
            const float* r3 = row(y + 1); const float* r4 = row(y + 2);
            for (int x = 0; x < W; x++) {
                const float v0 = r0[x] - lo, v1 = r1[x] - lo, v2 = r2[x] - lo, v3 = r3[x] - lo, v4 = r4[x] - lo;
                a1[x] = v0 + v1 + v2 + v3 + v4;
                a2[x] = v0 * v0 + v1 * v1 + v2 * v2 + v3 * v3 + v4 * v4;
            }
            for (int i = 1; i <= BOX; i++) {
                a1[-i] = a1[0]; a1[W - 1 + i] = a1[W - 1]; a2[-i] = a2[0]; a2[W - 1 + i] = a2[W - 1];
            }
            for (int x = 0; x < W; x++) {
                const float m = (a1[x - 2] + a1[x - 1] + a1[x] + a1[x + 1] + a1[x + 2]) * 0.04f;
                const float q = (a2[x - 2] + a2[x - 1] + a2[x] + a2[x + 1] + a2[x + 2]) * 0.04f - m * m;
                mu[x] = lo + m;
                dv[x] = g * std::sqrt(q > 0.f ? q : 0.f) + ep;
            }
            // the weight, bilinear between sensor pixels as the range guard's taps
            int ya, yb; float fy;
            srcore::tap4(y, h, ya, yb, fy);
            const float* wa = s.wl.data() + (size_t)ya * w;
            const float* wb = s.wl.data() + (size_t)yb * w;
            for (int x = 0; x < w; x++) wr[x] = wa[x] + fy * (wb[x] - wa[x]);
            wt[0] = wt[1] = wr[0]; wt[W - 2] = wt[W - 1] = wr[w - 1];
            for (int x = 0; x + 1 < w; x++) {
                const float u = wr[x], du = wr[x + 1] - u;
                float* t = wt + 4 * x + 2;
                t[0] = u + 0.125f * du; t[1] = u + 0.375f * du; t[2] = u + 0.625f * du; t[3] = u + 0.875f * du;
            }
            const float* __restrict m = s.moved.data() + (size_t)y * W;
            const float* __restrict o = r2;
            float* __restrict md = s.model.data() + (size_t)y * W;
            float* __restrict out = pic + (size_t)y * W;
            for (int x = 0; x < W; x++) {
                const float lo5 = mu[x] - dv[x], hi5 = mu[x] + dv[x];
                float c = m[x] > lo5 ? m[x] : lo5;
                c = c < hi5 ? c : hi5;
                float end = (o[x] - lo < hi - o[x] ? o[x] - lo : hi - o[x]) * fade;
                end = end < 1.f ? (end > 0.f ? end : 0.f) : 1.f;
                const float use = m[x] > NONE * 0.5f ? wt[x] * end : 0.f;
                const float v = o[x] + use * (c - o[x]);
                md[x] = v;
                const float n01 = (v - lo) * inv;
                out[x] = n01 < 0.f ? 0.f : (n01 > 1.f ? 1.f : n01);
            }
        }
    });
    const float step[2] = {s.m.dx, s.m.dy}, now = 1 - P.keepRes;
    for (int i = 0; i < 2; i++) {
        const float d = s.at[i] + step[i];
        s.var[i] = P.keepRes * (s.var[i] + now * d * d);
        s.at[i] = P.keepRes * d;
    }
    s.wander = std::min(std::max((std::sqrt(s.var[0] + s.var[1]) - P.still) / (P.moved - P.still), 0.f), 1.f);
    if (P.detail > 0) detail(s, pic, field, w, h, lo, hi, P, P.detail * s.wander, parts, par);
    return true;
}

/** [recall] and [blend] at once, for a network that does not look at the average. */
template <class Par = v8align::Serial>
bool accumulate(State& s, float* pic, const float* field, const float* calm, int w, int h, float lo, float hi,
                const Params& P = Params(), int parts = 4, Par&& par = Par()) {
    const bool have = recall(s, field, calm, w, h, lo, hi, P, parts, par);
    return blend(s, pic, field, w, h, lo, hi, have, P, parts, par);
}

/** A v9 network (sr_train/PLAN_V9.md) sees the average: STATE more input planes, w×h each. The
 *  first 16 are what it holds in each sensor pixel's 4×4 (row by row), less [lead] (w×h, 0..1:
 *  the network's first plane), 0 where it has nothing; the last is 1 − 1/n, n frames averaged. */
constexpr int STATE = 17;
static_assert(STATE == 17 && v8align::stateOf(3) == STATE, "v8_align.h and NcnnUpscaler.kt have it too");
/** … and is trained for this as [Params::keep]. */
constexpr float KEEP_V9 = 0.80f;

/** Those planes after [recall] ([have]: its answer): plane c of pixel i goes to dst[c·cs + i·ps]. */
template <class Par = v8align::Serial>
void statePlanes(const State& s, bool have, const float* lead, int w, int h, float lo, float hi,
                 float* dst, size_t cs, size_t ps, int parts = 4, Par&& par = Par()) {
    const size_t n = (size_t)w * h;
    const int W = 4 * w;
    const float inv = 1.f / std::max(hi - lo, 1e-6f);
    if (!have) {
        for (int c = 0; c < STATE; c++) for (size_t i = 0; i < n; i++) dst[c * cs + i * ps] = 0.f;
        return;
    }
    auto on = [&](int x, int y) {
        return s.wl[(size_t)std::min(std::max(y, 0), h - 1) * w + std::min(std::max(x, 0), w - 1)] > 0;
    };
    par(parts, [&](int part) {
    for (int y = h * part / parts; y < h * (part + 1) / parts; y++) for (int x = 0; x < w; x++) {
        const size_t i = (size_t)y * w + x;
        const float* m = s.moved.data() + (size_t)4 * y * W + 4 * x;
        // used in all 16 places: the model reaches there, and its share (bilinear) is not 0
        bool use = on(x, y);
        if (!use) {
            use = true;
            for (int b = -1; b <= 1 && use; b += 2) for (int a = -1; a <= 1; a += 2)
                use = use && (on(x + a, y) || on(x, y + b) || on(x + a, y + b));
        }
        for (int j = 0; j < 4 && use; j++) for (int k = 0; k < 4; k++) use = use && m[(size_t)j * W + k] > NONE * 0.5f;
        const float l = lead[i];
        float* d = dst + i * ps;
        for (int j = 0; j < 4; j++) {
            float v[4];
            const float* q = m + (size_t)j * W;
            for (int k = 0; k < 4; k++) v[k] = use ? std::min(std::max((q[k] - lo) * inv, 0.f), 1.f) - l : 0.f;
            for (int k = 0; k < 4; k++) d[(4 * j + k) * cs] = v[k];
        }
        d[16 * cs] = 1.f - 1.f / s.n[i];
    }
    });
}

}  // namespace sraccum
