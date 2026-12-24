// Tests for the thermal SR's post-processing (app/src/main/cpp/sr_core.h), shared by the
// phone and the desktop: the 3×3 neighbour range and the range guard + palette. The guard
// is what keeps the network from inventing heat: every output pixel stays within the
// bilinearly upsampled min / max of its 3×3 neighbourhood in the real frame (± 1 %).
// Run: sh run.sh   (host g++; no ncnn, no JNI)
#include "../../../app/src/main/cpp/sr_core.h"

#include <chrono>
#include <cinttypes>
#include <cmath>
#include <cstdio>
#include <string>
#include <random>
#include <vector>

struct S {
    std::vector<float> gmin, gmax, tfx;
    std::vector<int> tx0, tx1;
};

static int failures = 0;
#define CHECK(c, ...) do { if (!(c)) { failures++; std::printf("FAIL %s:%d: ", __FILE__, __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); } } while (0)

static std::vector<float> field(int w, int h, unsigned seed) {
    std::mt19937 r(seed);
    std::normal_distribution<float> n(0.f, 0.02f);
    std::vector<float> x(w * h);
    for (int y = 0; y < h; y++)
        for (int i = 0; i < w; i++)
            x[y * w + i] = std::fmin(1.f, std::fmax(0.f, 0.4f + 0.3f * std::exp(-((i - 50) * (i - 50) + (y - 40) * (y - 40)) / 200.f) + n(r)));
    return x;
}

static void neighbourRangeMatchesBruteForce() {
    const int w = 37, h = 23;
    auto x = field(w, h, 1);
    std::vector<float> mn, mx;
    srcore::neighbourRange(x.data(), w, h, mn, mx);
    for (int y = 0; y < h; y++)
        for (int i = 0; i < w; i++) {
            float a = 1e9f, b = -1e9f;
            for (int dy = -1; dy <= 1; dy++)
                for (int dx = -1; dx <= 1; dx++) {
                    int yy = y + dy, xx = i + dx;
                    if (yy < 0 || yy >= h || xx < 0 || xx >= w) continue;
                    a = std::fmin(a, x[yy * w + xx]); b = std::fmax(b, x[yy * w + xx]);
                }
            CHECK(mn[y * w + i] == a && mx[y * w + i] == b, "range at %d,%d", i, y);
        }
}

// identity palette: the output is the guarded value in 1/255 steps
static void guardKeepsInventedHeatOut() {
    const int w = 160, h = 120, ow = w * 4, oh = h * 4;
    auto x = field(w, h, 2);
    S s;
    srcore::neighbourRange(x.data(), w, h, s.gmin, s.gmax);
    std::vector<int> lut(256);
    for (int i = 0; i < 256; i++) lut[i] = i;
    // a network output with hot and cold spots that are not in the frame
    std::vector<float> o(ow * oh);
    std::mt19937 r(3);
    for (int y = 0; y < oh; y++)
        for (int i = 0; i < ow; i++) o[y * ow + i] = x[(y / 4) * w + i / 4] + ((r() % 97 == 0) ? ((r() & 1) ? 0.5f : -0.5f) : 0.f);
    std::vector<int> argb(ow * oh);
    srcore::guardPalette(&s, o.data(), (const float*)nullptr, (const float*)nullptr, w, h, lut.data(), argb.data());
    // the bound for each output pixel, as the guard computes it (bilinear taps of its 3×3 range)
    int worst = 0;
    for (int oy = 0; oy < oh; oy++)
        for (int ox = 0; ox < ow; ox++) {
            int x0, x1, y0, y1; float fx, fy;
            srcore::tap4(ox, w, x0, x1, fx); srcore::tap4(oy, h, y0, y1, fy);
            auto bl = [&](const std::vector<float>& g) {
                float a = g[y0 * w + x0] + fx * (g[y0 * w + x1] - g[y0 * w + x0]);
                float b = g[y1 * w + x0] + fx * (g[y1 * w + x1] - g[y1 * w + x0]);
                return a + fy * (b - a);
            };
            float hi = std::fmin(1.f, bl(s.gmax) + srcore::GUARD_MARGIN_HI), lo = std::fmax(0.f, bl(s.gmin) - srcore::GUARD_MARGIN_LO);
            int v = argb[oy * ow + ox];
            int over = std::max(v - (int)std::lround(hi * 255.f), (int)std::lround(lo * 255.f) - v);
            worst = std::max(worst, over);
        }
    CHECK(worst <= 1, "guarded output beyond its neighbour range by %d / 255", worst);
}

