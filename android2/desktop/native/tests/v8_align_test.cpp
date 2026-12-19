// Tests for v8's multi-frame alignment (app/src/main/cpp/v8_align.h, the phone's SR input):
// synthetic bursts with known sub-pixel shifts against the truth, the history frames in
// parallel against one after another (bit for bit), and lines that run.sh compares with the
// plain per-pixel build (V8_ALIGN_SCALAR): the same whole-pixel moves, the remainders within
// 1e-3 px (the vector sums add in another order).
// Run: sh run.sh   (BENCH=1 also times it)
#include "../../../app/src/main/cpp/v8_align.h"
#include "../../../app/src/main/cpp/row_pool.h"

#include <chrono>
#include <cinttypes>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

static int failures = 0;
#define CHECK(c, ...) do { if (!(c)) { failures++; std::printf("FAIL %s:%d: ", __FILE__, __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); } } while (0)

/** A smooth scene with some structure, display scale (0..1), at any real position. */
static float scene(float x, float y) {
    return 0.45f + 0.12f * std::sin(0.21f * x + 0.4f) * std::cos(0.17f * y - 0.3f)
         + 0.08f * std::sin(0.07f * x + 0.11f * y)
         + 0.25f * std::exp(-((x - 60) * (x - 60) + (y - 45) * (y - 45)) / 180.f)
         + 0.15f * std::exp(-((x - 110) * (x - 110) + (y - 80) * (y - 80)) / 90.f);
}

/** Current frame first, then hist_k(p) = scene(p − d_k), so hist_k(p + d_k) = cur(p). */
static std::vector<float> burst(int w, int h, const std::vector<float>& d) {
    const int F = (int)d.size() / 2 + 1;
    std::vector<float> p((size_t)F * w * h);
    for (int k = 0; k < F; k++) {
        const float sx = k ? d[2 * (k - 1)] : 0.f, sy = k ? d[2 * (k - 1) + 1] : 0.f;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) p[(size_t)k * w * h + y * w + x] = scene(x - sx, y - sy);
    }
    return p;
}

static uint64_t hashOf(const float* v, size_t n) {
    uint64_t hsh = 1469598103934665603ull;
    for (size_t i = 0; i < n; i++) { uint32_t u; std::memcpy(&u, v + i, 4); hsh = (hsh ^ u) * 1099511628211ull; }
    return hsh;
}

struct Pool {     // the pool lives for the process, as the app's (never destroyed: detached workers)
    RowPool* pool = new RowPool(3);
    void operator()(int parts, const std::function<void(int)>& fn) { pool->run(parts, fn); }
};

int main(int argc, char** argv) {
    const bool bench = argc > 1 && std::string(argv[1]) == "bench";
    Pool par;
    struct Case { int w, h; std::vector<float> d; };
    const Case cases[] = {
        {160, 120, {1.3f, -0.7f, -2.2f, 0.4f}},
        {160, 120, {0.3f, 0.2f, 3.4f, -1.2f, -5.6f, 2.3f, 7.3f, 6.6f}},
        {256, 192, {-0.8f, 1.1f, 2.7f, -3.3f}},
        {256, 192, {0.f, 0.f, 4.2f, 1.6f}},          // the first history frame is the current one
    };
    for (const Case& c : cases) {
        const int F = (int)c.d.size() / 2 + 1;
        const size_t n = (size_t)c.w * c.h;
        const std::vector<float> src = burst(c.w, c.h, c.d);
        std::vector<float> a = src, b = src, fa(2 * (F - 1)), fb(2 * (F - 1));
        v8align::Scratch sa, sb;
        v8align::alignBurst(a.data(), F, c.w, c.h, sa, fa.data());
        v8align::alignBurst(b.data(), F, c.w, c.h, sb, fb.data(), par);
        CHECK(a == b && fa == fb, "%dx%d F=%d: parallel frames differ from one after another", c.w, c.h, F);
        for (int k = 1; k < F; k++) {
            const float tx = c.d[2 * (k - 1)], ty = c.d[2 * (k - 1) + 1];
            const float ex = tx - std::round(tx), ey = ty - std::round(ty);
            const float gx = fa[2 * (k - 1)], gy = fa[2 * (k - 1) + 1];
            CHECK(std::fabs(gx - ex) < 0.05f && std::fabs(gy - ey) < 0.05f,
                  "%dx%d F=%d k=%d: remainder (%.3f, %.3f), truth (%.3f, %.3f)", c.w, c.h, F, k, gx, gy, ex, ey);
            std::printf("v8 %dx%d F=%d k=%d %016" PRIx64 " %.6f %.6f\n", c.w, c.h, F, k,
                        hashOf(a.data() + k * n, n), gx, gy);
        }
        if (bench && F == 3) {
            const int reps = 300;
            for (int mode = 0; mode < 2; mode++) {
                double ms = 0;
                for (int i = 0; i < reps; i++) {
                    std::vector<float> p = src;
                    const auto t0 = std::chrono::steady_clock::now();
                    if (mode) v8align::alignBurst(p.data(), F, c.w, c.h, sb, fb.data(), par);
                    else v8align::alignBurst(p.data(), F, c.w, c.h, sa, fa.data());
                    ms += std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
                }
                std::fprintf(stderr, "bench v8 align %dx%d F=%d: %.3f ms (%s)\n", c.w, c.h, F, ms / reps,
                             mode ? "frames in parallel" : "one thread");
            }
        }
    }
    std::printf(failures ? "%d FAILED\n" : "v8_align: all passed\n", failures);
    return failures ? 1 : 0;
}
