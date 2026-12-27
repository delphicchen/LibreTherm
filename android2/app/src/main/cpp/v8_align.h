// v8 multi-frame SR input (sr_train/PLAN_V8.md): each history frame moved onto the current one.
// A port of sr_train/scripts/v8_shift.py, which was checked against truth on synthetic bursts and
// against OpenCV's DIS flow on real .mgt captures (same SR result as DIS alignment).
//
// The global shift d of a history frame: hist(p + d) ≈ cur(p) (the sign the training uses).
//   1. pyramid 1, 1/2, 1/4 by 2×2 box means
//   2. whole-pixel search at 1/4 (±R), zero-mean SAD over the overlap
//   3. Lucas–Kanade per level on (dx, dy, c), hist(p + d) ≈ cur(p) + c (c: a jump of the whole
//      scene, e.g. the shutter), the current frame's gradient, Huber weights against movers
// The frame is then moved by whole pixels only (no resampling: its own sub-pixel samples are
// what the network combines) and the remainder (−0.5…0.5 px, x then y) goes to the network as
// two constant planes. A frame the estimate refuses (flat scene, > 16 px) is replaced by the
// current one with zero planes — what the network saw for a duplicated frame in training.
// The history frames are independent of one another: [alignBurst] can run them in parallel, each
// with its own buffers ([Hist]). The Lucas–Kanade sums run 4 pixels at a time (GCC / Clang vector
// extensions: NEON, SSE) — a different summation order, so a shift differs from the plain
// per-pixel code's (V8_ALIGN_SCALAR) in its last bits (desktop/native/tests: v8_align_test).
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

#include "sr_core.h"

#if defined(__GNUC__) && !defined(V8_ALIGN_SCALAR)
#define V8_ALIGN_VEC 1
#endif

