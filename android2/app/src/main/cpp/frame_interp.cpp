// Display frame interpolation (×2): one in-between frame from two real ones.
//
// The flow is estimated on the small thermal field (160×120 / 256×192, °C), not on the
// upscaled picture: it is 16× fewer pixels, and the temperatures are what moved. The
// in-between frame is then built from the two finished display frames (Thermal SR /
// Thermal SR output with the palette already applied), each sampled half-way along the
// flow, so the upscaler never runs on it.
//
// Flow: DIS-style patch inverse search (Kroeger et al. 2016) without the variational
// step — 8×8 patches every 4 px, inverse-compositional Lucas–Kanade per patch on a
// 3-4 level pyramid, patches blended into a dense field weighted by their own
// photometric error. Thermal scenes are mostly flat, so the Hessian is regularised and a
// textureless patch keeps the coarser level's estimate instead of fitting noise.
//
// Occlusion: where the two half-way samples disagree in temperature, one of them sees
// something the other does not; the blend then leans on the newer frame, which keeps a
// moving edge from leaving a ghost.
//
// Warp: on the GPU where it can be (Android 13+: nativeFlowHalf hands the flow and the
// weights to GpuWarp.kt), otherwise here, 4 output pixels at a time with vector arithmetic
// (NEON on the phone, SSE on a PC, from GCC / Clang vector extensions) where their source
// pixels lie side by side, which a smooth flow gives almost everywhere; the plain per-pixel
// code elsewhere. Same output bit for bit (desktop/native/tests: frame_interp_test).

#ifndef FRAME_INTERP_NO_JNI     // the native tests include this file without JNI
#include <jni.h>
#endif

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <functional>
#include <mutex>
#include <thread>
#include <vector>

#include "row_pool.h"

