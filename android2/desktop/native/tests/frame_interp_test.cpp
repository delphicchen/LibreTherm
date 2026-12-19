// Frame interpolation (app/src/main/cpp/frame_interp.cpp, shared by the phone and the
// desktop): the warp's 4-pixel vector path must give the same frame, bit for bit, as the
// plain per-pixel code. run.sh builds this twice, as is and with -DFRAME_INTERP_SCALAR, and
// compares what the two print: one hash per case (pans, a rotation, a zoom, big moves at
// the edges, no motion, noise, sizes whose width is not a multiple of 4). It also prints how
// many groups of 4 took the vector path, so a pass cannot come from never taking it, and the
// warp's time on a 480×640 frame (bench). And the GPU warp's input (flowHalf): the flow and
// the weights as half floats, each within half's rounding of the values the CPU warp uses.
// And the flow itself, every 37th field pixel: run.sh compares it with the plain patch fits'
// (-DFRAME_INTERP_FLOW_SCALAR) within a tolerance — the vector sums add in another order.
// Run: sh run.sh   (host g++; no JNI)
#define FRAME_INTERP_NO_JNI
#define FRAME_INTERP_COUNT
#include "../../../app/src/main/cpp/frame_interp.cpp"

#include <cinttypes>
#include <cstdio>
#include <random>
#include <string>

namespace {

struct Motion { float dx, dy, rotDeg, zoom; };

/** IEEE 754 half → float (normal numbers and 0: all flowHalf writes). */
float fromHalf(uint16_t h) {
    if ((h & 0x7FFFu) == 0) return (h & 0x8000u) ? -0.f : 0.f;
    const uint32_t x = ((uint32_t)(h & 0x8000u) << 16) | ((((h >> 10) & 0x1Fu) + 112u) << 23) | ((uint32_t)(h & 0x3FFu) << 13);
    float f;
    std::memcpy(&f, &x, sizeof f);
    return f;
}

/** A smooth scene (blobs + a gradient) moved by [m] about the centre, plus sensor noise. */
void field(int w, int h, const Motion& m, unsigned seed, float noise, std::vector<float>& out) {
    std::mt19937 r(seed);
    std::normal_distribution<float> n(0.f, noise);
    const float cx = w * 0.5f, cy = h * 0.5f;
    const float a = m.rotDeg * 3.14159265f / 180.f, c = std::cos(a), s = std::sin(a);
    out.resize((size_t)w * h);
    for (int y = 0; y < h; y++)
        for (int x = 0; x < w; x++) {
            // the point of the original scene that lands on (x, y)
            const float ux = (x - cx - m.dx) / m.zoom, uy = (y - cy - m.dy) / m.zoom;
            const float px = c * ux + s * uy + cx, py = -s * ux + c * uy + cy;
            float v = 0.15f + 0.002f * px + 0.001f * py;
            v += 0.6f * std::exp(-((px - 0.3f * w) * (px - 0.3f * w) + (py - 0.4f * h) * (py - 0.4f * h)) / (0.01f * w * w));
            v += 0.4f * std::exp(-((px - 0.7f * w) * (px - 0.7f * w) + (py - 0.6f * h) * (py - 0.6f * h)) / (0.004f * w * w));
            v += 0.2f * std::sin(px * 0.35f) * std::cos(py * 0.27f);
            out[(size_t)y * w + x] = v + n(r);
        }
}

/** The display frame of a field: bilinear to W×H, a palette, and a fine texture. */
void display(const std::vector<float>& f, int w, int h, int W, int H, std::vector<int32_t>& out) {
    out.resize((size_t)W * H);
    for (int Y = 0; Y < H; Y++)
        for (int X = 0; X < W; X++) {
            const float fx = std::min(std::max((X + 0.5f) * w / W - 0.5f, 0.f), (float)(w - 1));
            const float fy = std::min(std::max((Y + 0.5f) * h / H - 0.5f, 0.f), (float)(h - 1));
            float v = bilinear(f.data(), w, h, fx, fy) + (((X >> 1) + (Y >> 1)) & 1 ? 0.03f : 0.f);
            v = std::min(std::max(v, 0.f), 1.f);
            const uint32_t R = (uint32_t)(255.f * v), G = (uint32_t)(255.f * v * v), B = (uint32_t)(255.f * (1.f - v));
            out[(size_t)Y * W + X] = (int32_t)(0xFF000000u | R << 16 | G << 8 | B);
        }
}

uint64_t fnv(const int32_t* p, size_t n) {
    uint64_t hsh = 1469598103934665603ull;
    const auto* b = reinterpret_cast<const unsigned char*>(p);
    for (size_t i = 0; i < n * 4; i++) { hsh ^= b[i]; hsh *= 1099511628211ull; }
    return hsh;
}

struct Case { const char* name; int w, h, W, H; Motion m; float noise; };

}  // namespace

