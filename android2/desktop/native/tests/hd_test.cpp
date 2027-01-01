// Tests for the phone's "high quality" picture (app/src/main/cpp): Thermal SR's pictures averaged
// over time (sr_accum.h), their finish (sr_finish.h) and the fused picture from the visible
// camera's large frames (fusion_hd.h). Synthetic scenes with a known truth.
// Run: sh run.sh   (BENCH=1 also times it)
#include "../../../app/src/main/cpp/fusion_hd.h"
#include "../../../app/src/main/cpp/row_pool.h"
#include "../../../app/src/main/cpp/sr_detail.h"
#include "../../../app/src/main/cpp/sr_finish.h"

#include <chrono>
#include <cstdio>
#include <functional>
#include <random>
#include <string>
#include <vector>

static int failures = 0;
#define CHECK(c, ...) do { if (!(c)) { failures++; std::printf("FAIL %s:%d: ", __FILE__, __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); } } while (0)

using Vec = std::vector<float>;
struct Pool {     // lives for the process, as the app's (never destroyed: detached workers)
    RowPool* pool = new RowPool(3);
    void operator()(int parts, const std::function<void(int)>& fn) { pool->run(parts, fn); }
} par;

const int w = 120, h = 160, W = 4 * w, H = 4 * h;

/** A scene in 0..1 at any place, in sensor pixels. */
static float scene(float x, float y) {
    const float blocks = ((int)std::floor(x / 17.f) + (int)std::floor(y / 13.f)) & 1 ? 0.10f : 0.f;
    return 0.42f + 0.12f * std::sin(0.21f * x + 0.4f) * std::cos(0.17f * y - 0.3f) + blocks + 0.03f * std::sin(1.3f * x + 0.9f * y);
}
/** One that never repeats (the first one does, every 30 pixels or so): smooth random patches. */
static float patches(float x, float y) {
    auto at = [](int i, int j) {
        uint32_t q = (uint32_t)i * 374761393u + (uint32_t)j * 668265263u;
        q = (q ^ (q >> 13)) * 1274126177u;
        return (float)((q ^ (q >> 16)) & 0xFFFF) / 65535.f;
    };
    float v = 0.2f;
    for (float size : {23.f, 7.f}) {
        const float u = x / size, t = y / size, i = std::floor(u), j = std::floor(t);
        const float a = (u - i) * (u - i) * (3 - 2 * (u - i)), b = (t - j) * (t - j) * (3 - 2 * (t - j));
        v += (size > 10 ? 0.45f : 0.15f) * ((at(i, j) * (1 - a) + at(i + 1, j) * a) * (1 - b) + (at(i, j + 1) * (1 - a) + at(i + 1, j + 1) * a) * b);
    }
    return v;
}
struct Frame { Vec truth, net, field; };
/** The scene moved by (sx, sy), as the network's picture (its own noise) and the sensor's field;
 *  [hot]: something warm at that sensor place; [turn] (radians), [zoom]: about the picture's middle. */
static Frame shoot(float sx, float sy, std::mt19937& rng, int hot = -1, float turn = 0, float zoom = 1,
                   float (*what)(float, float) = scene) {
    const float ca = std::cos(turn) / zoom, sa = std::sin(turn) / zoom, mx = 0.5f * w - 0.5f, my = 0.5f * h - 0.5f;
    std::normal_distribution<float> netN(0.f, 0.02f), senN(0.f, 0.012f);
    Frame f{Vec(16 * w * h), Vec(16 * w * h), Vec(w * h, 0.f)};
    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
        const float u = (x + 0.5f) / 4 - 0.5f, v = (y + 0.5f) / 4 - 0.5f;
        float t = what(mx + ca * (u - mx) - sa * (v - my) + sx, my + sa * (u - mx) + ca * (v - my) + sy);
        if (hot >= 0 && (u - hot) * (u - hot) + (v - 80) * (v - 80) < 64) t = 0.9f;
        f.truth[y * W + x] = t; f.net[y * W + x] = t; f.field[(y / 4) * w + x / 4] += t / 16;
    }
    // the network's mistakes are blotches of about a sensor pixel
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
        const float e = netN(rng);
        for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) f.net[(4 * y + j) * W + 4 * x + i] += e;
        f.field[y * w + x] += senN(rng);
    }
    return f;
}
static double rms(const Vec& a, const Vec& b, int x0 = 40, int x1 = W - 40, int y0 = 40, int y1 = H - 40) {
    double s = 0; long n = 0;
    for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) { const double d = a[y * W + x] - b[y * W + x]; s += d * d; n++; }
    return std::sqrt(s / n);
}