namespace {

constexpr int PATCH = 8;
constexpr int STRIDE = 4;
constexpr float REG = 2e-3f;          // Hessian regulariser (normalised units²·px)
constexpr float CONS_LO = 0.04f;      // half-way samples this close agree (share of range)
constexpr float CONS_HI = 0.12f;      // this far apart: occlusion, use the newer frame
constexpr float MIN_LEVEL_SIDE = 24.f;

// The patch fits 4 pixels at a time, a patch row as two vectors (GCC / Clang vector extensions):
// the samples and weights are the per-pixel code's, the patch sums add in another order, so the
// flow differs from FRAME_INTERP_FLOW_SCALAR's in its last bits (desktop/native/tests). Both
// builds of the warp test take this flow, so their bit-for-bit comparison still holds.
#if defined(__GNUC__) && !defined(FRAME_INTERP_FLOW_SCALAR)
#define FRAME_INTERP_FLOW_VEC 1
typedef float fv4 __attribute__((vector_size(16)));
typedef int32_t iv4 __attribute__((vector_size(16)));
inline fv4 fload(const float* p) { fv4 v; std::memcpy(&v, p, sizeof v); return v; }
inline void fstore(float* p, fv4 v) { std::memcpy(p, &v, sizeof v); }
inline float fsum(fv4 v) { return (v[0] + v[1]) + (v[2] + v[3]); }
static_assert(PATCH == 8, "a patch row is two vectors of 4");
#endif
// The pool's bands (patch fits, flow smoothing, the warp). The phone keeps to 4, its big
// cores; a desktop CPU gains from up to 8 (the warp's long dependency chains leave room for
// a second hyper-thread per core: 640×480 in 2.2 ms with 8 bands, 3.6 ms with 4).
#ifdef __ANDROID__
const int WARP_THREADS = 4;
#else
const int WARP_THREADS = std::min(std::max((int)std::thread::hardware_concurrency(), 4), 8);
#endif
constexpr float MAX_OCCLUDED = 0.2f;   // share of field pixels
constexpr float MAX_MEAN_FLOW = 12.f;  // field px per frame

struct Plane {
    int w = 0, h = 0;
    std::vector<float> d;
    float at(int x, int y) const { return d[(size_t)y * w + x]; }
    void resize(int nw, int nh) { w = nw; h = nh; d.resize((size_t)nw * nh); }
};

/**
 * Every buffer one interpolation needs, kept between frames: resize() on a vector that is
 * already big enough does not allocate, so a steady stream runs without malloc (it used
 * to allocate ~25 vectors per frame). Only the present thread calls in, one frame at a time.
 */
struct Workspace {
    std::vector<Plane> a, b;                       // pyramids of the two fields, [0] = full size
    std::vector<float> fx, fy, nx, ny;             // flow, and its upsampled next level
    std::vector<float> gx, gy, accX, accY, accW, sx, sy;   // refine()
    std::vector<int> xs, ys;                       // patch starts
    std::vector<float> pux, puy, pwt;              // refine(): each patch's flow and pixel weights
    std::vector<char> pok;                         // (char, not bool: written from several threads)
    std::vector<float> wCur;                       // newer frame's blend weight
    std::vector<int> cx0, cx1;                     // warp: field column of each output column
    std::vector<float> cfx;
    std::vector<int32_t> prevPx, curPx, outPx;     // the desktop's copies of the pixels (JNI below)
};

/** The worker threads of the patch fits and the warp. Lives for the process (never destroyed:
 *  no join at exit while a band could run); only the present thread uses it. */
RowPool& pool() {
    static RowPool* p = new RowPool(WARP_THREADS - 1);
    return *p;
}

inline float bilinear(const float* p, int w, int h, float x, float y) {
    x = std::min(std::max(x, 0.f), (float)(w - 1));
    y = std::min(std::max(y, 0.f), (float)(h - 1));
    const int x0 = (int)x, y0 = (int)y;
    const int x1 = std::min(x0 + 1, w - 1), y1 = std::min(y0 + 1, h - 1);
    const float fx = x - x0, fy = y - y0;
    const float a = p[(size_t)y0 * w + x0], b = p[(size_t)y0 * w + x1];
    const float c = p[(size_t)y1 * w + x0], d = p[(size_t)y1 * w + x1];
    return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fy;
}

/**
 * The PATCH×PATCH block of [img] at (px + ux, py + uy). Every pixel of a patch shares the
 * same sub-pixel offset, so the bilinear weights are computed once; only a patch that
 * reaches past the border takes the clamped per-pixel path.
 */
void samplePatch(const Plane& img, int px, int py, float ux, float uy, float* out) {
    const float fx0 = std::floor(ux), fy0 = std::floor(uy);
    const int x0 = px + (int)fx0, y0 = py + (int)fy0;
    const float ax = ux - fx0, ay = uy - fy0;
    if (x0 >= 0 && y0 >= 0 && x0 + PATCH < img.w && y0 + PATCH < img.h) {
        const float w00 = (1 - ax) * (1 - ay), w10 = ax * (1 - ay);
        const float w01 = (1 - ax) * ay, w11 = ax * ay;
        for (int y = 0; y < PATCH; y++) {
            const float* r0 = img.d.data() + (size_t)(y0 + y) * img.w + x0;
            const float* r1 = r0 + img.w;
#ifdef FRAME_INTERP_FLOW_VEC
            for (int x = 0; x < PATCH; x += 4)
                fstore(out + y * PATCH + x, w00 * fload(r0 + x) + w10 * fload(r0 + x + 1) +
                                            w01 * fload(r1 + x) + w11 * fload(r1 + x + 1));
#else
            for (int x = 0; x < PATCH; x++)
                out[y * PATCH + x] = w00 * r0[x] + w10 * r0[x + 1] + w01 * r1[x] + w11 * r1[x + 1];
#endif
        }
        return;
    }
    for (int y = 0; y < PATCH; y++)
        for (int x = 0; x < PATCH; x++)
            out[y * PATCH + x] = bilinear(img.d.data(), img.w, img.h, px + x + ux, py + y + uy);
}

/** [o] = [s] at half size (2×2 means). */
void half(const Plane& s, Plane& o) {
    o.resize(s.w / 2, s.h / 2);
    for (int y = 0; y < o.h; y++)
        for (int x = 0; x < o.w; x++)
            o.d[(size_t)y * o.w + x] = 0.25f * (s.at(2 * x, 2 * y) + s.at(2 * x + 1, 2 * y) +
                                                s.at(2 * x, 2 * y + 1) + s.at(2 * x + 1, 2 * y + 1));
}

/** Patch start positions along one axis: every STRIDE, plus one flush with the far edge. */
void starts(int n, std::vector<int>& v) {
    v.clear();
    for (int s = 0; s + PATCH <= n; s += STRIDE) v.push_back(s);
    if (v.empty() || v.back() != n - PATCH) v.push_back(std::max(0, n - PATCH));
}

/**
 * One pyramid level: refine the dense flow [fx, fy] (prev → cur, in this level's pixels)
 * in place. [i0] is the previous frame (the template), [i1] the current one.
 */
void refine(const Plane& i0, const Plane& i1, std::vector<float>& fx, std::vector<float>& fy,
            int iters, Workspace& ws) {
    const int w = i0.w, h = i0.h;
    if (w < PATCH || h < PATCH) return;
    const size_t n = (size_t)w * h;
    // template gradients (central differences)
    std::vector<float>& gx = ws.gx;
    std::vector<float>& gy = ws.gy;
    gx.resize(n); gy.resize(n);
    for (int y = 0; y < h; y++)
        for (int x = 0; x < w; x++) {
            const int xl = std::max(x - 1, 0), xr = std::min(x + 1, w - 1);
            const int yu = std::max(y - 1, 0), yd = std::min(y + 1, h - 1);
            gx[(size_t)y * w + x] = 0.5f * (i0.at(xr, y) - i0.at(xl, y));
            gy[(size_t)y * w + x] = 0.5f * (i0.at(x, yd) - i0.at(x, yu));
        }

    starts(w, ws.xs); starts(h, ws.ys);
    const std::vector<int>& xs = ws.xs;
    const std::vector<int>& ys = ws.ys;
    std::vector<float>& accX = ws.accX;
    std::vector<float>& accY = ws.accY;
    std::vector<float>& accW = ws.accW;
    accX.assign(n, 0.f); accY.assign(n, 0.f); accW.assign(n, 0.f);
    const float maxStep = 2.f * PATCH;

    // Each patch's fit is independent of the others: row bands of patches run on the pool,
    // each patch into its own slot (its flow, and the weight it gives each of its pixels).
    // The densify below then adds them up in the original order, so the result is exactly
    // the one-thread one (the fits were about half the flow's time).
    const int nX = (int)xs.size(), nY = (int)ys.size();
    const size_t nP = (size_t)nX * nY;
    ws.pux.resize(nP); ws.puy.resize(nP); ws.pok.resize(nP);
    ws.pwt.resize(nP * PATCH * PATCH);
    auto fit = [&](int rowBegin, int rowEnd) {
        float warped[PATCH * PATCH];
        for (int r = rowBegin; r < rowEnd; r++) {
            const int py = ys[r];
            for (int c = 0; c < nX; c++) {
                const int px = xs[c];
                const size_t p = (size_t)r * nX + c;
                ws.pok[p] = 0;
                const int cx = px + PATCH / 2, cy = py + PATCH / 2;
                float ux = fx[(size_t)cy * w + cx], uy = fy[(size_t)cy * w + cx];
                const float ux0 = ux, uy0 = uy;
                // template mean, Hessian
                float meanT = 0.f, hxx = REG, hxy = 0.f, hyy = REG;
#ifdef FRAME_INTERP_FLOW_VEC
                {
                    fv4 sT{}, sxx{}, sxy{}, syy{};
                    for (int y = py; y < py + PATCH; y++)
                        for (int x = px; x < px + PATCH; x += 4) {
                            const size_t k = (size_t)y * w + x;
                            const fv4 t = fload(&i0.d[k]), a = fload(&gx[k]), b = fload(&gy[k]);
                            sT += t; sxx += a * a; sxy += a * b; syy += b * b;
                        }
                    meanT = fsum(sT); hxx += fsum(sxx); hxy = fsum(sxy); hyy += fsum(syy);
                }
#else
                for (int y = py; y < py + PATCH; y++)
                    for (int x = px; x < px + PATCH; x++) {
                        const size_t k = (size_t)y * w + x;
                        meanT += i0.d[k];
                        hxx += gx[k] * gx[k]; hxy += gx[k] * gy[k]; hyy += gy[k] * gy[k];
                    }
#endif
                meanT *= 1.f / (PATCH * PATCH);
                const float det = hxx * hyy - hxy * hxy;
                if (det <= 1e-12f) continue;
                for (int it = 0; it < iters; it++) {
                    samplePatch(i1, px, py, ux, uy, warped);
                    float meanW = 0.f;
                    float bx = 0.f, by = 0.f;
#ifdef FRAME_INTERP_FLOW_VEC
                    {
                        fv4 sw{};
                        for (int j = 0; j < PATCH * PATCH; j += 4) sw += fload(warped + j);
                        meanW = fsum(sw) * (1.f / (PATCH * PATCH));
                        fv4 sbx{}, sby{};
                        for (int y = 0; y < PATCH; y++)
                            for (int x = 0; x < PATCH; x += 4) {
                                const size_t k = (size_t)(py + y) * w + (px + x);
                                const fv4 r = (fload(warped + y * PATCH + x) - meanW) - (fload(&i0.d[k]) - meanT);
                                sbx += fload(&gx[k]) * r; sby += fload(&gy[k]) * r;
                            }
                        bx = fsum(sbx); by = fsum(sby);
                    }
#else
                    for (float v : warped) meanW += v;
                    meanW *= 1.f / (PATCH * PATCH);
                    for (int y = 0; y < PATCH; y++)
                        for (int x = 0; x < PATCH; x++) {
                            const size_t k = (size_t)(py + y) * w + (px + x);
                            const float r = (warped[y * PATCH + x] - meanW) - (i0.d[k] - meanT);
                            bx += gx[k] * r; by += gy[k] * r;
                        }
#endif
                    // inverse compositional: Δu = H⁻¹ b, u ← u − Δu
                    const float dx = (hyy * bx - hxy * by) / det;
                    const float dy = (hxx * by - hxy * bx) / det;
                    ux -= dx; uy -= dy;
                    if (std::fabs(ux - ux0) > maxStep || std::fabs(uy - uy0) > maxStep) {
                        ux = ux0; uy = uy0;              // diverged: keep the coarser estimate
                        break;
                    }
                    if (dx * dx + dy * dy < 1e-4f) break;
                }
                // each of its pixels by its error there
                samplePatch(i1, px, py, ux, uy, warped);
                float* wt = ws.pwt.data() + p * PATCH * PATCH;
#ifdef FRAME_INTERP_FLOW_VEC
                for (int y = 0; y < PATCH; y++)
                    for (int x = 0; x < PATCH; x += 4) {
                        const size_t k = (size_t)(py + y) * w + (px + x);
                        const fv4 d = fload(warped + y * PATCH + x) - fload(&i0.d[k]);
                        const fv4 e = (fv4)((iv4)d & 0x7fffffff);
                        const iv4 small = e < 0.01f;                  // std::max(e, 0.01f)
                        const fv4 m = (fv4)((small & (iv4)((fv4){} + 0.01f)) | (~small & (iv4)e));
                        fstore(wt + y * PATCH + x, 1.f / m);
                    }
#else
                for (int y = 0; y < PATCH; y++)
                    for (int x = 0; x < PATCH; x++) {
                        const size_t k = (size_t)(py + y) * w + (px + x);
                        wt[y * PATCH + x] = 1.f / std::max(std::fabs(warped[y * PATCH + x] - i0.d[k]), 0.01f);
                    }
#endif
                ws.pux[p] = ux; ws.puy[p] = uy; ws.pok[p] = 1;
            }
        }
    };
    const int parts = std::max(1, std::min(WARP_THREADS, nY));
    pool().run(parts, [&](int i) { fit(nY * i / parts, nY * (i + 1) / parts); });

    // densify: each pixel takes the patches covering it, by their error there
    for (int r = 0; r < nY; r++) {
        const int py = ys[r];
        for (int c = 0; c < nX; c++) {
            const size_t p = (size_t)r * nX + c;
            if (!ws.pok[p]) continue;
            const int px = xs[c];
            const float ux = ws.pux[p], uy = ws.puy[p];
            const float* wt = ws.pwt.data() + p * PATCH * PATCH;
            for (int y = 0; y < PATCH; y++)
                for (int x = 0; x < PATCH; x++) {
                    const size_t k = (size_t)(py + y) * w + (px + x);
                    const float t = wt[y * PATCH + x];
                    accX[k] += t * ux; accY[k] += t * uy; accW[k] += t;
                }
        }
    }
    // the patches' flow per pixel (a pixel no patch fitted keeps the coarser estimate)
    std::vector<float>& sx = ws.sx;
    std::vector<float>& sy = ws.sy;
    sx.resize(n); sy.resize(n);
    for (size_t k = 0; k < n; k++) {
        if (accW[k] > 0.f) { sx[k] = accX[k] / accW[k]; sy[k] = accY[k] / accW[k]; }
        else { sx[k] = fx[k]; sy[k] = fy[k]; }
    }
    // one 3×3 mean: patch seams and lone outliers. Row bands on the pool; inside the border
    // the window needs no clipping (same sums in the same order as the clipped path)
    auto mean3 = [&](int yBegin, int yEnd) {
        for (int y = yBegin; y < yEnd; y++) {
            const bool inner = y > 0 && y < h - 1;
            for (int x = 0; x < w; x++) {
                const size_t k = (size_t)y * w + x;
                float ax = 0.f, ay = 0.f;
                if (inner && x > 0 && x < w - 1) {
                    for (int dy = -1; dy <= 1; dy++) {
                        const size_t r = k + (ptrdiff_t)dy * w;
                        ax += sx[r - 1]; ay += sy[r - 1];
                        ax += sx[r]; ay += sy[r];
                        ax += sx[r + 1]; ay += sy[r + 1];
                    }
                    fx[k] = ax / 9; fy[k] = ay / 9;
                    continue;
                }
                int cnt = 0;
                for (int yy = std::max(y - 1, 0); yy <= std::min(y + 1, h - 1); yy++)
                    for (int xx = std::max(x - 1, 0); xx <= std::min(x + 1, w - 1); xx++) {
                        ax += sx[(size_t)yy * w + xx]; ay += sy[(size_t)yy * w + xx]; cnt++;
                    }
                fx[k] = ax / cnt; fy[k] = ay / cnt;
            }
        }
    };
    const int bands = std::max(1, std::min(WARP_THREADS, h / 8));
    pool().run(bands, [&](int i) { mean3(h * i / bands, h * (i + 1) / bands); });
}

/** Dense flow prev → cur between ws.a[0] and ws.b[0]; ws.fx / ws.fy get w·h entries. */
void flow(Workspace& ws) {
    std::vector<Plane>& a = ws.a;
    std::vector<Plane>& b = ws.b;
    // pyramid depth for this size; levels past it keep their buffers for later
    int levels = 1;
    for (int w = a[0].w, h = a[0].h; std::min(w, h) / 2 >= MIN_LEVEL_SIDE; w /= 2, h /= 2) levels++;
    if ((int)a.size() < levels) { a.resize(levels); b.resize(levels); }
    for (int l = 1; l < levels; l++) {
        half(a[l - 1], a[l]);
        half(b[l - 1], b[l]);
    }
    const int top = levels - 1;
    std::vector<float>& fx = ws.fx;
    std::vector<float>& fy = ws.fy;
    fx.assign((size_t)a[top].w * a[top].h, 0.f);
    fy.assign(fx.size(), 0.f);
    for (int l = top; l >= 0; l--) {
        if (l < top) {     // upsample the coarser level's flow (×2 in value and size)
            const Plane& c = a[l + 1];
            const int w = a[l].w, h = a[l].h;
            std::vector<float>& nx = ws.nx;
            std::vector<float>& ny = ws.ny;
            nx.resize((size_t)w * h); ny.resize((size_t)w * h);
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    const float sx = (x + 0.5f) * 0.5f - 0.5f, sy = (y + 0.5f) * 0.5f - 0.5f;
                    nx[(size_t)y * w + x] = 2.f * bilinear(fx.data(), c.w, c.h, sx, sy);
                    ny[(size_t)y * w + x] = 2.f * bilinear(fy.data(), c.w, c.h, sx, sy);
                }
            fx.swap(nx); fy.swap(ny);
        }
        refine(a[l], b[l], fx, fy, l == 0 ? 2 : 6, ws);
    }
}