int main(int argc, char** argv) {
    const bool bench = argc > 1 && std::string(argv[1]) == "bench";
    const Case cases[] = {
        {"pan 1.3,-0.7 120x160>480x640", 120, 160, 480, 640, {1.3f, -0.7f, 0.f, 1.f}, 0.003f},
        {"pan 0.4,0.2 160x120>640x480", 160, 120, 640, 480, {0.4f, 0.2f, 0.f, 1.f}, 0.003f},
        {"rotate 2deg 120x160>480x640", 120, 160, 480, 640, {0.f, 0.f, 2.f, 1.f}, 0.003f},
        {"zoom 1.04 160x120>640x480", 160, 120, 640, 480, {0.f, 0.f, 0.f, 1.04f}, 0.003f},
        {"pan 5,-4 to the edges 120x160>480x640", 120, 160, 480, 640, {5.f, -4.f, 0.f, 1.f}, 0.003f},
        {"still 120x160>480x640", 120, 160, 480, 640, {0.f, 0.f, 0.f, 1.f}, 0.003f},
        {"noisy pan 256x192>512x384", 256, 192, 512, 384, {2.2f, 1.1f, 1.f, 1.f}, 0.02f},
        {"pan, width not a multiple of 4: 122x90>366x270", 122, 90, 366, 270, {0.9f, 0.6f, 0.f, 1.f}, 0.003f},
        {"pan 2.6,1.9 ratio 3: 100x80>301x241", 100, 80, 301, 241, {2.6f, 1.9f, 0.5f, 1.f}, 0.003f},
    };
    Workspace ws;
    ws.a.resize(1); ws.b.resize(1);
    std::vector<float> f0, f1;
    std::vector<int32_t> d0, d1, out;
    for (const Case& c : cases) {
        const int ci = (int)(&c - cases);
        field(c.w, c.h, {0.f, 0.f, 0.f, 1.f}, 1, c.noise, f0);
        field(c.w, c.h, c.m, 2, c.noise, f1);
        display(f0, c.w, c.h, c.W, c.H, d0);
        display(f1, c.w, c.h, c.W, c.H, d1);
        uint64_t hashes[2] = {};
        bool oks[2] = {};
        for (int rep = 0; rep < 2; rep++) {          // twice: the flow must be repeatable
            ws.a[0].resize(c.w, c.h); ws.b[0].resize(c.w, c.h);
            ws.a[0].d = f0; ws.b[0].d = f1;
            out.assign((size_t)c.W * c.H, 0);
            float st[4];
            oks[rep] = interpolate(ws, d0.data(), d1.data(), c.W, c.H, out.data(), st);
            hashes[rep] = fnv(out.data(), out.size());
        }
        if (hashes[0] != hashes[1] || oks[0] != oks[1]) {
            std::printf("FAIL not repeatable: %s\n", c.name);
            return 1;
        }
        std::printf("%-48s ok=%d hash=%016" PRIx64 "\n", c.name, oks[0] ? 1 : 0, hashes[0]);
        for (size_t k = 0; k < (size_t)c.w * c.h; k += 37)
            std::printf("flow c%d %zu %.6f %.6f\n", ci, k, ws.fx[k], ws.fy[k]);
        if (oks[0]) {
            // the half floats GpuWarp.kt gets, against the floats the CPU warp just used
            const size_t n = (size_t)c.w * c.h;
            std::vector<uint16_t> hf(4 * n);
            flowHalf(ws, hf.data());
            double worst = 0;
            for (size_t k = 0; k < n; k++) {
                const float want[4] = {ws.fx[k], ws.fy[k], ws.wCur[k], 1.f};
                for (int ch = 0; ch < 4; ch++) {
                    const float got = fromHalf(hf[4 * k + ch]);
                    // half: 11 significant bits; below 2^-14 it is 0
                    const double tol = std::max(std::fabs(want[ch]) * 0x1p-11, 0x1p-14);
                    worst = std::max(worst, std::fabs(got - want[ch]) / tol);
                }
            }
            if (worst > 1.0) { std::printf("FAIL half flow off by %.2f of its rounding: %s\n", worst, c.name); return 1; }
        }
    }
#ifdef FRAME_INTERP_VEC
    const long v = gVecGroups.load(), p = gPlainGroups.load();
    std::fprintf(stderr, "vector path: %ld of %ld groups of 4 (%.1f %%)\n", v, v + p, 100.0 * v / std::max(v + p, 1L));
    if (v == 0) { std::printf("FAIL the vector path never ran\n"); return 1; }
#endif
    if (bench) {
        const Case& c = cases[0];
        field(c.w, c.h, {0.f, 0.f, 0.f, 1.f}, 1, c.noise, f0);
        field(c.w, c.h, c.m, 2, c.noise, f1);
        display(f0, c.w, c.h, c.W, c.H, d0);
        display(f1, c.w, c.h, c.W, c.H, d1);
        double flowMs = 0, warpMs = 0;
        const int n = 60;
        for (int i = 0; i < n + 5; i++) {
            ws.a[0].d = f0; ws.b[0].d = f1;
            float st[4];
            interpolate(ws, d0.data(), d1.data(), c.W, c.H, out.data(), st);
            if (i >= 5) { flowMs += st[0]; warpMs += st[1]; }   // after a warm-up
        }
        std::fprintf(stderr, "bench %s: flow %.2f ms, warp %.2f ms (%d threads)\n", c.name, flowMs / n, warpMs / n, WARP_THREADS);
    }
    return 0;
}
