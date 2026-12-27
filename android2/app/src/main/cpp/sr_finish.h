// From the network's picture to display pixels, the "HD" way: range guard (sr_core.h), the
// average over time (sr_accum.h), a little sharpening — which the average leaves room for —
// and, for a small sensor, twice the pixels (cubic), so the screen has less left to stretch.
// The palette is applied last, from a finer table, so nothing blends palette colours.
#pragma once

#include <algorithm>
#include <cstdint>
#include <vector>

#include "sr_accum.h"
#include "sr_core.h"

namespace srfinish {

/** Unsharp mask on the averaged picture: amount, and a Gaussian of σ 1.6 of its pixels
 *  (sr_train/scripts/hd_eval.py measures the whole: +0.8 dB on the single picture). */
constexpr float SHARP = 0.6f;
constexpr float SHARP_STILL = 0.2f;     // … while the sensor's fixed pattern is still in it (sraccum::State::wander)
constexpr float BLUR[4] = {0.25605f, 0.21061f, 0.11722f, 0.04414f};
constexpr int LUT_N = 1024;

struct Buffers {
    std::vector<float> pic, sharp;
    std::vector<uint32_t> lut;
};

/** What the range guard allows along output row [oy]: vlo / vhi, 4w long; tmp 2w. */
template <class S>
void guardRow(const S* s, int w, int h, int oy, float* tmp, float* vlo, float* vhi) {
    int y0, y1; float fy;
    srcore::tap4(oy, h, y0, y1, fy);
    const float* mn0 = s->gmin.data() + (size_t)y0 * w; const float* mn1 = s->gmin.data() + (size_t)y1 * w;
    const float* mx0 = s->gmax.data() + (size_t)y0 * w; const float* mx1 = s->gmax.data() + (size_t)y1 * w;
    float* rmn = tmp; float* rmx = tmp + w;
    for (int x = 0; x < w; x++) {
        rmn[x] = mn0[x] + fy * (mn1[x] - mn0[x]) - srcore::GUARD_MARGIN_LO;
        rmx[x] = mx0[x] + fy * (mx1[x] - mx0[x]) + srcore::GUARD_MARGIN_HI;
    }
    vlo[0] = vlo[1] = rmn[0]; vhi[0] = vhi[1] = rmx[0];
    for (int x = 0; x + 1 < w; x++) {
        const float a = rmn[x], da = rmn[x + 1] - a, b = rmx[x], db = rmx[x + 1] - b;
        float* l = vlo + 4 * x + 2; float* u = vhi + 4 * x + 2;
        l[0] = a + 0.125f * da; l[1] = a + 0.375f * da; l[2] = a + 0.625f * da; l[3] = a + 0.875f * da;
        u[0] = b + 0.125f * db; u[1] = b + 0.375f * db; u[2] = b + 0.625f * db; u[3] = b + 0.875f * db;
    }
    vlo[4 * w - 2] = vlo[4 * w - 1] = rmn[w - 1]; vhi[4 * w - 2] = vhi[4 * w - 1] = rmx[w - 1];
}

/** Rows [y0, y1) of [p] (W×H) sharpened by [amount] into [out], inside the range guard and 0..1. */
template <class S>
void sharpRows(const S* s, const float* p, int w, int h, float amount, float* out, int y0, int y1) {
    const int W = 4 * w, H = 4 * h;
    std::vector<float> v(W + 6), g(2 * w), lo(W), hi(W);
    auto row = [&](int y) { return p + (size_t)std::min(std::max(y, 0), H - 1) * W; };
    for (int y = y0; y < y1; y++) {
        const float* r0 = row(y);
        const float* a1 = row(y - 1); const float* b1 = row(y + 1);
        const float* a2 = row(y - 2); const float* b2 = row(y + 2);
        const float* a3 = row(y - 3); const float* b3 = row(y + 3);
        float* t = v.data() + 3;
        for (int x = 0; x < W; x++)
            t[x] = BLUR[0] * r0[x] + BLUR[1] * (a1[x] + b1[x]) + BLUR[2] * (a2[x] + b2[x]) + BLUR[3] * (a3[x] + b3[x]);
        for (int i = 1; i <= 3; i++) { t[-i] = t[0]; t[W - 1 + i] = t[W - 1]; }
        guardRow(s, w, h, y, g.data(), lo.data(), hi.data());
        const float* l = lo.data(); const float* u = hi.data();
        float* o = out + (size_t)y * W;
        for (int x = 0; x < W; x++) {
            const float b = BLUR[0] * t[x] + BLUR[1] * (t[x - 1] + t[x + 1]) + BLUR[2] * (t[x - 2] + t[x + 2]) +
                            BLUR[3] * (t[x - 3] + t[x + 3]);
            float q = r0[x] + amount * (r0[x] - b);
            q = std::min(std::max(q, l[x]), u[x]);
            o[x] = std::min(std::max(q, 0.f), 1.f);
        }
    }
}

/** [lut] (256 colours, 0xAARRGGBB) as LUT_N, linear in between. */
template <class Px>
void fineLut(const Px* lut, std::vector<uint32_t>& out) {
    out.resize(LUT_N);
    for (int i = 0; i < LUT_N; i++) {
        const float p = i * 255.f / (LUT_N - 1);
        const int k = std::min((int)p, 254);
        const float f = p - k;
        const uint32_t a = (uint32_t)lut[k], b = (uint32_t)lut[k + 1];
        uint32_t c = 0xFF000000u;
        for (int sh = 0; sh <= 16; sh += 8) {
            const float x = (float)((a >> sh) & 0xFF), y = (float)((b >> sh) & 0xFF);
            c |= (uint32_t)(int)(x + f * (y - x) + 0.5f) << sh;
        }
        out[i] = c;
    }
}

/** Rows [y0, y1) of [p] (W×H, 0..1) through the fine table. */
template <class Px>
void paletteRows(const float* p, int W, const uint32_t* lut, Px* out, int y0, int y1) {
    for (size_t i = (size_t)y0 * W; i < (size_t)y1 * W; i++) out[i] = (Px)lut[(int)(p[i] * (LUT_N - 1) + 0.5f)];
}

/** Rows [y0, y1) of [p] (W×H, 0..1) at twice the size, Catmull-Rom but never beyond the four
 *  pixels around each place (no new hot or cold spot), through the fine table. */
template <class Px>
void up2Rows(const float* p, int W, int H, const uint32_t* lut, Px* out, int y0, int y1) {
    float A[4], B[4];
    srmotion::cubic(0.25f, A); srmotion::cubic(0.75f, B);
    std::vector<float> vb(W + 4), lb(W + 4), hb(W + 4), eb(W), ob(W);
    float* v = vb.data() + 2; float* lo = lb.data() + 2; float* hi = hb.data() + 2;
    float* ev = eb.data(); float* od = ob.data();
    auto row = [&](int y) { return p + (size_t)std::min(std::max(y, 0), H - 1) * W; };
    for (int oy = y0; oy < y1; oy++) {
        const int k = oy >> 1, base = (oy & 1) ? k : k - 1;
        const float* c = (oy & 1) ? A : B;
        const float* r0 = row(base - 1); const float* r1 = row(base);
        const float* r2 = row(base + 1); const float* r3 = row(base + 2);
        const float c0 = c[0], c1 = c[1], c2 = c[2], c3 = c[3];
        for (int x = 0; x < W; x++) {
            v[x] = c0 * r0[x] + c1 * r1[x] + c2 * r2[x] + c3 * r3[x];
            lo[x] = std::min(r1[x], r2[x]);
            hi[x] = std::max(r1[x], r2[x]);
        }
        for (float* e : {v, lo, hi}) { e[-2] = e[-1] = e[0]; e[W] = e[W + 1] = e[W - 1]; }
        for (int x = 0; x < W; x++) {
            const float a = B[0] * v[x - 2] + B[1] * v[x - 1] + B[2] * v[x] + B[3] * v[x + 1];
            const float b = A[0] * v[x - 1] + A[1] * v[x] + A[2] * v[x + 1] + A[3] * v[x + 2];
            ev[x] = std::min(std::max(a, std::min(lo[x - 1], lo[x])), std::max(hi[x - 1], hi[x]));
            od[x] = std::min(std::max(b, std::min(lo[x], lo[x + 1])), std::max(hi[x], hi[x + 1]));
        }
        Px* o = out + (size_t)oy * 2 * W;
        for (int x = 0; x < W; x++) {
            o[2 * x] = (Px)lut[(int)(ev[x] * (LUT_N - 1) + 0.5f)];
            o[2 * x + 1] = (Px)lut[(int)(od[x] * (LUT_N - 1) + 0.5f)];
        }
    }
}

/**
 * o0 (o1, o2: RGB models, averaged)  the network's output, 4w × 4h
 * s      the session with gmin / gmax of this frame (srcore::neighbourRange)
 * acc    the average to add this picture to, or null
 * field, calm  see sraccum::recall
 * ready  a v9 network's picture: sraccum::recall has been called for this frame and said 0 or 1
 * Leaves the float picture, 0..1, in [b].sharp.
 */
template <class S, class Par>
void picture(const S* s, Buffers& b, sraccum::State* acc, const float* o0, const float* o1, const float* o2,
             const float* field, const float* calm, int w, int h, float lo, float hi, int parts, Par&& par,
             const sraccum::Params& P = sraccum::Params(), int ready = -1) {
    const int W = 4 * w, H = 4 * h;
    b.pic.resize((size_t)W * H); b.sharp.resize((size_t)W * H);
    par(parts, [&](int k) {
        std::vector<float> g(2 * w), vlo(W), vhi(W);
        for (int y = H * k / parts; y < H * (k + 1) / parts; y++) {
            guardRow(s, w, h, y, g.data(), vlo.data(), vhi.data());
            const size_t r = (size_t)y * W;
            const float* l = vlo.data(); const float* u = vhi.data();
            const float* p0 = o0 + r;
            float* d = b.pic.data() + r;
            // max(limit, value) in this order: it turns a NaN from a faulty GPU into the limit, or the
            // average would keep it for good
            if (o1) {
                const float* p1 = o1 + r; const float* p2 = o2 + r;
                for (int x = 0; x < W; x++)
                    d[x] = std::min(std::max(std::min(std::max(l[x], (p0[x] + p1[x] + p2[x]) * (1.f / 3.f)), u[x]), 0.f), 1.f);
            } else {
                for (int x = 0; x < W; x++) d[x] = std::min(std::max(std::min(std::max(l[x], p0[x]), u[x]), 0.f), 1.f);
            }
        }
    });
    if (acc && ready < 0) sraccum::accumulate(*acc, b.pic.data(), field, calm, w, h, lo, hi, P, parts, par);
    else if (acc) sraccum::blend(*acc, b.pic.data(), field, w, h, lo, hi, ready > 0, P, parts, par);
    const float amount = SHARP_STILL + (acc ? acc->wander : 0.f) * (SHARP - SHARP_STILL);
    par(parts, [&](int k) { sharpRows(s, b.pic.data(), w, h, amount, b.sharp.data(), H * k / parts, H * (k + 1) / parts); });
}

/** [b].sharp as ARGB: [scale] 1 = 4w × 4h, 2 = 8w × 8h. */
template <class Px, class Par>
void colour(Buffers& b, int w, int h, int scale, const Px* lut, Px* out, int parts, Par&& par) {
    fineLut(lut, b.lut);
    const int W = 4 * w, H = 4 * h;
    par(parts, [&](int k) {
        if (scale == 2) up2Rows(b.sharp.data(), W, H, b.lut.data(), out, 2 * H * k / parts, 2 * H * (k + 1) / parts);
        else paletteRows(b.sharp.data(), W, b.lut.data(), out, H * k / parts, H * (k + 1) / parts);
    });
}

}  // namespace srfinish