/** a + (b − a)·f/256 on R and B at once, and on G, of two packed pixels (f = 0..256):
 *  0xFF00FF·256 still fits 32 bits, so two channels share one multiply. */
inline uint32_t lerpPacked(uint32_t a, uint32_t b, uint32_t f) {
    const uint32_t rb = (((a & 0xFF00FFu) * (256u - f) + (b & 0xFF00FFu) * f) >> 8) & 0xFF00FFu;
    const uint32_t g = (((a & 0x00FF00u) * (256u - f) + (b & 0x00FF00u) * f) >> 8) & 0x00FF00u;
    return rb | g;
}

/** Bilinear RGB of an ARGB image at (x, y), clamped to the edges; alpha is dropped. */
inline uint32_t sampleArgb(const uint32_t* px, int W, int H, float x, float y) {
    x = std::min(std::max(x, 0.f), (float)(W - 1));
    y = std::min(std::max(y, 0.f), (float)(H - 1));
    const int x0 = (int)x, y0 = (int)y;
    const int x1 = std::min(x0 + 1, W - 1), y1 = std::min(y0 + 1, H - 1);
    const uint32_t fx = (uint32_t)((x - x0) * 256.f + 0.5f), fy = (uint32_t)((y - y0) * 256.f + 0.5f);
    const uint32_t* r0 = px + (size_t)y0 * W;
    const uint32_t* r1 = px + (size_t)y1 * W;
    return lerpPacked(lerpPacked(r0[x0], r0[x1], fx), lerpPacked(r1[x0], r1[x1], fx), fy);
}