static void averaging() {
    std::mt19937 rng(7);
    sraccum::State s; double one = 0, avg = 0; int n = 0;
    Frame f;
    for (int k = 0; k < 24; k++) {              // a hand's slow drift
        f = shoot(0.37f * k, 0.21f * k, rng);
        Vec pic = f.net;
        const bool ok = sraccum::accumulate(s, pic.data(), f.field.data(), f.field.data(), w, h, 0, 1, sraccum::Params(), 4, par);
        CHECK(ok == (k > 0), "frame %d averaged: %d", k, ok);
        if (k > 0) CHECK(std::fabs(s.m.dx - 0.37f) < 0.25f && std::fabs(s.m.dy - 0.21f) < 0.25f, "frame %d shift %.2f %.2f", k, s.m.dx, s.m.dy);
        if (k > 11) { one += rms(f.net, f.truth); avg += rms(pic, f.truth); n++; }
    }
    CHECK(avg < 0.6 * one, "averaging: error %.4f, one frame's %.4f", avg / n, one / n);
    std::printf("hd: averaged over time %.4f from the truth, one frame %.4f\n", avg / n, one / n);

    // the same frame in one piece and in four
    sraccum::State a = s, b = s; Vec p = f.net, q = f.net;
    sraccum::accumulate(a, p.data(), f.field.data(), f.field.data(), w, h, 0, 1);
    sraccum::accumulate(b, q.data(), f.field.data(), f.field.data(), w, h, 0, 1, sraccum::Params(), 4, par);
    CHECK(p == q && a.model == b.model, "the threads' rows differ from one thread's");

    // a gliding display range: the same scene on [lo, hi] = [-0.5, 1.5], back in 0..1 units
    sraccum::State g; double err = 0;
    for (int k = 0; k < 16; k++) {
        const float lo = -0.03f * k, hi = 1 + 0.05f * k;
        f = shoot(0.3f * k, 0, rng);
        Vec pic(f.net), fl(f.field), back(f.net.size());
        for (float& v : pic) v = (v - lo) / (hi - lo);
        for (float& v : fl) v = (v - lo) / (hi - lo);
        sraccum::accumulate(g, pic.data(), fl.data(), fl.data(), w, h, lo, hi, sraccum::Params(), 4, par);
        for (size_t i = 0; i < pic.size(); i++) back[i] = pic[i] * (hi - lo) + lo;
        if (k == 15) err = rms(back, f.truth);
    }
    CHECK(err < 0.7 * one / n, "gliding range: error %.4f", err);

    // another scene: the first picture of it passes as it came
    Frame c = shoot(400.f, 300.f, rng); Vec pic = c.net;
    const bool ok = sraccum::accumulate(s, pic.data(), c.field.data(), c.field.data(), w, h, 0, 1, sraccum::Params(), 4, par);
    CHECK(rms(pic, c.truth) < 1.1 * rms(c.net, c.truth), "a new scene keeps %s of the old one: %.4f", ok ? "some" : "none", rms(pic, c.truth));
}

/** A hand that turns the phone and steps closer while it drifts: the corners as good as the middle. */
static void turning() {
    std::mt19937 rng(11);
    sraccum::State s; double one = 0, avg = 0, mid = 0; int n = 0;
    const float turn = 0.4f * 3.14159265f / 180, zoom = 1.003f;
    for (int k = 0; k < 24; k++) {
        const Frame f = shoot(0.3f * k, -0.2f * k, rng, -1, turn * k, std::pow(zoom, (float)k));
        Vec pic = f.net;
        sraccum::accumulate(s, pic.data(), f.field.data(), f.field.data(), w, h, 0, 1, sraccum::Params(), 4, par);
        if (k < 12) continue;
        // hist = the frame before: a place there is the present one turned back and drawn together
        CHECK(std::fabs(std::fabs(s.m.yx) - turn) < 0.0015f && std::fabs(s.m.yx + s.m.xy) < 0.0015f, "frame %d turn %.4f, true %.4f", k, s.m.yx, turn);
        CHECK(std::fabs(std::fabs(s.m.xx) - 0.003f) < 0.0015f && std::fabs(s.m.xx - s.m.yy) < 0.0015f, "frame %d zoom %.4f %.4f", k, s.m.xx, s.m.yy);
        for (int c = 0; c < 4; c++) {
            const int x = c & 1 ? W - 110 : 14, y = c & 2 ? H - 110 : 14;
            one += rms(f.net, f.truth, x, x + 96, y, y + 96) / 4; avg += rms(pic, f.truth, x, x + 96, y, y + 96) / 4;
        }
        mid += rms(pic, f.truth, W / 2 - 60, W / 2 + 60, H / 2 - 60, H / 2 + 60); n++;
    }
    CHECK(avg < 0.65 * one && avg < 1.35 * mid, "turning: corners %.4f, the middle %.4f, one frame %.4f", avg / n, mid / n, one / n);
    std::printf("hd: a turning hand: corners %.4f from the truth, the middle %.4f, one frame %.4f\n", avg / n, mid / n, one / n);

    // movedRow against a smooth function anywhere, and nothing where it would come from outside
    Vec in(W * H), out(W), tmp(W + 4);
    auto fn = [](float x, float y) { return std::sin(0.05f * x) * std::cos(0.04f * y) + 0.002f * x; };
    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) in[y * W + x] = fn(x, y);
    const srmotion::Motion maps[] = {{0, 0, 0, 0, 0, 0}, {1.3f, -2.6f, 0, 0, 0, 0}, {-3.4f, 0.7f, 0.012f, -0.03f, 0.03f, 0.008f},
                                     {9.f, 11.f, -0.05f, 0.06f, -0.04f, 0.07f}, {0, 0, 0, 0.02f, 0, 0}, {0, 0, 0, 0, -0.02f, 0}, {200.f, 0, 0, 0, 0, 0}};
    for (const auto& m : maps) {
        double worst = 0; int wrong = 0;
        for (int y = 0; y < H; y++) {
            srmotion::movedRow(in.data(), W, H, 4, m, y, tmp.data(), out.data());
            for (int x = 0; x < W; x++) {
                const float u = x + 0.5f - 0.5f * W, v = y + 0.5f - 0.5f * H;
                const float X = x + 4 * m.dx + m.xx * u + m.xy * v, Y = y + 4 * m.dy + m.yx * u + m.yy * v;
                const float edge = std::min(std::min(X, W - X), std::min(Y, H - Y));       // < 0: outside
                if (std::fabs(edge) > 0.01f) wrong += (out[x] > srmotion::NONE * 0.5f) != (edge > 0);
                if (edge > 2 && X < W - 3 && Y < H - 3) worst = std::max(worst, (double)std::fabs(out[x] - fn(X, Y)));
            }
        }
        CHECK(wrong == 0 && worst < 1.5e-3, "moved by %.1f %.1f %.3f %.3f %.3f %.3f: %d places wrong, off by %.5f",
              m.dx, m.dy, m.xx, m.xy, m.yx, m.yy, wrong, worst);
    }
}

