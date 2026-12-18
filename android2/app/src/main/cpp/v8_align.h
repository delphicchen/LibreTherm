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
#pragma once

#include <algorithm>
#include <cmath>
#include <vector>

namespace v8align {

constexpr int R = 4;              // whole-pixel search at 1/4 resolution: ±16 px
constexpr float HUBER = 0.03f;    // display scale (0..1)
constexpr float MIN_LAM = 2e-5f;  // smallest eigenvalue of the gradient matrix, per pixel
constexpr int ITERS[3] = {6, 4, 4};   // full, 1/2, 1/4

struct Level { std::vector<float> a, b, gx, gy; int w = 0, h = 0; };

inline void down2(const std::vector<float>& s, int w, int h, std::vector<float>& d, int& dw, int& dh) {
    dw = w / 2; dh = h / 2;
    d.resize((size_t)dw * dh);
    for (int y = 0; y < dh; y++) {
        const float* r0 = &s[(size_t)(2 * y) * w];
        const float* r1 = r0 + w;
        for (int x = 0; x < dw; x++)
            d[(size_t)y * dw + x] = 0.25f * (r0[2 * x] + r0[2 * x + 1] + r1[2 * x] + r1[2 * x + 1]);
    }
}

/** Whole-pixel shift at the coarsest level: zero-mean SAD over the overlap. */
inline void intSearch(const Level& L, float& dx, float& dy) {
    const int w = L.w, h = L.h;
    float best = INFINITY; int bx = 0, by = 0;
    for (int sy = -R; sy <= R; sy++) {
        for (int sx = -R; sx <= R; sx++) {
            const int hh = h - std::abs(sy), ww = w - std::abs(sx);
            if (hh < h / 2 || ww < w / 2) continue;
            const int ya = std::max(0, -sy), yb = std::max(0, sy);
            const int xa = std::max(0, -sx), xb = std::max(0, sx);
            double ma = 0, mb = 0;
            for (int y = 0; y < hh; y++)
                for (int x = 0; x < ww; x++) {
                    ma += L.a[(size_t)(ya + y) * w + xa + x];
                    mb += L.b[(size_t)(yb + y) * w + xb + x];
                }
            const float cnt = (float)hh * ww;
            const float d0 = (float)(mb - ma) / cnt;
            double e = 0;
            for (int y = 0; y < hh; y++)
                for (int x = 0; x < ww; x++)
                    e += std::fabs(L.b[(size_t)(yb + y) * w + xb + x] - L.a[(size_t)(ya + y) * w + xa + x] - d0);
            const float ef = (float)(e / cnt);
            if (ef < best) { best = ef; bx = sx; by = sy; }
        }
    }
    dx = (float)bx; dy = (float)by;
}

/** Lucas–Kanade on (dx, dy, c) at one level; returns the gradient matrix' smallest eigenvalue per
 *  pixel of the last iteration (0 if it could not be solved). The shift is the same for every
 *  pixel, so the bilinear weights are constants and the valid pixels a rectangle. */
inline float lk(const Level& L, float& dx, float& dy, float& c, int iters) {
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
            const float* b0 = L.b.data() + (size_t)(y + iy) * w + ix;
            const float* b1 = b0 + w;
            for (int x = x0; x <= x1; x++) {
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

struct Scratch { Level lv[3]; std::vector<float> diff, tmp; };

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
    for (int l = 1; l < 3; l++) down2(s.lv[l - 1].a, s.lv[l - 1].w, s.lv[l - 1].h, s.lv[l].a, s.lv[l].w, s.lv[l].h);
    for (auto& L : s.lv) gradients(L);
    return true;
}

/** d with hist(p + d) ≈ cur(p) for the frame [setCurrent] took, both on the display scale (0..1);
 *  false = not trustworthy. */
inline bool estimateAgainst(const float* hist, Scratch& s, float& dx, float& dy) {
    const int w = s.lv[0].w, h = s.lv[0].h;
    s.lv[0].b.assign(hist, hist + (size_t)w * h);
    int dw, dh;
    for (int l = 1; l < 3; l++) down2(s.lv[l - 1].b, s.lv[l - 1].w, s.lv[l - 1].h, s.lv[l].b, dw, dh);
    intSearch(s.lv[2], dx, dy);
    const Level& c2 = s.lv[2];
    s.diff.resize(c2.a.size());
    for (size_t i = 0; i < c2.a.size(); i++) s.diff[i] = c2.b[i] - c2.a[i];
    std::nth_element(s.diff.begin(), s.diff.begin() + s.diff.size() / 2, s.diff.end());
    float c = s.diff[s.diff.size() / 2];
    float lam = 0;
    for (int l = 2; l >= 0; l--) {
        lam = lk(s.lv[l], dx, dy, c, ITERS[l]);
        if (l > 0) { dx *= 2; dy *= 2; }
    }
    const float lim = 4.0f * (R + 1);
    return lam > MIN_LAM && std::fabs(dx) < lim && std::fabs(dy) < lim && std::isfinite(dx) && std::isfinite(dy);
}

/** Both steps for one pair (tests). */
inline bool estimate(const float* cur, const float* hist, int w, int h, Scratch& s, float& dx, float& dy) {
    return setCurrent(cur, w, h, s) && estimateAgainst(hist, s, dx, dy);
}

/**
 * planes  F frames, planar w*h each, normalised (0..1), current first; frames 1..F−1 are
 *         replaced by their aligned versions in place
 * frac    2(F−1) out: each history frame's remaining (dx, dy)
 */
inline void alignBurst(float* planes, int F, int w, int h, Scratch& s, float* frac) {
    const size_t n = (size_t)w * h;
    const float* cur = planes;
    const bool can = setCurrent(cur, w, h, s);
    for (int k = 1; k < F; k++) {
        float* hist = planes + k * n;
        float dx = 0, dy = 0;
        frac[2 * (k - 1)] = 0; frac[2 * (k - 1) + 1] = 0;
        bool same = true;
        for (size_t i = 0; i < n && same; i += 97) same = hist[i] == cur[i];
        if (same || !can || !estimateAgainst(hist, s, dx, dy)) {
            std::copy(cur, cur + n, hist);           // refused: the current frame stands in
            continue;
        }
        const int wx = (int)std::lround(dx), wy = (int)std::lround(dy);
        frac[2 * (k - 1)] = dx - wx; frac[2 * (k - 1) + 1] = dy - wy;
        if (wx == 0 && wy == 0) continue;
        s.tmp.assign(hist, hist + n);
        for (int y = 0; y < h; y++) {
            const int ys = y + wy;
            for (int x = 0; x < w; x++) {
                const int xs = x + wx;
                const size_t i = (size_t)y * w + x;
                // hist'(p) = hist(p + whole); uncovered: the current frame
                hist[i] = (xs >= 0 && xs < w && ys >= 0 && ys < h) ? s.tmp[(size_t)ys * w + xs] : cur[i];
            }
        }
    }
}

}  // namespace v8align