/** One output pixel of the warp: [prev] at −(dx, dy), [cur] at +(dx, dy), blended by wc/256. */
inline uint32_t warpPixel(const uint32_t* prev, const uint32_t* cur, int W, int H, int X, int Y,
                          float dx, float dy, uint32_t wc) {
    const uint32_t p0 = sampleArgb(prev, W, H, X - dx, Y - dy);
    const uint32_t p1 = sampleArgb(cur, W, H, X + dx, Y + dy);
    return 0xFF000000u | lerpPacked(p0, p1, wc);
}

#if defined(__GNUC__) && !defined(FRAME_INTERP_SCALAR)    // GCC, Clang (NDK, MinGW, Linux)
#define FRAME_INTERP_VEC 1
typedef uint32_t u32x4 __attribute__((vector_size(16)));
typedef int32_t i32x4 __attribute__((vector_size(16)));
typedef float f32x4 __attribute__((vector_size(16)));
typedef uint16_t u16x8 __attribute__((vector_size(16)));

#ifdef FRAME_INTERP_COUNT       // the tests: how many groups of 4 took the vector path
std::atomic<long> gVecGroups{0}, gPlainGroups{0};
#endif

inline u32x4 load4(const uint32_t* p) { u32x4 v; std::memcpy(&v, p, sizeof v); return v; }
inline f32x4 load4(const float* p) { f32x4 v; std::memcpy(&v, p, sizeof v); return v; }