/** A pan that gathers speed to more than the plain search reaches (±16 px a frame): the average goes along. */
static void fastPan() {
    std::mt19937 rng(17);
    sraccum::State s, still;
    sraccum::Params plain; plain.fast = false;
    const float step[] = {0, 7, 14, 20, 26, 30, 30, 28, 22, -18, -4};
    float at = 0; double one = 0, avg = 0; int n = 0, lost = 0;
    for (int k = 0; k < 11; k++) {
        at += step[k];
        const Frame f = shoot(at, 0.3f * k, rng, -1, 0, 1, patches);
        Vec pic = f.net, p2 = f.net;
        const bool ok = sraccum::accumulate(s, pic.data(), f.field.data(), f.field.data(), w, h, 0.f, 1.f, sraccum::Params(), 4, par);
        if (!sraccum::accumulate(still, p2.data(), f.field.data(), f.field.data(), w, h, 0.f, 1.f, plain, 4, par) && k > 0) lost++;
        if (k == 0) continue;
        CHECK(ok || k >= 9, "pan of %.0f px a frame: started again", step[k]);       // 40 px back in one frame: may start again
        if (ok) CHECK(std::fabs(s.m.dx - step[k]) < 0.3f && std::fabs(s.m.dy - 0.3f) < 0.3f, "pan of %.0f: %.2f %.2f", step[k], s.m.dx, s.m.dy);
        if (k >= 4 && k < 9) { one += rms(f.net, f.truth); avg += rms(pic, f.truth); n++; }
    }
    CHECK(avg < 0.8 * one, "a fast pan: error %.4f, one frame's %.4f", avg / n, one / n);
    CHECK(lost >= 3, "without the guess %d frames start again: the test shows nothing", lost);
}

static void movingObject() {
    std::mt19937 rng(9);
    sraccum::State s; Frame f; Vec pic;
    for (int k = 0; k < 20; k++) {              // still background, a warm ball crossing at 2 px a frame
        f = shoot(0.1f * k, 0, rng, 40 + 2 * k);
        pic = f.net;
        sraccum::accumulate(s, pic.data(), f.field.data(), f.field.data(), w, h, 0, 1, sraccum::Params(), 4, par);
    }
    // where the ball was 5 to 12 frames ago, and where it is
    const double was = rms(pic, f.truth, 4 * 46, 4 * 58, 4 * 74, 4 * 86), is = rms(pic, f.truth, 4 * 74, 4 * 82, 4 * 76, 4 * 84);
    CHECK(was < 0.03 && is < 0.03, "the moving ball: behind it %.4f, itself %.4f", was, is);
}

