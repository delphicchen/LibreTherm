// AI 對齊's match (SearchAlignNet.forward after its encoders), shared by the ncnn and the
// NPU path: L2-normalise every feature cell, score each of the (2ry+1)(2rx+1) shifts by the
// mean over the fh×fw cells of ft·fv, × temp, softmax → the shift and the softmax peak.
//
// The shift is averaged over the 3×3 shifts around the peak, not over all of them as in
// training: far-off bumps pulled that average away (phone dumps, 0.3 off: 92 % within 5 % →
// 100 %; with the wide window even at 0: 80 → 100 %; fusion_train/scripts/search_probe.py).
// Any window size: ry, rx follow from fv's.
#pragma once

#include <algorithm>
#include <cmath>
#include <vector>

// ft (fh, fw, c), fv (fh+2ry, fw+2rx, c): channels last, changed in place.
// out = [dx/fw, dy/fh, confidence]; false when the answer is not finite.
inline bool alignMatch(std::vector<float>& ft, std::vector<float>& fv, int fh, int fw, int ry, int rx,
                       int c, float temp, float out[3]) {
    const int vw = fw + 2 * rx;
    auto norm = [c](std::vector<float>& f) {
        for (size_t o = 0; o + c <= f.size(); o += c) {
            float s = 0.f;
            for (int k = 0; k < c; k++) s += f[o + k] * f[o + k];
            const float inv = 1.f / std::max(std::sqrt(s), 1e-12f);
            for (int k = 0; k < c; k++) f[o + k] *= inv;
        }
    };
    norm(ft);
    norm(fv);
    const int nx = 2 * rx + 1, ny = 2 * ry + 1, n = fw * c;
    std::vector<float> sc(nx * ny);
    for (int i = 0; i < ny; i++) for (int j = 0; j < nx; j++) {
        float lane[16] = {};                       // one sum per lane: the compiler can use SIMD
        float rest = 0.f;
        for (int y = 0; y < fh; y++) {
            const float* a = &ft[size_t(y) * fw * c];
            const float* b = &fv[(size_t(y + i) * vw + j) * c];   // cells x..x+fw are contiguous
            int k = 0;
            for (; k + 16 <= n; k += 16) for (int l = 0; l < 16; l++) lane[l] += a[k + l] * b[k + l];
            for (; k < n; k++) rest += a[k] * b[k];
        }
        for (float l : lane) rest += l;
        sc[i * nx + j] = rest * temp / float(fh * fw);
    }
    const int pk = int(std::max_element(sc.begin(), sc.end()) - sc.begin());
    const float mx = sc[pk];
    double sum = 0.0;
    for (float& v : sc) { v = std::exp(v - mx); sum += v; }
    const int pi = pk / nx, pj = pk % nx;
    double dx = 0.0, dy = 0.0, near = 0.0;
    for (int i = std::max(pi - 1, 0); i <= std::min(pi + 1, ny - 1); i++)
        for (int j = std::max(pj - 1, 0); j <= std::min(pj + 1, nx - 1); j++) {
            const double p = sc[i * nx + j];
            near += p; dx += p * (j - rx); dy += p * (i - ry);
        }
    out[0] = float(dx / near / fw); out[1] = float(dy / near / fh); out[2] = float(1.0 / sum);
    return std::isfinite(out[0]) && std::isfinite(out[1]) && std::isfinite(out[2]);
}