/** [lerpPacked] on 4 pixels, a channel per 16-bit lane (255·256 fits): the multiplies are
 *  16-bit, which SSE2 has (it has no 32-bit one) and NEON does 8 at a time. Alpha comes out
 *  as a blend too, not 0: only the RGB of a result is used. */
inline u32x4 lerpPacked4(u32x4 a, u32x4 b, u32x4 f) {
    const u16x8 F = (u16x8)(f | f << 16), NF = (u16x8)((256u - f) | (256u - f) << 16);
    const u16x8 A = (u16x8)a, B = (u16x8)b;
    const u16x8 lo = ((A & 0xFF) * NF + (B & 0xFF) * F) >> 8;          // B, R
    const u16x8 hi = ((A >> 8) * NF + (B >> 8) * F) & 0xFF00;          // G, A
    return (u32x4)(lo | hi);
}

/**
 * [sampleArgb] at 4 points, with the same arithmetic per lane, when their left columns are
 * consecutive (x0, x0+1, x0+2, x0+3), they share a row y0, and neither x0+4 nor y0+1 is
 * past the edge (so no lane's right / lower neighbour is clamped): then the 4 pixels and
 * their neighbours are 2 rows of 5 side by side. False otherwise (nothing written).
 */
inline bool sample4(const uint32_t* px, int W, int H, f32x4 x, f32x4 y, u32x4& out) {
    const f32x4 zero = {0.f, 0.f, 0.f, 0.f};
    const f32x4 xMax = zero + (float)(W - 1), yMax = zero + (float)(H - 1);
    x = x < zero ? zero : x;                // std::max(x, 0.f) …
    x = xMax < x ? xMax : x;                // … std::min(·, W − 1), as in sampleArgb
    y = y < zero ? zero : y;
    y = yMax < y ? yMax : y;
    const i32x4 x0 = __builtin_convertvector(x, i32x4);
    const i32x4 y0 = __builtin_convertvector(y, i32x4);
    const int bx = x0[0], by = y0[0];
    if (bx + 4 > W - 1 || by + 1 > H - 1) return false;
    const i32x4 step = {0, 1, 2, 3};
    const i32x4 off = (x0 - step - bx) | (y0 - by);    // all 0 when consecutive on one row
    uint64_t o2[2];
    std::memcpy(o2, &off, sizeof o2);
    if (o2[0] | o2[1]) return false;
    const u32x4 fx = (u32x4)__builtin_convertvector((x - __builtin_convertvector(x0, f32x4)) * 256.f + 0.5f, i32x4);
    const u32x4 fy = (u32x4)__builtin_convertvector((y - __builtin_convertvector(y0, f32x4)) * 256.f + 0.5f, i32x4);
    const uint32_t* r0 = px + (size_t)by * W + bx;
    const uint32_t* r1 = r0 + W;
    out = lerpPacked4(lerpPacked4(load4(r0), load4(r0 + 1), fx),
                      lerpPacked4(load4(r1), load4(r1 + 1), fx), fy);
    return true;
}
#endif