static void finish() {
    std::mt19937 rng(3);
    Frame f = shoot(0, 0, rng);
    struct S { std::vector<float> gmin, gmax; } g;
    srcore::neighbourRange(f.field.data(), w, h, g.gmin, g.gmax);
    srfinish::Buffers b;
    srfinish::picture(&g, b, nullptr, f.net.data(), nullptr, nullptr, f.field.data(), f.field.data(), w, h, 0, 1, 4, par);
    std::vector<int32_t> lut(256), one(W * H), two(4 * W * H);
    for (int i = 0; i < 256; i++) lut[i] = (int32_t)(0xFF000000u | (uint32_t)i * 0x010101u);
    srfinish::colour(b, w, h, 1, lut.data(), one.data(), 4, par);
    srfinish::colour(b, w, h, 2, lut.data(), two.data(), 4, par);
    int off = 0, far = 0;
    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
        const int v = one[y * W + x] & 255, q = (int)(b.sharp.empty() ? b.pic[y * W + x] * 255 + 0.5f : b.sharp[y * W + x] * 255 + 0.5f);
        if (std::abs(v - q) > 1) off++;
        int m = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) m += two[(2 * y + j) * 2 * W + 2 * x + i] & 255;
        if (std::abs(m / 4 - v) > 24) far++;
    }
    CHECK(off == 0, "palette: %d pixels off", off);
    CHECK(far < W * H / 200, "doubled: %d pixels away from the 4× picture", far);
}

/** A faulty GPU's NaN and infinities in one frame: gone with the next ones, not kept by the average. */
static void badNumbers() {
    std::mt19937 rng(5);
    struct S { std::vector<float> gmin, gmax; } g;
    srfinish::Buffers b, clean; sraccum::State s, c;
    int bad = 0; double worst = 0;
    for (int k = 0; k < 12; k++) {
        Frame f = shoot(0.3f * k, 0.2f * k, rng);
        srcore::neighbourRange(f.field.data(), w, h, g.gmin, g.gmax);
        srfinish::picture(&g, clean, &c, f.net.data(), nullptr, nullptr, f.field.data(), f.field.data(), w, h, 0, 1, 4, par);
        if (k == 3) for (int y = 200; y < 240; y++) for (int x = 200; x < 240; x++)
            f.net[y * W + x] = x < 215 ? NAN : x < 230 ? INFINITY : -INFINITY;
        srfinish::picture(&g, b, &s, f.net.data(), nullptr, nullptr, f.field.data(), f.field.data(), w, h, 0, 1, 4, par);
        for (int i = 0; i < W * H; i++) {
            if (!(b.sharp[i] >= 0.f && b.sharp[i] <= 1.f) || !std::isfinite(s.model[i])) bad++;
            else if (k == 11) worst = std::max(worst, (double)std::fabs(b.sharp[i] - clean.sharp[i]));
        }
    }
    CHECK(bad == 0, "bad numbers: %d pixels of them in the picture or the average", bad);
    CHECK(worst < 0.05, "bad numbers: 8 frames later still %.3f off", worst);
}

// ---- fusion