namespace v8align {

constexpr int R = 4;              // whole-pixel search at 1/4 resolution: ±16 px
constexpr float HUBER = 0.03f;    // display scale (0..1)
constexpr float MIN_LAM = 2e-5f;  // smallest eigenvalue of the gradient matrix, per pixel
constexpr int ITERS[3] = {6, 4, 4};   // full, 1/2, 1/4

/** One level of the current frame's pyramid, with its gradients ([sat]: the coarsest level's
 *  summed-area table, for [intSearch]). */
struct Level { std::vector<float> a, gx, gy; std::vector<double> sat; int w = 0, h = 0; };

/** One history frame's own buffers: its pyramid (level 0 is the frame itself) and scratch. */
struct Hist { std::vector<float> b1, b2, diff, tmp; std::vector<double> sat; };

/** Summed-area table of a w×h plane, (w+1)×(h+1): sat[y][x] = the sum over [0, x)×[0, y). Sums of
 *  these display-scale values (0..1, a few thousand of them) stay exact in double, so a
 *  rectangle's sum is the plain loop's to the bit. */
inline void summedArea(const float* p, int w, int h, std::vector<double>& sat) {
    const size_t W = (size_t)w + 1;
    sat.assign(W * (h + 1), 0.0);
    for (int y = 0; y < h; y++) {
        double row = 0;
        for (int x = 0; x < w; x++) {
            row += p[(size_t)y * w + x];
            sat[(y + 1) * W + x + 1] = sat[y * W + x + 1] + row;
        }
    }
}

inline double rectSum(const std::vector<double>& sat, int w, int x0, int y0, int x1, int y1) {
    const size_t W = (size_t)w + 1;
    return sat[y1 * W + x1] - sat[y0 * W + x1] - sat[y1 * W + x0] + sat[y0 * W + x0];
}

#ifdef V8_ALIGN_VEC
typedef float f32x4 __attribute__((vector_size(16)));
typedef int32_t i32x4 __attribute__((vector_size(16)));
typedef double f64x4 __attribute__((vector_size(32)));
inline f32x4 load4(const float* p) { f32x4 v; std::memcpy(&v, p, sizeof v); return v; }
inline float sum4(f32x4 v) { return (v[0] + v[1]) + (v[2] + v[3]); }
inline f32x4 abs4(f32x4 v) { return (f32x4)((i32x4)v & 0x7fffffff); }
#endif

inline void down2(const float* s, int w, int h, std::vector<float>& d, int& dw, int& dh) {
    dw = w / 2; dh = h / 2;
    d.resize((size_t)dw * dh);
    for (int y = 0; y < dh; y++) {
        const float* r0 = s + (size_t)(2 * y) * w;
        const float* r1 = r0 + w;
        for (int x = 0; x < dw; x++)
            d[(size_t)y * dw + x] = 0.25f * (r0[2 * x] + r0[2 * x + 1] + r1[2 * x] + r1[2 * x + 1]);
    }
}

/** Whole-pixel shift at the coarsest level, ±R about ([cx], [cy]): zero-mean SAD over the overlap.
 *  [satB]: [b]'s summed-area table (the vector build takes the overlap's means from them).
 *  Returns what is left per pixel there. */
inline float intSearch(const Level& L, const float* b, const std::vector<double>& satB, float& dx, float& dy,
                       int cx = 0, int cy = 0) {
    const int w = L.w, h = L.h;
#ifdef V8_ALIGN_VEC
    // The plain loop's choice, faster: the means from the summed-area tables (the same sums),
    // the SAD 4 pixels at a time into double row sums (exact, as the means), and a shift given
    // up once its partial SAD can no longer beat the best (its terms are never negative).
    float best = INFINITY; int bx = cx, by = cy;
    for (int sy = cy - R; sy <= cy + R; sy++) {
        for (int sx = cx - R; sx <= cx + R; sx++) {
            const int hh = h - std::abs(sy), ww = w - std::abs(sx);
            if (hh < h / 2 || ww < w / 2) continue;
            const int ya = std::max(0, -sy), yb = std::max(0, sy);
            const int xa = std::max(0, -sx), xb = std::max(0, sx);
            const double ma = rectSum(L.sat, w, xa, ya, xa + ww, ya + hh);
            const double mb = rectSum(satB, w, xb, yb, xb + ww, yb + hh);
            const float cnt = (float)hh * ww;
            const float d0 = (float)(mb - ma) / cnt;
            double e = 0;
            bool lost = false;
            for (int y = 0; y < hh && !lost; y++) {
                const float* br = b + (size_t)(yb + y) * w + xb;
                const float* ar = L.a.data() + (size_t)(ya + y) * w + xa;
                f64x4 acc{};
                int x = 0;
                for (; x + 4 <= ww; x += 4)
                    acc += __builtin_convertvector(abs4(load4(br + x) - load4(ar + x) - d0), f64x4);
                double row = (acc[0] + acc[1]) + (acc[2] + acc[3]);
                for (; x < ww; x++) row += std::fabs(br[x] - ar[x] - d0);
                e += row;
                lost = (float)(e / cnt) >= best;
            }
            if (lost) continue;
            const float ef = (float)(e / cnt);
            if (ef < best) { best = ef; bx = sx; by = sy; }
        }
    }
    dx = (float)bx; dy = (float)by;
    return best;
#else
    float best = INFINITY; int bx = cx, by = cy;
    for (int sy = cy - R; sy <= cy + R; sy++) {
        for (int sx = cx - R; sx <= cx + R; sx++) {
            const int hh = h - std::abs(sy), ww = w - std::abs(sx);
            if (hh < h / 2 || ww < w / 2) continue;
            const int ya = std::max(0, -sy), yb = std::max(0, sy);
            const int xa = std::max(0, -sx), xb = std::max(0, sx);
            double ma = 0, mb = 0;
            for (int y = 0; y < hh; y++)
                for (int x = 0; x < ww; x++) {
                    ma += L.a[(size_t)(ya + y) * w + xa + x];
                    mb += b[(size_t)(yb + y) * w + xb + x];
                }
            const float cnt = (float)hh * ww;
            const float d0 = (float)(mb - ma) / cnt;
            double e = 0;
            for (int y = 0; y < hh; y++)
                for (int x = 0; x < ww; x++)
                    e += std::fabs(b[(size_t)(yb + y) * w + xb + x] - L.a[(size_t)(ya + y) * w + xa + x] - d0);
            const float ef = (float)(e / cnt);
            if (ef < best) { best = ef; bx = sx; by = sy; }
        }
    }
    dx = (float)bx; dy = (float)by;
    return best;
#endif
}

/** Lucas–Kanade on (dx, dy, c) at one level, [b] the history frame at that level; returns the gradient matrix' smallest eigenvalue per
 *  pixel of the last iteration (0 if it could not be solved). The shift is the same for every
 *  pixel, so the bilinear weights are constants and the valid pixels a rectangle. */
inline float lk(const Level& L, const float* b, float& dx, float& dy, float& c, int iters) {
    const int w = L.w, h = L.h, m = 2;
    float lam = 0;
    for (int it = 0; it < iters; it++) {
        const int ix = (int)std::floor(dx), iy = (int)std::floor(dy);
        const float fx = dx - ix, fy = dy - iy;
        const float w00 = (1 - fx) * (1 - fy), w01 = fx * (1 - fy), w10 = (1 - fx) * fy, w11 = fx * fy;
        // p and p + d both at least m inside
        const int x0 = std::max(m, (int)std::ceil(m - dx)), x1 = std::min(w - 1 - m, (int)std::floor(w - 1 - m - dx));
        const int y0 = std::max(m, (int)std::ceil(m - dy)), y1 = std::min(h - 1 - m, (int)std::floor(h - 1 - m - dy));
        if (x1 - x0 < 4 || y1 - y0 < 4) return 0;
        double H[3][3] = {}, g[3] = {};
        for (int y = y0; y <= y1; y++) {
            float h00 = 0, h01 = 0, h02 = 0, h11 = 0, h12 = 0, h22 = 0, g0 = 0, g1 = 0, g2 = 0;
            const float* ar = L.a.data() + (size_t)y * w;
            const float* gxr = L.gx.data() + (size_t)y * w;
            const float* gyr = L.gy.data() + (size_t)y * w;
            const float* b0 = b + (size_t)(y + iy) * w + ix;
            const float* b1 = b0 + w;
            int x = x0;
#ifdef V8_ALIGN_VEC
            {
                f32x4 v00{}, v01{}, v02{}, v11{}, v12{}, v22{}, u0{}, u1{}, u2{};
                for (; x + 3 <= x1; x += 4) {
                    const f32x4 bv = load4(b0 + x) * w00 + load4(b0 + x + 1) * w01 +
                                     load4(b1 + x) * w10 + load4(b1 + x + 1) * w11;
                    const f32x4 r = bv - c - load4(ar + x);
                    const f32x4 ab = abs4(r);
                    const i32x4 big = ab > HUBER;
                    // HUBER / ab where |r| > HUBER, else 1 (the division's other lanes unused)
                    const f32x4 wt = (f32x4)((big & (i32x4)(HUBER / ab)) | (~big & (i32x4)((f32x4){} + 1.0f)));
                    const f32x4 j0 = load4(gxr + x), j1 = load4(gyr + x);
                    const f32x4 wj0 = wt * j0, wj1 = wt * j1;
                    v00 += wj0 * j0; v01 += wj0 * j1; v02 -= wj0;
                    v11 += wj1 * j1; v12 -= wj1; v22 += wt;
                    u0 += wj0 * r; u1 += wj1 * r; u2 -= wt * r;
                }
                h00 = sum4(v00); h01 = sum4(v01); h02 = sum4(v02); h11 = sum4(v11); h12 = sum4(v12);
                h22 = sum4(v22); g0 = sum4(u0); g1 = sum4(u1); g2 = sum4(u2);
            }
#endif
            for (; x <= x1; x++) {
                const float bv = b0[x] * w00 + b0[x + 1] * w01 + b1[x] * w10 + b1[x + 1] * w11;
                const float r = bv - c - ar[x];
                const float ab = std::fabs(r);
                const float wt = ab > HUBER ? HUBER / ab : 1.0f;
                const float j0 = gxr[x], j1 = gyr[x];        // ∂r/∂(dx, dy, c) = (gx, gy, −1)
                const float wj0 = wt * j0, wj1 = wt * j1;
                h00 += wj0 * j0; h01 += wj0 * j1; h02 -= wj0;
                h11 += wj1 * j1; h12 -= wj1; h22 += wt;
                g0 += wj0 * r; g1 += wj1 * r; g2 -= wt * r;
            }
            H[0][0] += h00; H[0][1] += h01; H[0][2] += h02; H[1][1] += h11; H[1][2] += h12; H[2][2] += h22;
            g[0] += g0; g[1] += g1; g[2] += g2;
        }
        const int cnt = (x1 - x0 + 1) * (y1 - y0 + 1);
        H[1][0] = H[0][1]; H[2][0] = H[0][2]; H[2][1] = H[1][2];
        // 3×3 solve, Cramer's rule
        const double det = H[0][0] * (H[1][1] * H[2][2] - H[1][2] * H[2][1])
                         - H[0][1] * (H[1][0] * H[2][2] - H[1][2] * H[2][0])
                         + H[0][2] * (H[1][0] * H[2][1] - H[1][1] * H[2][0]);
        if (std::fabs(det) < 1e-18) return 0;
        double st[3];
        for (int k = 0; k < 3; k++) {
            double M[3][3];
            for (int r = 0; r < 3; r++)
                for (int q = 0; q < 3; q++) M[r][q] = q == k ? g[r] : H[r][q];
            const double dk = M[0][0] * (M[1][1] * M[2][2] - M[1][2] * M[2][1])
                            - M[0][1] * (M[1][0] * M[2][2] - M[1][2] * M[2][0])
                            + M[0][2] * (M[1][0] * M[2][1] - M[1][1] * M[2][0]);
            st[k] = -dk / det;
        }
        dx += (float)st[0]; dy += (float)st[1]; c += (float)st[2];
        const double a = H[0][0], b = H[0][1], d = H[1][1];
        lam = (float)(((a + d) / 2 - std::sqrt((a - d) * (a - d) / 4 + b * b)) / cnt);
        if (std::fabs(st[0]) < 1e-3 && std::fabs(st[1]) < 1e-3) break;
    }
    return lam;
}

struct Scratch { Level lv[3]; std::vector<Hist> hist; };

inline void gradients(Level& L) {
    const int w = L.w, h = L.h;
    L.gx.assign((size_t)w * h, 0.f); L.gy.assign((size_t)w * h, 0.f);
    for (int y = 0; y < h; y++)
        for (int x = 1; x < w - 1; x++) L.gx[(size_t)y * w + x] = 0.5f * (L.a[(size_t)y * w + x + 1] - L.a[(size_t)y * w + x - 1]);
    for (int y = 1; y < h - 1; y++)
        for (int x = 0; x < w; x++) L.gy[(size_t)y * w + x] = 0.5f * (L.a[(size_t)(y + 1) * w + x] - L.a[(size_t)(y - 1) * w + x]);
}

/** The current frame's pyramid and gradients (once per burst: every history frame is compared
 *  with it). */
inline bool setCurrent(const float* cur, int w, int h, Scratch& s) {
    if (w < 32 || h < 32) return false;
    s.lv[0].w = w; s.lv[0].h = h;
    s.lv[0].a.assign(cur, cur + (size_t)w * h);
    for (int l = 1; l < 3; l++) down2(s.lv[l - 1].a.data(), s.lv[l - 1].w, s.lv[l - 1].h, s.lv[l].a, s.lv[l].w, s.lv[l].h);
    for (auto& L : s.lv) gradients(L);
    summedArea(s.lv[2].a.data(), s.lv[2].w, s.lv[2].h, s.lv[2].sat);
    return true;
}

/** d with hist(p + d) ≈ cur(p) for the frame [setCurrent] took, both on the display scale (0..1);
 *  false = not trustworthy. [s] is only read (frames may run at once), [hb] the frame's own.
 *  [guess]: the last d of a steady pan; the search then looks around it too, and further. */
inline bool estimateAgainst(const float* hist, const Scratch& s, Hist& hb, float& dx, float& dy,
                            const float* guess = nullptr) {
    int dw, dh;
    down2(hist, s.lv[0].w, s.lv[0].h, hb.b1, dw, dh);
    down2(hb.b1.data(), s.lv[1].w, s.lv[1].h, hb.b2, dw, dh);
    const float* bl[3] = {hist, hb.b1.data(), hb.b2.data()};
    summedArea(bl[2], s.lv[2].w, s.lv[2].h, hb.sat);
    float lim = 4.0f * (R + 1);
    const float cost = intSearch(s.lv[2], bl[2], hb.sat, dx, dy);
    if (guess && std::max(std::fabs(guess[0]), std::fabs(guess[1])) > 2.0f * R) {
        const int cx = (int)std::lround(guess[0] / 4), cy = (int)std::lround(guess[1] / 4);
        float gx, gy;
        if (intSearch(s.lv[2], bl[2], hb.sat, gx, gy, cx, cy) < cost) { dx = gx; dy = gy; }
        lim = 4.0f * (std::max(std::abs(cx), std::abs(cy)) + R + 1);
    }
    const Level& c2 = s.lv[2];
    hb.diff.resize(c2.a.size());
    for (size_t i = 0; i < c2.a.size(); i++) hb.diff[i] = bl[2][i] - c2.a[i];
    std::nth_element(hb.diff.begin(), hb.diff.begin() + hb.diff.size() / 2, hb.diff.end());
    float c = hb.diff[hb.diff.size() / 2];
    float lam = 0;
    for (int l = 2; l >= 0; l--) {
        lam = lk(s.lv[l], bl[l], dx, dy, c, ITERS[l]);
        if (l > 0) { dx *= 2; dy *= 2; }
    }
    return lam > MIN_LAM && std::fabs(dx) < lim && std::fabs(dy) < lim && std::isfinite(dx) && std::isfinite(dy);
}

/** Both steps for one pair (tests). */
inline bool estimate(const float* cur, const float* hist, int w, int h, Scratch& s, float& dx, float& dy) {
    s.hist.resize(1);
    return setCurrent(cur, w, h, s) && estimateAgainst(hist, s, s.hist[0], dx, dy);
}

/** [alignBurst]'s default runner: the frames one after another on this thread. */
struct Serial {
    template <class Fn> void operator()(int parts, Fn&& fn) const { for (int i = 0; i < parts; i++) fn(i); }
};

/**
 * planes  F frames, planar w*h each, normalised (0..1), current first; frames 1..F−1 are
 *         replaced by their aligned versions in place
 * frac    2(F−1) out: each history frame's remaining (dx, dy)
 * par     runs par(parts, fn): fn(0 .. parts−1), on as many threads as it likes (one per
 *         history frame; each touches only its own plane, frac pair and [Hist])
 */
template <class Par = Serial>
inline void alignBurst(float* planes, int F, int w, int h, Scratch& s, float* frac, Par&& par = Par()) {
    if (F < 2) return;
    const size_t n = (size_t)w * h;
    const float* cur = planes;
    const bool can = setCurrent(cur, w, h, s);
    if ((int)s.hist.size() < F - 1) s.hist.resize(F - 1);
    par(F - 1, [&](int part) {
        const int k = part + 1;
        Hist& hb = s.hist[part];
        float* hist = planes + k * n;
        float dx = 0, dy = 0;
        frac[2 * (k - 1)] = 0; frac[2 * (k - 1) + 1] = 0;
        bool same = true;
        for (size_t i = 0; i < n && same; i += 97) same = hist[i] == cur[i];
        if (same || !can || !estimateAgainst(hist, s, hb, dx, dy)) {
            std::copy(cur, cur + n, hist);           // refused: the current frame stands in
            return;
        }
        const int wx = (int)std::lround(dx), wy = (int)std::lround(dy);
        frac[2 * (k - 1)] = dx - wx; frac[2 * (k - 1) + 1] = dy - wy;
        if (wx == 0 && wy == 0) return;
        hb.tmp.assign(hist, hist + n);
        for (int y = 0; y < h; y++) {
            const int ys = y + wy;
            for (int x = 0; x < w; x++) {
                const int xs = x + wx;
                const size_t i = (size_t)y * w + x;
                // hist'(p) = hist(p + whole); uncovered: the current frame
                hist[i] = (xs >= 0 && xs < w && ys >= 0 && ys < h) ? hb.tmp[(size_t)ys * w + xs] : cur[i];
            }
        }
    });
}

/** A model's input kind: 0 = frames as they come (v6/v7), 1 = v8 — F = (inCh + 2) / 3 raw
 *  frames, then 2(F−1) shift planes; 2 = v8c — the IIR-denoised current frame first (also the
 *  skip), then F = (inCh + 1) / 3 raw frames and the planes. The fields come in that order.
 *  3 = v9 — v8c's, then the average's planes (sraccum::statePlanes). */
inline int leadOf(int mode) { return mode >= 2 ? 1 : 0; }
constexpr int stateOf(int mode) { return mode == 3 ? 17 : 0; }
inline int alignedFrames(int ic, int mode) { return (ic - stateOf(mode) + 2 - leadOf(mode)) / 3; }

/** [np] fields normalised into s->planar (missing frames: the current one), each history frame
 *  moved onto the current one, the remainders into s->frac. [S]: the caller's session, with
 *  v8 (Scratch), planar and frac; the phone's (ncnn_upscaler.cpp) or the desktop's (ltsr_jni.cpp). */
template <class S, class Par = Serial>
void prepAligned(S* s, const float* field, int np, int F, int w, int h, float lo, float inv, Par&& par = Par()) {
    const size_t n = (size_t)w * h;
    s->planar.resize((size_t)F * n);
    s->frac.assign((size_t)2 * (F - 1), 0.f);
    for (int c = 0; c < F; c++) {
        if (c < np) srcore::normalise(field + c * n, (int)n, lo, inv, s->planar.data() + c * n, 1);
        else std::copy(s->planar.begin(), s->planar.begin() + n, s->planar.begin() + c * n);
    }
    alignBurst(s->planar.data(), F, w, h, s->v8, s->frac.data(), par);
}

}  // namespace v8align