/**
 * The first half of [interpolate]: the flow between the two fields in [ws] (normalised to the
 * display range) and the newer frame's blend weight, per field pixel, into ws.fx / ws.fy /
 * ws.wCur. [st] gets {flow ms, 0, share of occluded field pixels, mean |flow| in field px}.
 * False when most of the frame disagrees — a scene cut, the shutter — where an in-between
 * frame would only be a cross-fade of two pictures.
 */
bool prepareFlow(Workspace& ws, float st[4]) {
    using clock = std::chrono::steady_clock;
    const auto t0 = clock::now();
    flow(ws);       // first: it may grow the pyramid vectors, which moves ws.a[0] / ws.b[0]
    const Plane& p0 = ws.a[0];
    const Plane& p1 = ws.b[0];
    const int w = p0.w, h = p0.h;
    const size_t n = (size_t)w * h;
    const std::vector<float>& fx = ws.fx;
    const std::vector<float>& fy = ws.fy;

    // half-way agreement: weight of the newer frame per field pixel
    std::vector<float>& wCur = ws.wCur;
    wCur.resize(n);
    // row bands on the pool, each with its own counts
    constexpr int MAX_BANDS = 16;
    size_t occl[MAX_BANDS] = {};
    double mags[MAX_BANDS] = {};
    const int bands = std::max(1, std::min({WARP_THREADS, h / 8, MAX_BANDS}));
    pool().run(bands, [&](int i) {
        size_t oc = 0;
        double mg = 0.0;
        for (int y = h * i / bands; y < h * (i + 1) / bands; y++)
            for (int x = 0; x < w; x++) {
                const size_t k = (size_t)y * w + x;
                const float hx = 0.5f * fx[k], hy = 0.5f * fy[k];
                const float e = std::fabs(bilinear(p0.d.data(), w, h, x - hx, y - hy) -
                                          bilinear(p1.d.data(), w, h, x + hx, y + hy));
                const float s = std::min(std::max((e - CONS_LO) / (CONS_HI - CONS_LO), 0.f), 1.f);
                wCur[k] = 0.5f + 0.5f * s * s * (3.f - 2.f * s);
                if (e > CONS_HI) oc++;
                mg += std::sqrt(fx[k] * fx[k] + fy[k] * fy[k]);
            }
        occl[i] = oc; mags[i] = mg;
    });
    size_t occluded = 0;
    double mag = 0.0;
    for (int i = 0; i < bands; i++) { occluded += occl[i]; mag += mags[i]; }
    const auto t1 = clock::now();
    st[0] = std::chrono::duration<float, std::milli>(t1 - t0).count();
    st[1] = 0.f;
    st[2] = (float)occluded / (float)n;
    st[3] = (float)(mag / (double)n);
    // ordinary motion leaves a few % occluded (a fast pan's new border strip); a scene cut
    // still finds chance matches in flat areas, so it shows up as ~30-40 %, not 100 %
    if (st[2] > MAX_OCCLUDED || st[3] > MAX_MEAN_FLOW) return false;
    return true;
}

/** The second half: the in-between display frame from [prepareFlow]'s flow and weights,
 *  [prevPx] / [curPx] each sampled half-way along the flow and blended; [st][1] gets the
 *  warp's ms. */