static uint8_t visible(int x, int y) {          // upright 480×640: a bright square and a slope
    return (uint8_t)(x >= 150 && x < 300 && y >= 200 && y < 450 ? 200 : 60 + x / 20);
}
static void fusion() {
    const int uw = 480, uh = 640, tw = 240, th = 320;
    std::vector<int32_t> ref[3];
    for (int rot : {0, 90, 180, 270}) {
        const bool turned = rot == 90 || rot == 270;
        const int lw = turned ? uh : uw, lh = turned ? uw : uh;
        std::vector<uint8_t> luma(lw * lh);
        for (int y = 0; y < uh; y++) for (int x = 0; x < uw; x++) {
            const int i = rot == 0 ? y * lw + x : rot == 180 ? (lh - 1 - y) * lw + lw - 1 - x
                        : rot == 90 ? (lh - 1 - x) * lw + y : x * lw + lw - 1 - y;
            luma[i] = visible(x, y);
        }
        const fusionhd::Luma l{luma.data(), lw, lh, rot, 1};
        std::vector<int32_t> th0(tw * th, (int32_t)0xFF204080u);
        for (int m = 0; m < 3; m++) {
            fusionhd::Session s;
            std::vector<int32_t> px = th0;
            if (m < 2) fusionhd::overlay(s, l, px.data(), tw, th, m == 0, 0.8f, 1.6f, 0.02f, -0.03f, nullptr, 0, 0, 4, par);
            else {
                px.assign(uw * uh, 0);
                const float win[3] = {0.f, 0.f, 1.f};
                fusionhd::wide(s, l, th0.data(), tw, th, nullptr, 1.f, 2.f, 0.f, 0.f, win, px.data(), 4, par);
                // the footprint is the middle half: thermal inside, the visible frame outside
                CHECK((uint32_t)px[320 * uw + 240] == 0xFF204080u, "wide inside %08x", (uint32_t)px[320 * uw + 240]);
                CHECK((px[5 * uw + 5] & 255) == visible(5, 5), "wide outside %08x", (uint32_t)px[5 * uw + 5]);
            }
            if (rot == 0) ref[m] = px;
            else CHECK(px == ref[m], "rotation %d, picture %d differs from 0", rot, m);
        }
    }
    // the mix: brightness shared out by the weight, the thermal colours nearly all kept
    {
        std::vector<uint8_t> grey(uw * uh, 120); fusionhd::Session s; std::vector<int32_t> px(tw * th, (int32_t)0xFFC86428u);
        fusionhd::overlay(s, fusionhd::Luma{grey.data(), uw, uh, 0, 1}, px.data(), tw, th, false, 0.6f, 1.6f, 0, 0, nullptr, 0, 0, 4, par);
        const uint32_t c = (uint32_t)px[160 * tw + 120]; const int R = c >> 16 & 255, G = c >> 8 & 255, B = c & 255;
        const float y0 = 0.299f * 200 + 0.587f * 100 + 0.114f * 40, y = 0.299f * R + 0.587f * G + 0.114f * B;
        CHECK(std::fabs(y - (0.6f * y0 + 0.4f * 120)) < 1.5f && R - B > 0.9f * 160, "blend %d %d %d", R, G, B);
    }
    // the square's left side as a line: bright on the dark thermal colour, thin, and nothing between
    int run = 0, worst = 0, lines = 0;
    for (int x = 0; x < tw; x++) {
        const bool on = (ref[0][160 * tw + x] & 0xFF0000) > 0x600000;
        if (on) { if (!run) lines++; worst = std::max(worst, ++run); } else run = 0;
    }
    CHECK(lines == 2 && worst <= 3, "edges: %d lines, up to %d px", lines, worst);
    // on a noisy picture half as bright as can be, a line is white or black, not both in turns
    {
        std::vector<uint8_t> luma(uw * uh); for (int i = 0; i < uw * uh; i++) luma[i] = visible(i % uw, i / uw);
        std::mt19937 rng(9); std::normal_distribution<float> nd(0.f, 8.f);
        fusionhd::Session s; std::vector<int32_t> px(tw * th), was;
        for (auto& p : px) { const int v = std::min(std::max((int)(128 + nd(rng)), 0), 255); p = (int32_t)(0xFF000000u | (uint32_t)v * 0x010101u); }
        was = px;
        fusionhd::overlay(s, fusionhd::Luma{luma.data(), uw, uh, 0, 1}, px.data(), tw, th, true, 1.f, 1.6f, 0.02f, -0.03f, nullptr, 0, 0, 4, par);
        int flips = 0, on = 0, last = 0;
        for (int y = 100; y < 220; y++) for (int x = 0; x < tw / 2; x++) {
            const int d = (px[y * tw + x] & 255) - (was[y * tw + x] & 255);
            if (std::abs(d) < 60) continue;
            on++; if (last && (d > 0) != (last > 0)) flips++; last = d;
        }
        CHECK(on > 100 && flips <= 12, "a line of %d pixels changes between white and black %d times", on, flips);
    }
    // strength 0 draws nothing
    {
        std::vector<uint8_t> luma(uw * uh); for (int i = 0; i < uw * uh; i++) luma[i] = visible(i % uw, i / uw);
        fusionhd::Session s; std::vector<int32_t> px(tw * th, (int32_t)0xFF204080u), was = px;
        fusionhd::overlay(s, fusionhd::Luma{luma.data(), uw, uh, 0, 1}, px.data(), tw, th, true, 0.f, 1.6f, 0, 0, nullptr, 0, 0, 4, par);
        CHECK(px == was, "edges at strength 0 changed the picture");
        // the same frame again, its edge region at the frame's border: nothing is worked out twice
        fusionhd::overlay(s, fusionhd::Luma{luma.data(), uw, uh, 0, 1}, px.data(), tw, th, true, 1.f, 1.f, 0, 0, nullptr, 0, 0, 4, par);
        const auto edge = s.edge;
        fusionhd::overlay(s, fusionhd::Luma{luma.data(), uw, uh, 0, 1}, px.data(), tw, th, true, 1.f, 1.f, 0, 0, nullptr, 0, 0, 4, par);
        CHECK(edge == s.edge, "the same visible frame was worked out twice");
    }
}