static void bandsGiveTheSameImage() {
    const int w = 64, h = 48, ow = w * 4, oh = h * 4;
    auto x = field(w, h, 4);
    S s;
    srcore::neighbourRange(x.data(), w, h, s.gmin, s.gmax);
    std::vector<int> lut(256);
    for (int i = 0; i < 256; i++) lut[i] = i * 65793;
    std::vector<float> o0(ow * oh), o1(ow * oh), o2(ow * oh);
    std::mt19937 r(5);
    std::uniform_real_distribution<float> u(0.f, 1.f);
    for (auto* v : {&o0, &o1, &o2}) for (auto& f : *v) f = u(r);
    std::vector<int> whole(ow * oh), banded(ow * oh);
    srcore::guardPalette(&s, o0.data(), o1.data(), o2.data(), w, h, lut.data(), whole.data());
    srcore::guardTaps(&s, w);
    for (int b = 0; b < 4; b++)
        srcore::guardPaletteRows(&s, o0.data(), o1.data(), o2.data(), w, h, lut.data(), banded.data(), b * oh / 4, (b + 1) * oh / 4);
    CHECK(whole == banded, "row bands differ from the single pass");
}

// The guard's output over odd and real sizes, 1- and 3-channel, with values past both ends of
// the range (±inf too): printed as hashes, which run.sh compares with the same file built
// with SR_CORE_SCALAR (the per-pixel code), bit for bit.
static void guardHashes(bool bench) {
    for (int w : {1, 2, 3, 5, 37, 160, 256}) {
        const int h = std::max(1, w * 3 / 4), ow = w * 4, oh = h * 4;
        auto x = field(w, h, 6 + w);
        S s;
        srcore::neighbourRange(x.data(), w, h, s.gmin, s.gmax);
        std::vector<int> lut(256);
        for (int i = 0; i < 256; i++) lut[i] = i * 65793;
        std::vector<float> o0(ow * oh), o1(ow * oh), o2(ow * oh);
        std::mt19937 r(7 + w);
        std::uniform_real_distribution<float> u(-0.3f, 1.3f);
        for (auto* v : {&o0, &o1, &o2}) for (auto& f : *v) f = u(r);
        o0[0] = INFINITY; o0[ow * oh / 2] = -INFINITY; o0[ow * oh - 1] = INFINITY;
        for (int rgb = 0; rgb < 2; rgb++) {
            std::vector<int> out(ow * oh);
            const float* p1 = rgb ? o1.data() : nullptr;
            const float* p2 = rgb ? o2.data() : nullptr;
            srcore::guardPalette(&s, o0.data(), p1, p2, w, h, lut.data(), out.data());
            uint64_t hash = 1469598103934665603ull;
            for (int v : out) hash = (hash ^ (uint32_t)v) * 1099511628211ull;
            std::printf("guard %dx%d %s %016" PRIx64 "\n", w, h, rgb ? "rgb" : "mono", hash);
            if (bench && (w == 160 || w == 256)) {
                const int n = 200;
                const auto t0 = std::chrono::steady_clock::now();
                for (int i = 0; i < n; i++) srcore::guardPalette(&s, o0.data(), p1, p2, w, h, lut.data(), out.data());
                const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count() / n;
                std::fprintf(stderr, "bench guard %dx%d %s: %.3f ms (one thread)\n", w, h, rgb ? "rgb" : "mono", ms);
            }
        }
    }
}

int main(int argc, char** argv) {
    neighbourRangeMatchesBruteForce();
    guardKeepsInventedHeatOut();
    bandsGiveTheSameImage();
    guardHashes(argc > 1 && std::string(argv[1]) == "bench");
    std::printf(failures ? "%d FAILED\n" : "sr_core: all passed\n", failures);
    return failures ? 1 : 0;
}