void warp(Workspace& ws, const int32_t* prevPx, const int32_t* curPx,
          int W, int H, int32_t* out, float st[4]) {
    using clock = std::chrono::steady_clock;
    const auto t1 = clock::now();
    const int w = ws.a[0].w, h = ws.a[0].h;
    const std::vector<float>& fx = ws.fx;
    const std::vector<float>& fy = ws.fy;
    const std::vector<float>& wCur = ws.wCur;
    const auto* prev = reinterpret_cast<const uint32_t*>(prevPx);
    const auto* cur = reinterpret_cast<const uint32_t*>(curPx);
    const float sx = (float)W / w, sy = (float)H / h;
    // field coordinates of each output column (separable, computed once)
    std::vector<int>& cx0 = ws.cx0;
    std::vector<int>& cx1 = ws.cx1;
    std::vector<float>& cfx = ws.cfx;
    cx0.resize(W); cx1.resize(W); cfx.resize(W);
    for (int X = 0; X < W; X++) {
        const float lx = std::min(std::max((X + 0.5f) / sx - 0.5f, 0.f), (float)(w - 1));
        cx0[X] = (int)lx; cx1[X] = std::min(cx0[X] + 1, w - 1); cfx[X] = lx - cx0[X];
    }
    auto rows = [&](int yBegin, int yEnd) {
        // per output row: the flow and blend weight interpolated between two field rows
        // once, then out to every output column, so the per-pixel work is the two samples
        // (per thread — each band runs on its own thread — and kept between frames)
        thread_local std::vector<float> rdx, rdy, rwc, dxs, dys;
        thread_local std::vector<uint32_t> wcs;
        rdx.resize(w); rdy.resize(w); rwc.resize(w);
        dxs.resize(W); dys.resize(W); wcs.resize(W);
        for (int Y = yBegin; Y < yEnd; Y++) {
            const float ly = std::min(std::max((Y + 0.5f) / sy - 0.5f, 0.f), (float)(h - 1));
            const int r0 = (int)ly, r1 = std::min(r0 + 1, h - 1);
            const float t = ly - r0;
            for (int x = 0; x < w; x++) {
                const size_t k0 = (size_t)r0 * w + x, k1 = (size_t)r1 * w + x;
                rdx[x] = 0.5f * sx * (fx[k0] + (fx[k1] - fx[k0]) * t);
                rdy[x] = 0.5f * sy * (fy[k0] + (fy[k1] - fy[k0]) * t);
                rwc[x] = 256.f * (wCur[k0] + (wCur[k1] - wCur[k0]) * t);
            }
            for (int X = 0; X < W; X++) {
                const int a = cx0[X], b = cx1[X];
                const float u = cfx[X];
                dxs[X] = rdx[a] + (rdx[b] - rdx[a]) * u;
                dys[X] = rdy[a] + (rdy[b] - rdy[a]) * u;
                wcs[X] = (uint32_t)(rwc[a] + (rwc[b] - rwc[a]) * u + 0.5f);
            }
            uint32_t* o = reinterpret_cast<uint32_t*>(out) + (size_t)Y * W;
            int X = 0;
#ifdef FRAME_INTERP_VEC
            const f32x4 lane = {0.f, 1.f, 2.f, 3.f};
            const f32x4 yv = f32x4{0.f, 0.f, 0.f, 0.f} + (float)Y;
            for (; X + 4 <= W; X += 4) {
                const f32x4 xv = lane + (float)X;
                const f32x4 dx = load4(&dxs[X]), dy = load4(&dys[X]);
                u32x4 p0, p1;
                if (sample4(prev, W, H, xv - dx, yv - dy, p0) && sample4(cur, W, H, xv + dx, yv + dy, p1)) {
                    const u32x4 v = 0xFF000000u | lerpPacked4(p0, p1, load4(&wcs[X]));
                    std::memcpy(o + X, &v, sizeof v);
#ifdef FRAME_INTERP_COUNT
                    gVecGroups.fetch_add(1, std::memory_order_relaxed);
#endif
                } else {
                    for (int k = X; k < X + 4; k++)
                        o[k] = warpPixel(prev, cur, W, H, k, Y, dxs[k], dys[k], wcs[k]);
#ifdef FRAME_INTERP_COUNT
                    gPlainGroups.fetch_add(1, std::memory_order_relaxed);
#endif
                }
            }
#endif
            for (; X < W; X++) o[X] = warpPixel(prev, cur, W, H, X, Y, dxs[X], dys[X], wcs[X]);
        }
    };
    // the CPU is mostly idle while the GPU runs the upscaler: split the rows
    const int nThreads = std::max(1, std::min(WARP_THREADS, H / 64));
    pool().run(nThreads, [&](int i) { rows(H * i / nThreads, H * (i + 1) / nThreads); });
    st[1] = std::chrono::duration<float, std::milli>(clock::now() - t1).count();
}

/**
 * The frame half-way between two display frames. [ws] holds the fields they were upscaled
 * from, normalised to the display range; [st] gets {flow ms, warp ms, share of occluded
 * field pixels, mean |flow| in field px}. False (out untouched) as [prepareFlow].
 */
bool interpolate(Workspace& ws, const int32_t* prevPx, const int32_t* curPx,
                 int W, int H, int32_t* out, float st[4]) {
    if (!prepareFlow(ws, st)) return false;
    warp(ws, prevPx, curPx, W, H, out, st);
    return true;
}

/** float → IEEE 754 half, rounded to nearest even. The flow and the weights are far inside
 *  half's range: below 2⁻¹⁴ (subnormal) goes to 0, from 65504 up clamps to 65504. */
inline uint16_t toHalf(float f) {
    uint32_t x;
    std::memcpy(&x, &f, sizeof x);
    const uint32_t sign = (x >> 16) & 0x8000u;
    const uint32_t a = x & 0x7FFFFFFFu;
    if (a < 0x38800000u) return (uint16_t)sign;
    if (a >= 0x477FE000u) return (uint16_t)(sign | 0x7BFFu);
    const uint32_t r = a - 0x38000000u;                      // exponent rebiased, 127 → 15
    return (uint16_t)(sign | ((r + 0x0FFFu + ((r >> 13) & 1u)) >> 13));
}

/** [prepareFlow]'s result for a warp drawn elsewhere (the GPU, GpuWarp.kt): per field pixel
 *  {fx, fy (field px), the newer frame's weight, 1} as half floats — an RGBA_F16 bitmap. */
void flowHalf(const Workspace& ws, uint16_t* out) {
    const size_t n = (size_t)ws.a[0].w * ws.a[0].h;
    for (size_t k = 0; k < n; k++) {
        out[4 * k] = toHalf(ws.fx[k]);
        out[4 * k + 1] = toHalf(ws.fy[k]);
        out[4 * k + 2] = toHalf(ws.wCur[k]);
        out[4 * k + 3] = 0x3C00u;                            // 1.0
    }
}

}  // namespace