static void cameraFrame() {
    const int fw = 32, fh = 16, stride = 40;
    std::vector<uint8_t> y(stride * fh), y2(fw * fh), uv2(fw * fh / 2), half(fw / 2 * (fh / 2)), hu(fw / 4 * (fh / 4)), hv(hu);
    for (int r = 0; r < fh; r++) for (int x = 0; x < fw; x++) y[r * stride + x] = (uint8_t)(r * 7 + x);
    for (int cp : {1, 2}) {                     // planar, and the U V pairs most phones give
        const int cs = 40; std::vector<uint8_t> c(cs * fh + 1);
        uint8_t* u = c.data(); uint8_t* v = cp == 2 ? c.data() + 1 : c.data() + cs * fh / 2;
        for (int r = 0; r < fh / 2; r++) for (int x = 0; x < fw / 2; x++) { u[r * cs + x * cp] = (uint8_t)(100 + r + x); v[r * cs + x * cp] = (uint8_t)(200 - r - x); }
        fusionhd::take(y.data(), stride, u, v, cs, cp, fw, fh, y2.data(), uv2.data(), half.data(), hu.data(), hv.data());
        int bad = 0;
        for (int r = 0; r < fh; r++) for (int x = 0; x < fw; x++) bad += y2[r * fw + x] != (uint8_t)(r * 7 + x);
        for (int r = 0; r < fh / 2; r++) for (int x = 0; x < fw / 2; x++) {
            bad += uv2[r * fw + 2 * x] != 100 + r + x || uv2[r * fw + 2 * x + 1] != 200 - r - x;
            const int m = y[2 * r * stride + 2 * x] + y[2 * r * stride + 2 * x + 1] + y[(2 * r + 1) * stride + 2 * x] + y[(2 * r + 1) * stride + 2 * x + 1];
            bad += half[r * fw / 2 + x] != (m + 2) / 4;
        }
        // the half-size frame's colour: the mean of 2×2, here the corner's value + 1 and − 1
        for (int r = 0; r < fh / 4; r++) for (int x = 0; x < fw / 4; x++)
            bad += hu[r * fw / 4 + x] != 100 + 2 * r + 2 * x + 1 || hv[r * fw / 4 + x] != 200 - 2 * r - 2 * x - 1;
        CHECK(bad == 0, "camera frame, chroma step %d: %d bytes wrong", cp, bad);
    }
}

/** v9: what the network is shown of the average, against the plain definition (PLAN_V9.md), in both
 *  layouts; and that asking first and blending later is the same as [accumulate]. */
static void shownAverage() {
    std::mt19937 rng(11);
    sraccum::State a, b;
    sraccum::Params P; P.keep = sraccum::KEEP_V9;
    const size_t n = (size_t)w * h;
    int with = 0, without = 0;
    for (int k = 0; k < 24; k++) {
        const float jump = k >= 18 ? 60.f : 0.f, lo = -0.02f * k, hi = 1.f + 0.01f * k;      // a cut at 18; the range glides
        Frame f = shoot(1.3f * k + jump, 0.45f * k, rng, k > 9 && k < 14 ? 50 : -1, 0.002f * k, 1, patches);
        for (Vec* v : {&f.net, &f.field}) for (float& x : *v) x = std::min(std::max((x - lo) / (hi - lo), 0.f), 1.f);
        const bool have = sraccum::recall(a, f.field.data(), f.field.data(), w, h, lo, hi, P, 4, par);
        Vec c(17 * n, -7.f), t(25 * n, -7.f);
        sraccum::statePlanes(a, have, f.field.data(), w, h, lo, hi, c.data(), n, 1, 4, par);
        sraccum::statePlanes(a, have, f.field.data(), w, h, lo, hi, t.data() + 8, 1, 25);
        double worst = 0; int used = 0, unused = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            const size_t i = (size_t)y * w + x;
            bool all = have;                                  // the share, bilinear, times "the model reaches there"
            for (int j = 0; j < 16 && all; j++) {
                const float u = x + (j % 4 + 0.5f) / 4 - 0.5f, v = y + (j / 4 + 0.5f) / 4 - 0.5f;
                const int x0 = (int)std::floor(u), y0 = (int)std::floor(v);
                auto at = [&](int p, int q) { return a.wl[(size_t)std::min(std::max(q, 0), h - 1) * w + std::min(std::max(p, 0), w - 1)]; };
                const float fu = u - x0, fv = v - y0;
                const float share = (at(x0, y0) * (1 - fu) + at(x0 + 1, y0) * fu) * (1 - fv) + (at(x0, y0 + 1) * (1 - fu) + at(x0 + 1, y0 + 1) * fu) * fv;
                all = share > 0 && a.moved[(size_t)(4 * y + j / 4) * W + 4 * x + j % 4] > sraccum::NONE * 0.5f;
            }
            (all ? used : unused)++;
            for (int j = 0; j < 17; j++) {
                float want = 0;
                if (j == 16) want = have ? 1.f - 1.f / a.n[i] : 0.f;
                else if (all) want = std::min(std::max((a.moved[(size_t)(4 * y + j / 4) * W + 4 * x + j % 4] - lo) / (hi - lo), 0.f), 1.f) - f.field[i];
                worst = std::max({worst, (double)std::fabs(c[j * n + i] - want), (double)std::fabs(t[25 * i + 8 + j] - want)});
            }
            for (int j = 0; j < 8; j++) if (t[25 * i + j] != -7.f) worst = 9;
        }
        CHECK(worst < 1e-5, "v9 planes %g off at frame %d", worst, k);
        if (have) { with++; CHECK(used > (int)n / 2 && unused > 0, "v9 planes: %d of %zu used at frame %d", used, n, k); } else without++;
        Vec p = f.net, q = f.net;
        sraccum::blend(a, p.data(), f.field.data(), w, h, lo, hi, have, P, 4, par);
        sraccum::accumulate(b, q.data(), f.field.data(), f.field.data(), w, h, lo, hi, P, 4, par);
        CHECK(p == q && a.model == b.model && a.n == b.n && a.res == b.res, "recall + blend differ from accumulate at frame %d", k);
    }
    CHECK(with >= 20 && without >= 2, "v9 planes: %d frames with an average, %d without", with, without);
}

