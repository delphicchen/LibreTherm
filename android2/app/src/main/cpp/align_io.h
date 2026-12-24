// AI 對齊's inputs: box-filter a crop into the net's grid, standardise it. Reading the samples
// is a table lookup each (rotated sensor data: no SIMD for that); the sums, the clamp and the
// standardising are plain loops clang turns into NEON.
#pragma once

#include <cmath>
#include <cstdint>
#include <vector>

// nw×nh cells of 4×4 point samples: sample (i, j) is src[xs[i] + ys[j]], xs 4·nw and ys 4·nh long
inline void boxCellsU8(const uint8_t* src, const int32_t* xs, const int32_t* ys, int nw, int nh, float* out) {
    std::vector<uint8_t> line(4 * nw);
    std::vector<uint16_t> acc(nw);
    for (int y = 0; y < nh; y++, out += nw) {
        std::fill(acc.begin(), acc.end(), uint16_t(0));
        for (int j = 0; j < 4; j++) {
            const uint8_t* s = src + ys[4 * y + j];
            uint8_t* l = line.data(); uint16_t* a = acc.data();
            for (int i = 0; i < 4 * nw; i++) l[i] = s[xs[i]];
            for (int x = 0; x < nw; x++) a[x] = uint16_t(a[x] + l[4 * x] + l[4 * x + 1] + l[4 * x + 2] + l[4 * x + 3]);
        }
        for (int x = 0; x < nw; x++) out[x] = float(acc[x]) * (1.f / (16 * 255));
    }
}

// the same for the thermal field, each sample first mapped lo … lo + range → 0 … 1
inline void boxCellsF32(const float* src, float lo, float range, const int32_t* xs, const int32_t* ys,
                        int nw, int nh, float* out) {
    std::vector<float> line(4 * nw);
    const float k = 1.f / range;
    for (int y = 0; y < nh; y++, out += nw) {
        for (int x = 0; x < nw; x++) out[x] = 0.f;
        for (int j = 0; j < 4; j++) {
            const float* s = src + ys[4 * y + j];
            float* l = line.data();
            for (int i = 0; i < 4 * nw; i++) l[i] = s[xs[i]];
            for (int i = 0; i < 4 * nw; i++) {
                float v = (l[i] - lo) * k;
                v = v > 0.f ? v : 0.f;
                l[i] = v < 1.f ? v : 1.f;
            }
            for (int x = 0; x < nw; x++) out[x] += l[4 * x] + l[4 * x + 1] + l[4 * x + 2] + l[4 * x + 3];
        }
        for (int x = 0; x < nw; x++) out[x] *= 1.f / 16;
    }
}

// (x − mean) / sqrt(var + 1e-4), as the net's _std
inline void standardise(const float* x, int n, float* out) {
    constexpr int L = 16;
    float a[L] = {}, b[L] = {};
    int i = 0;
    for (; i + L <= n; i += L) for (int l = 0; l < L; l++) a[l] += x[i + l];
    double m = 0.0;
    for (; i < n; i++) m += x[i];
    for (float v : a) m += v;
    m /= n;
    const float mf = float(m);
    for (i = 0; i + L <= n; i += L) for (int l = 0; l < L; l++) { const float d = x[i + l] - mf; b[l] += d * d; }
    double s = 0.0;
    for (; i < n; i++) s += double(x[i] - mf) * (x[i] - mf);
    for (float v : b) s += v;
    const float inv = float(1.0 / std::sqrt(s / n + 1e-4));
    for (i = 0; i < n; i++) out[i] = (x[i] - mf) * inv;
}