#ifndef FRAME_INTERP_NO_JNI
namespace {

/** The one workspace of both entry points: only the present thread calls in, one frame at a
 *  time (the CPU warp or the GPU's, as GpuWarp.kt decides per frame). */
Workspace& jniWorkspace() {
    static Workspace ws;
    if (ws.a.empty()) { ws.a.resize(1); ws.b.resize(1); }
    return ws;
}

/** The two w·h °C fields into [ws], normalised by the display range [lo]..[hi]. */
void loadFields(JNIEnv* env, Workspace& ws, jfloatArray jprevF, jfloatArray jcurF,
                int w, int h, float lo, float hi) {
    const size_t n = (size_t)w * h;
    Plane& p0 = ws.a[0];
    Plane& p1 = ws.b[0];
    p0.resize(w, h); p1.resize(w, h);
    const float inv = 1.f / std::max(hi - lo, 1e-3f);
    jfloat* a = env->GetFloatArrayElements(jprevF, nullptr);
    jfloat* b = env->GetFloatArrayElements(jcurF, nullptr);
    // a hot object far above the range would otherwise dominate every patch it touches
    for (size_t i = 0; i < n; i++) {
        p0.d[i] = std::min(std::max((a[i] - lo) * inv, -0.5f), 1.5f);
        p1.d[i] = std::min(std::max((b[i] - lo) * inv, -0.5f), 1.5f);
    }
    env->ReleaseFloatArrayElements(jprevF, a, JNI_ABORT);
    env->ReleaseFloatArrayElements(jcurF, b, JNI_ABORT);
}

}  // namespace

/**
 * prevField / curField  w·h °C (the fields the two display frames were upscaled from)
 * lo / hi               the current frame's display range: both fields are normalised by it
 * prevPx / curPx        outW·outH ARGB display frames
 * out                   outW·outH ARGB, the frame half-way between them
 * stats                 {flow ms, warp ms, share of occluded pixels, mean |flow| px}
 * See [interpolate] for when it returns false.
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_FrameInterp_nativeInterpolate(
        JNIEnv* env, jobject, jfloatArray jprevF, jfloatArray jcurF, jint w, jint h,
        jfloat lo, jfloat hi, jintArray jprevPx, jintArray jcurPx, jint W, jint H,
        jintArray jout, jfloatArray jstats) {
    const size_t n = (size_t)w * h;
    if (w < PATCH || h < PATCH || W < w || H < h) return JNI_FALSE;
    if (env->GetArrayLength(jprevF) < (jsize)n || env->GetArrayLength(jcurF) < (jsize)n) return JNI_FALSE;
    const size_t N = (size_t)W * H;
    if (env->GetArrayLength(jprevPx) < (jsize)N || env->GetArrayLength(jcurPx) < (jsize)N ||
        env->GetArrayLength(jout) < (jsize)N || env->GetArrayLength(jstats) < 4) return JNI_FALSE;

    Workspace& ws = jniWorkspace();
    loadFields(env, ws, jprevF, jcurF, w, h, lo, hi);

    float st[4];
#ifdef __ANDROID__
    // ART hands an array this big over in place (it is in the non-moving large-object space)
    jint* prevPx = env->GetIntArrayElements(jprevPx, nullptr);
    jint* curPx = env->GetIntArrayElements(jcurPx, nullptr);
    jint* out = env->GetIntArrayElements(jout, nullptr);
    const bool ok = interpolate(ws, prevPx, curPx, W, H, out, st);
    env->ReleaseIntArrayElements(jprevPx, prevPx, JNI_ABORT);
    env->ReleaseIntArrayElements(jcurPx, curPx, JNI_ABORT);
    env->ReleaseIntArrayElements(jout, out, ok ? 0 : JNI_ABORT);
#else
    // a desktop JVM copies each array into freshly allocated memory for GetIntArrayElements
    // (the output too, only to be overwritten): copy into buffers kept between frames instead,
    // and the result out once
    ws.prevPx.resize(N); ws.curPx.resize(N); ws.outPx.resize(N);
    env->GetIntArrayRegion(jprevPx, 0, (jsize)N, ws.prevPx.data());
    env->GetIntArrayRegion(jcurPx, 0, (jsize)N, ws.curPx.data());
    const bool ok = interpolate(ws, ws.prevPx.data(), ws.curPx.data(), W, H, ws.outPx.data(), st);
    if (ok) env->SetIntArrayRegion(jout, 0, (jsize)N, ws.outPx.data());
#endif
    env->SetFloatArrayRegion(jstats, 0, 4, st);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/**
 * The first half of nativeInterpolate, for the warp drawn on the GPU (GpuWarp.kt): the same
 * fields and range in; per field pixel {fx, fy (field px), the newer frame's weight, 1} out
 * as half floats into [jout], a direct buffer of at least w·h·8 bytes (an RGBA_F16 bitmap's
 * pixels). stats as nativeInterpolate's, with no warp time; false as it, [jout] then untouched.
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_FrameInterp_nativeFlowHalf(
        JNIEnv* env, jobject, jfloatArray jprevF, jfloatArray jcurF, jint w, jint h,
        jfloat lo, jfloat hi, jobject jout, jfloatArray jstats) {
    const size_t n = (size_t)w * h;
    if (w < PATCH || h < PATCH) return JNI_FALSE;
    if (env->GetArrayLength(jprevF) < (jsize)n || env->GetArrayLength(jcurF) < (jsize)n ||
        env->GetArrayLength(jstats) < 4) return JNI_FALSE;
    auto* dst = static_cast<uint16_t*>(env->GetDirectBufferAddress(jout));
    if (dst == nullptr || env->GetDirectBufferCapacity(jout) < (jlong)(n * 8)) return JNI_FALSE;

    Workspace& ws = jniWorkspace();
    loadFields(env, ws, jprevF, jcurF, w, h, lo, hi);
    float st[4];
    const bool ok = prepareFlow(ws, st);
    if (ok) flowHalf(ws, dst);
    env->SetFloatArrayRegion(jstats, 0, 4, st);
    return ok ? JNI_TRUE : JNI_FALSE;
}
#endif  // FRAME_INTERP_NO_JNI