/** Detail enhancement (sr_detail.h): faint texture gets stronger, bare noise and a hard edge do not. */
static void detail() {
    std::mt19937 rng(5);
    std::normal_distribution<float> N(0.f, 1.f);
    const float noise = 0.02f;                       // the sensor's; an averaged picture keeps a fifth of it
    srdetail::State s; srdetail::Work k;
    srmotion::Motion still;
    // left third: texture ±0.02; middle: nothing; right: a step of 0.5 (kept clear of the ends)
    auto truth = [](float x) { return x < W / 3.f ? 0.4f + 0.02f * std::sin(0.45f * x) : x < W * 0.8f ? 0.4f : 0.9f; };
    Vec before, added(16 * (size_t)w * h), last;
    for (int f = 0; f < 12; f++) {
        Vec p(16 * (size_t)w * h), raw((size_t)w * h), calm((size_t)w * h);
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) p[(size_t)y * W + x] = truth(x);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            const size_t i = (size_t)y * w + x;
            calm[i] = truth(4 * x + 1.5f); raw[i] = calm[i] + noise * N(rng);
            const float e = 0.2f * noise * N(rng);
            for (int j = 0; j < 16; j++) p[(size_t)(4 * y + j / 4) * W + 4 * x + j % 4] += e;
        }
        before = p;
        srdetail::enhance(s, k, f ? &still : nullptr, p.data(), raw.data(), calm.data(), w, h, 20, 30, true, 1.f, 4, par);
        last = p;
        for (size_t i = 0; i < p.size(); i++) added[i] = p[i] - before[i];
    }
    auto spread = [&](const Vec& v, int x0, int x1) {
        double a = 0, b = 0; int c = 0;
        for (int y = 40; y < H - 40; y++) for (int x = x0; x < x1; x++) { const double q = v[(size_t)y * W + x]; a += q; b += q * q; c++; }
        return std::sqrt(b / c - a / c * a / c);
    };
    const double t0 = spread(before, 20, W / 3 - 40), t1 = spread(last, 20, W / 3 - 40);
    const double q0 = spread(before, W / 3 + 60, W * 8 / 10 - 60), q1 = spread(last, W / 3 + 60, W * 8 / 10 - 60);
    CHECK(std::fabs(s.noise - 10 * noise) < 1.5f * noise, "detail: noise %g, want %g", s.noise, 10 * noise);
    CHECK(t1 > 1.5 * t0, "detail: texture x%.2f", t1 / t0);
    CHECK(q1 < 1.5 * q0, "detail: noise x%.2f", q1 / q0);
    float over = 0;
    for (int y = 40; y < H - 40; y++) for (int x = W * 8 / 10 - 30; x < W * 8 / 10 + 30; x++) over = std::max(over, std::fabs(added[(size_t)y * W + x]));
    CHECK(over < 0.05f, "detail: %g added beside an edge", over);
    // the one-sided smoothing against its definition, edges included, and no band beside a step
    {
        const int gw = 23, gh = 17;
        Vec g((size_t)gw * gh), got, want;
        for (float& x : g) x = 0.5f + 0.1f * N(rng);
        for (int r : {2, 7}) {
            srdetail::Work kg; srdetail::side(g, got, kg, gw, gh, r, 3, par);
            want = g;
            for (int pass = 0; pass < srdetail::PASSES; pass++) {
                const Vec from = want;
                for (int y = 0; y < gh; y++) for (int x = 0; x < gw; x++) {
                    float best = 1e9f, least = 1e9f, most = -1e9f;
                    for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                        if (!dx && !dy) continue;
                        float sum = 0; int c = 0;
                        for (int j = dy > 0 ? 0 : -r; j <= (dy < 0 ? 0 : r); j++) for (int i = dx > 0 ? 0 : -r; i <= (dx < 0 ? 0 : r); i++) {
                            sum += from[(size_t)std::min(std::max(y + j, 0), gh - 1) * gw + std::min(std::max(x + i, 0), gw - 1)]; c++;
                        }
                        const float e = sum / c - from[(size_t)y * gw + x];
                        if (std::fabs(e) < std::fabs(best)) best = e;
                        least = std::min(least, e); most = std::max(most, e);
                    }
                    if (least <= 0 && most >= 0) best = 0;      // on a slope
                    want[(size_t)y * gw + x] = from[(size_t)y * gw + x] + best;
                }
            }
            double off = 0;
            for (size_t i = 0; i < g.size(); i++) off = std::max(off, (double)std::fabs(got[i] - want[i]));
            CHECK(off < 1e-4, "side window, radius %d: %g from its definition", r, off);
        }
    }
    float band = 0;
    for (int y = 40; y < H - 40; y++) for (int x = W * 8 / 10 + 12; x < W * 8 / 10 + 40; x++) band = std::max(band, std::fabs(added[(size_t)y * W + x]));
    CHECK(band < 0.02f, "detail: %g added away from an edge", band);
    // an out-of-focus edge, slanted and curved, stays as it is (2.31 drew jagged lines along it)
    for (const float turn : {0.f, 0.4f, 1.1f}) {
        srdetail::State sb; srdetail::Work kb;
        Vec p(16 * (size_t)w * h), raw((size_t)w * h);
        auto soft = [&](float x, float y) {
            x -= W / 2.f; y -= H / 2.f;
            return 0.5f + 0.35f * std::tanh((x * std::cos(turn) + y * std::sin(turn) + 0.0008f * y * y) / 18.f);
        };
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) p[(size_t)y * W + x] = soft(x, y);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) raw[(size_t)y * w + x] = soft(4 * x + 1.5f, 4 * y + 1.5f);
        const Vec was = p;
        srdetail::enhance(sb, kb, nullptr, p.data(), raw.data(), raw.data(), w, h, 0, 1, true, 1.f, 4, par);
        float line = 0;
        for (int y = 40; y < H - 40; y++) for (int x = 40; x < W - 40; x++) line = std::max(line, std::fabs(p[(size_t)y * W + x] - was[(size_t)y * W + x]));
        CHECK(line < 0.004f, "detail: %g added on a soft edge turned by %g", line, turn);
    }
    // the same on one thread, and nothing carried over what is not the same scene
    srdetail::State a, b; srdetail::Work ka, kb;
    Vec raw((size_t)w * h, 0.4f), p = before, q = before;
    srdetail::enhance(a, ka, nullptr, p.data(), raw.data(), raw.data(), w, h, 0, 1, true, 1.f, 4, par);
    srdetail::enhance(b, kb, nullptr, q.data(), raw.data(), raw.data(), w, h, 0, 1, true, 1.f, 1, par);
    double worst = 0;
    for (size_t i = 0; i < p.size(); i++) worst = std::max(worst, (double)std::fabs(p[i] - q[i]));
    CHECK(worst < 5e-4, "detail: bands differ by %g", worst);       // rounding decides between two windows equally near
    // half the strength adds half as much, and leaves the same behind for the next frame
    srdetail::State c, d; srdetail::Work kc; Vec full = before, half = before;
    srdetail::enhance(c, kc, nullptr, full.data(), raw.data(), raw.data(), w, h, 0, 1, true, 1.f, 4, par);
    srdetail::enhance(d, kc, nullptr, half.data(), raw.data(), raw.data(), w, h, 0, 1, true, 0.5f, 4, par);
    worst = 0;
    for (size_t i = 0; i < half.size(); i++) worst = std::max(worst, (double)std::fabs(half[i] - 0.5f * (before[i] + full[i])));
    CHECK(worst < 1e-5 && c.add == d.add, "detail: half the strength is off by %g", worst);
    std::printf("detail: texture x%.2f, noise x%.2f, beside an edge %.3f\n", t1 / t0, q1 / q0, over);
}

int main(int argc, char** argv) {
    detail(); shownAverage(); averaging(); turning(); fastPan(); movingObject(); finish(); badNumbers(); fusion(); cameraFrame();
    if (argc > 1 && std::string(argv[1]) == "bench") {
        std::mt19937 rng(1); sraccum::State s; double t = 0;
        for (int k = 0; k < 20; k++) {
            Frame f = shoot(0.3f * k, 0, rng);
            const auto a = std::chrono::steady_clock::now();
            sraccum::accumulate(s, f.net.data(), f.field.data(), f.field.data(), w, h, 0, 1, sraccum::Params(), 4, par);
            if (k) t += std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - a).count();
        }
        std::printf("hd: averaging %.2f ms a frame, 120x160, 4 threads\n", t / 19);
    }
    std::printf(failures ? "hd: %d FAILURES\n" : "hd: averaging, finish, fusion, camera frames ok\n", failures);
    return failures ? 1 : 0;
}
