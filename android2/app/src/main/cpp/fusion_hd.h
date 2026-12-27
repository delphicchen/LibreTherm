// The fused picture from the visible camera's larger frames (1280×960) — "HD" fusion:
//   overlay()  EDGES / BLEND, into the thermal display pixels
//   wide()     wide search, the whole visible frame with the thermal picture set into it
// Same registration and modes as pipeline/Fusion.kt; different in how they sample: everything is
// interpolated between pixels (Fusion.kt takes the nearest one), and the edge lines are thinned
// to their crests, so they stay fine on a sharper screen. And in how they mix: only the brightness
// is shared out between the two pictures, the thermal one's colours stay ([CHROMA]).
//
// Sensor-orientation frames are first turned upright, only the part in use, so the rest
// works along rows. Rows are spread over threads ([Par]: par(parts, fn) runs fn(0..parts−1)).
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace fusionhd {

/** A luma frame as the sensor delivers it (w × h, tightly packed), turned upright by [rot]. */
struct Luma {
    const uint8_t* p; int w, h, rot; int64_t id;
    int upW() const { return rot == 90 || rot == 270 ? h : w; }
    int upH() const { return rot == 90 || rot == 270 ? w : h; }
};

struct Rect { int x0 = 0, y0 = 0, x1 = 0, y1 = 0; bool empty() const { return x0 >= x1 || y0 >= y1; } };

/** Edge strength: |gradient| in 0..255 units per pixel of a 640-wide frame × 8 (Fusion.kt's
 *  |gx| + |gy| scale), from nothing at T0 to full at T1. */
constexpr float EDGE_T0 = 44.f, EDGE_T1 = 230.f;
/** Share of the last edge map kept where the picture stands still, and the change (0..255)
 *  that ends it: lines do not flicker, and nothing trails behind what moves. */
constexpr float EDGE_KEEP = 0.5f, EDGE_MOVED = 10.f;

/** How much of the thermal colours a mix keeps at thermal weight s: min(1, CHROMA · s) — a plain
 *  mix keeps s and turns them pale, though they are what the temperatures are read by. In step
 *  with GpuWarp.kt's shader, which draws wide search's in-between frames. */
constexpr float CHROMA = 1.6f;

struct Session {
    int uw = 0, uh = 0, rot = -1;
    std::vector<uint8_t> up;                 // the upright frame, valid inside [turned]
    int64_t upId = -1; Rect turned;
    std::vector<uint8_t> tmp, soft, softPrev;    // the frame, smoothed, and the one before
    std::vector<float> mag, edge;            // gradient; the edge map as drawn
    std::vector<uint8_t> dir;
    int64_t edgeId = -1; Rect edged;
};

/** Rows [y0, y1) of the upright frame's columns [x0, x1) into [dst] (upW wide). */
inline void turnRows(const Luma& l, const Rect& r, int y0, int y1, uint8_t* dst) {
    const int uw = l.upW(), lw = l.w, lh = l.h;
    if (l.rot == 0) {
        for (int y = y0; y < y1; y++) std::memcpy(dst + (size_t)y * uw + r.x0, l.p + (size_t)y * lw + r.x0, r.x1 - r.x0);
    } else if (l.rot == 180) {
        for (int y = y0; y < y1; y++) {
            const uint8_t* s = l.p + (size_t)(lh - 1 - y) * lw + (lw - 1);
            uint8_t* d = dst + (size_t)y * uw;
            for (int x = r.x0; x < r.x1; x++) d[x] = s[-x];
        }
    } else {
        // a column of the sensor per row: 16 rows at a time, each sensor row read in one go
        for (int b = y0; b < y1; b += 16) {
            const int n = std::min(16, y1 - b);
            for (int x = r.x0; x < r.x1; x++) {
                if (l.rot == 90) {
                    const uint8_t* s = l.p + (size_t)(lh - 1 - x) * lw + b;
                    for (int k = 0; k < n; k++) dst[(size_t)(b + k) * uw + x] = s[k];
                } else {
                    const uint8_t* s = l.p + (size_t)x * lw + (lw - 1 - b);
                    for (int k = 0; k < n; k++) dst[(size_t)(b + k) * uw + x] = s[-k];
                }
            }
        }
    }
}

/** Makes [s].up hold [r] of frame [l] (more of the same frame is added to what is there). */
template <class Par>
void turn(Session& s, const Luma& l, Rect r, int parts, Par&& par) {
    const int uw = l.upW(), uh = l.upH();
    r.x0 = std::max(r.x0, 0); r.y0 = std::max(r.y0, 0); r.x1 = std::min(r.x1, uw); r.y1 = std::min(r.y1, uh);
    if (s.uw != uw || s.uh != uh || s.rot != l.rot) {
        s.uw = uw; s.uh = uh; s.rot = l.rot;
        const size_t n = (size_t)uw * uh;
        s.up.assign(n, 0); s.tmp.assign(n, 0); s.soft.assign(n, 0); s.softPrev.assign(n, 0);
        s.mag.assign(n, 0.f); s.edge.assign(n, 0.f); s.dir.assign(n, 0);
        s.upId = s.edgeId = -1; s.turned = s.edged = Rect();
    }
    if (r.empty()) return;
    if (s.upId == l.id && r.x0 >= s.turned.x0 && r.x1 <= s.turned.x1 && r.y0 >= s.turned.y0 && r.y1 <= s.turned.y1) return;
    const int h = r.y1 - r.y0;
    par(parts, [&](int k) { turnRows(l, r, r.y0 + h * k / parts, r.y0 + h * (k + 1) / parts, s.up.data()); });
    s.upId = l.id; s.turned = r;
}

/** One axis of the sampling: output position → two source indices and the weight of the
 *  second; i0 = −1 outside the source. */
struct Axis {
    std::vector<int> i0, i1; std::vector<float> f;
    int lo = 1 << 30, hi = -1;               // the source indices in use
    void add(float u, int n) {               // u: source position, pixel centres at +0.5
        if (u < 0.f || u >= (float)n) { i0.push_back(-1); i1.push_back(-1); f.push_back(0.f); return; }
        const float s = u - 0.5f;
        const int a = std::min(std::max((int)std::floor(s), 0), n - 1), b = std::min(a + 1, n - 1);
        i0.push_back(a); i1.push_back(b); f.push_back(std::min(std::max(s - (float)a, 0.f), 1.f));
        lo = std::min(lo, a); hi = std::max(hi, b);
    }
};

/** a + f·(b − a) of two byte rows, columns [x0, x1). */
inline void lerpRow(const uint8_t* __restrict a, const uint8_t* __restrict b, float f, int x0, int x1, float* __restrict o) {
    for (int x = x0; x < x1; x++) o[x] = (float)a[x] + f * ((float)b[x] - (float)a[x]);
}
inline void lerpRow(const float* __restrict a, const float* __restrict b, float f, int x0, int x1, float* __restrict o) {
    for (int x = x0; x < x1; x++) o[x] = a[x] + f * (b[x] - a[x]);
}

/**
 * The edge map of frame [l] over [r] in [s].edge (0..1). Once per visible frame; again only
 * when [r] leaves what was done. Smoothed 3×3, Sobel, true magnitude; a line keeps its crest
 * (where the magnitude curves down across it) and fades to nothing at its flanks.
 */
template <class Par>
void edges(Session& s, const Luma& l, Rect r, int parts, Par&& par) {
    const int uw = l.upW(), uh = l.upH();
    // the outermost pixels have no gradient on both sides, so no lines
    const Rect want{std::max(r.x0, 3), std::max(r.y0, 2), std::min(r.x1, uw - 3), std::min(r.y1, uh - 2)};
    if (want.empty()) return;
    const Rect& e = s.edged;
    if (s.edgeId == l.id && s.uw == uw && s.rot == l.rot && want.x0 >= e.x0 && want.x1 <= e.x1 && want.y0 >= e.y0 && want.y1 <= e.y1) return;
    // a margin, so a small move of the registration stays inside what has a history
    const Rect d{std::max(want.x0 - 16, 0), std::max(want.y0 - 16, 0), std::min(want.x1 + 16, uw), std::min(want.y1 + 16, uh)};
    turn(s, l, Rect{d.x0 - 5, d.y0 - 5, d.x1 + 5, d.y1 + 5}, parts, par);
    const Rect prev = s.edged;
    s.soft.swap(s.softPrev);
    const float scale = (float)std::max(l.w, l.h) / 640.f / 16.f;      // to a 640-wide frame's slope; ÷16: soft's gain
    auto band = [&](int y0, int y1, int k, int& a, int& b) { a = y0 + (y1 - y0) * k / parts; b = y0 + (y1 - y0) * (k + 1) / parts; };
    auto cy = [&](int y) { return std::min(std::max(y, 0), uh - 1); };
    // each stage needs a little more around it than the next
    const int ax0 = std::max(d.x0 - 3, 1), ax1 = std::min(d.x1 + 3, uw - 1), ay0 = std::max(d.y0 - 3, 0), ay1 = std::min(d.y1 + 3, uh);
    auto smooth = [&](const uint8_t* src, uint8_t* dst, int more) {        // 3×3, [more] wider
        const int x0 = std::max(ax0 - more, 1), x1 = std::min(ax1 + more, uw - 1);
        const int y0 = std::max(ay0 - more, 0), y1 = std::min(ay1 + more, uh);
        par(parts, [&](int k) {
            int a, b; band(y0, y1, k, a, b);
            for (int y = a; y < b; y++) {
                const uint8_t* __restrict p0 = src + (size_t)cy(y - 1) * uw;
                const uint8_t* __restrict p1 = src + (size_t)y * uw;
                const uint8_t* __restrict p2 = src + (size_t)cy(y + 1) * uw;
                uint8_t* __restrict o = dst + (size_t)y * uw;
                for (int x = x0; x < x1; x++) {
                    const int v = p0[x - 1] + 2 * p0[x] + p0[x + 1] + 2 * (p1[x - 1] + 2 * p1[x] + p1[x + 1]) + p2[x - 1] + 2 * p2[x] + p2[x + 1];
                    o[x] = (uint8_t)((v + 8) >> 4);
                }
            }
        });
    };
    // a larger frame's pixels are noisier, and its slopes gentler: smoothed twice
    if (std::max(l.w, l.h) > 900) { smooth(s.up.data(), s.tmp.data(), 1); smooth(s.tmp.data(), s.soft.data(), 0); }
    else smooth(s.up.data(), s.soft.data(), 0);
    const int bx0 = std::max(d.x0 - 2, 2), bx1 = std::min(d.x1 + 2, uw - 2), by0 = std::max(d.y0 - 2, 1), by1 = std::min(d.y1 + 2, uh - 1);
    par(parts, [&](int k) {
        int a, b; band(by0, by1, k, a, b);
        for (int y = a; y < b; y++) {
            const uint8_t* __restrict p0 = s.soft.data() + (size_t)(y - 1) * uw;
            const uint8_t* __restrict p1 = s.soft.data() + (size_t)y * uw;
            const uint8_t* __restrict p2 = s.soft.data() + (size_t)(y + 1) * uw;
            float* __restrict m = s.mag.data() + (size_t)y * uw;
            uint8_t* __restrict q = s.dir.data() + (size_t)y * uw;
            for (int x = bx0; x < bx1; x++) {
                const int gx = (p0[x + 1] + 2 * p1[x + 1] + p2[x + 1]) - (p0[x - 1] + 2 * p1[x - 1] + p2[x - 1]);
                const int gy = (p2[x - 1] + 2 * p2[x] + p2[x + 1]) - (p0[x - 1] + 2 * p0[x] + p0[x + 1]);
                m[x] = std::sqrt((float)(gx * gx + gy * gy)) * 16.f * scale;
                // across the line: 0 → right, 1 ↘ , 2 ↓, 3 ↙ (tan 22.5° ≈ 0.414 ≈ 53/128)
                const int ux = gx < 0 ? -gx : gx, uy = gy < 0 ? -gy : gy;
                const int diag = (gx ^ gy) < 0 ? 3 : 1;
                q[x] = (uint8_t)(128 * uy < 53 * ux ? 0 : 128 * ux < 53 * uy ? 2 : diag);
            }
        }
    });
    const int cx0 = std::max(d.x0, 3), cx1 = std::min(d.x1, uw - 3), cy0 = std::max(d.y0, 2), cy1 = std::min(d.y1, uh - 2);
    const bool hist = !prev.empty();
    par(parts, [&](int k) {
        int a, b; band(cy0, cy1, k, a, b);
        const int across[4] = {1, uw + 1, uw, uw - 1};
        for (int y = a; y < b; y++) {
            const size_t row = (size_t)y * uw;
            const float* m = s.mag.data() + row;
            const uint8_t* q = s.dir.data() + row;
            const uint8_t* n = s.soft.data() + row; const uint8_t* o = s.softPrev.data() + row;
            float* e2 = s.edge.data() + row;
            const bool hr = hist && y >= prev.y0 && y < prev.y1;
            for (int x = cx0; x < cx1; x++) {
                const float v = m[x];
                float g = 0.f;
                if (v > EDGE_T0) {
                    const int t = across[q[x]];
                    const float ma = m[x + t], mb = m[x - t];
                    // 1 on the crest, ½ where the profile turns, 0 on the flanks
                    const float crest = 0.5f + 2.2f * (2.f * v - ma - mb) / v;
                    g = (v - EDGE_T0) * (1.f / (EDGE_T1 - EDGE_T0));
                    g = std::min(g, 1.f) * std::min(std::max(crest, 0.f), 1.f);
                }
                float keep = 0.f;
                if (hr && x >= prev.x0 && x < prev.x1) {
                    const int df = (int)n[x] - (int)o[x];
                    keep = EDGE_KEEP * std::max(0.f, 1.f - (float)(df < 0 ? -df : df) * (1.f / EDGE_MOVED));
                }
                e2[x] = g + keep * (e2[x] - g);
            }
        }
    });
    s.edgeId = l.id; s.edged = Rect{cx0, cy0, cx1, cy1};
}

/** 0..255 of a value with its half already added. */
inline uint32_t byteOf(float v) {
    v = v < 0.f ? 0.f : v;
    return (uint32_t)(int)(v < 255.f ? v : 255.f);
}

/** The registration's sampling axis: Fusion.kt's display → visible mapping, along one axis. */
inline void overlayAxis(Axis& a, int n, float zoom, float d, int un) {
    const float iz = 1.f / std::max(zoom, 0.05f);
    a.i0.reserve(n); a.i1.reserve(n); a.f.reserve(n);
    for (int i = 0; i < n; i++) a.add((((i + 0.5f) / n - 0.5f) * iz + 0.5f + d) * un, un);
}

/** The brightness (0..255) of [px] in 8×8 blocks (every other pixel), smoothed over 3×3 of them,
 *  into [lum] (cw × ch): whether the lines are drawn in white or in black. Pixel by pixel the
 *  answer changed with the noise, which put specks on them. */
template <class Px, class Par>
void lumaBlocks(const Px* px, int W, int H, int cw, int ch, std::vector<float>& lum, int parts, Par&& par) {
    std::vector<float> raw((size_t)cw * ch);
    par(parts, [&](int k) {
        for (int y = ch * k / parts; y < ch * (k + 1) / parts; y++) for (int x = 0; x < cw; x++) {
            uint32_t r = 0, g = 0, b = 0, n = 0;
            for (int j = 8 * y; j < std::min(8 * y + 8, H); j += 2) for (int i = 8 * x; i < std::min(8 * x + 8, W); i += 2, n++) {
                const uint32_t c = (uint32_t)px[(size_t)j * W + i];
                r += (c >> 16) & 0xFF; g += (c >> 8) & 0xFF; b += c & 0xFF;
            }
            raw[(size_t)y * cw + x] = (0.299f * (float)r + 0.587f * (float)g + 0.114f * (float)b) / (float)n;
        }
    });
    lum.resize(raw.size());
    for (int y = 0; y < ch; y++) for (int x = 0; x < cw; x++) {
        float a = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++)
            a += raw[(size_t)std::min(std::max(y + j, 0), ch - 1) * cw + std::min(std::max(x + i, 0), cw - 1)];
        lum[(size_t)y * cw + x] = a * (1.f / 9.f);
    }
}

/**
 * EDGES ([lines]) or BLEND into the thermal pixels [px] (W × H, 0xAARRGGBB) in place.
 * [gate] (gw × gh, or null): the edge lines' share left where the thermal picture has
 * structure of its own (Fusion.compose).
 */
template <class Px, class Par>
void overlay(Session& s, const Luma& l, Px* px, int W, int H, bool lines, float strength,
             float zoom, float dx, float dy, const float* gate, int gw, int gh, int parts, Par&& par) {
    const int uw = l.upW(), uh = l.upH();
    Axis ax, ay;
    overlayAxis(ax, W, zoom, dx, uw); overlayAxis(ay, H, zoom, dy, uh);
    if (ax.hi < 0 || ay.hi < 0) return;
    const Rect r{ax.lo, ay.lo, ax.hi + 1, ay.hi + 1};
    if (lines) edges(s, l, r, parts, par); else turn(s, l, r, parts, par);
    Axis gx, gy;
    if (gate) for (int i = 0; i < W; i++) gx.add((i + 0.5f) / W * gw, gw);
    if (gate) for (int i = 0; i < H; i++) gy.add((i + 0.5f) / H * gh, gh);
    const int cw = (W + 7) / 8, ch = (H + 7) / 8;
    std::vector<float> lum; Axis lx, ly;
    if (lines) {
        lumaBlocks(px, W, H, cw, ch, lum, parts, par);
        for (int i = 0; i < W; i++) lx.add((i + 0.5f) * 0.125f, cw);
        for (int i = 0; i < H; i++) ly.add((i + 0.5f) * 0.125f, ch);
    }
    const float st = std::min(std::max(strength, 0.f), 1.f);
    int xa = 0, xb = W;                                  // the columns with a visible pixel
    while (xa < W && ax.i0[xa] < 0) xa++;
    while (xb > xa && ax.i0[xb - 1] < 0) xb--;
    par(parts, [&](int k) {
        std::vector<float> v(uw), g(gate ? gw : 0), t(W, 0.f), lr(lines ? cw : 0);
        const int* i0 = ax.i0.data(); const int* i1 = ax.i1.data(); const float* f = ax.f.data();
        for (int y = H * k / parts; y < H * (k + 1) / parts; y++) {
            if (ay.i0[y] < 0) continue;
            const size_t a = (size_t)ay.i0[y] * uw, b = (size_t)ay.i1[y] * uw;
            if (lines) lerpRow(s.edge.data() + a, s.edge.data() + b, ay.f[y], r.x0, r.x1, v.data());
            else lerpRow(s.up.data() + a, s.up.data() + b, ay.f[y], r.x0, r.x1, v.data());
            for (int x = xa; x < xb; x++) t[x] = v[i0[x]] + f[x] * (v[i1[x]] - v[i0[x]]);
            Px* o = px + (size_t)y * W;
            if (!lines) {
                const float iv = 1.f - st, ck = std::min(CHROMA * st, 1.f), yk = st - ck;
                for (int x = xa; x < xb; x++) {
                    const uint32_t c = (uint32_t)o[x];
                    const float R = (float)((c >> 16) & 0xFF), G = (float)((c >> 8) & 0xFF), B = (float)(c & 0xFF);
                    const float w = iv * t[x] + yk * (0.299f * R + 0.587f * G + 0.114f * B) + 0.5f;
                    o[x] = (Px)(0xFF000000u | byteOf(w + ck * R) << 16 | byteOf(w + ck * G) << 8 | byteOf(w + ck * B));
                }
                continue;
            }
            if (gate) {
                lerpRow(gate + (size_t)gy.i0[y] * gw, gate + (size_t)gy.i1[y] * gw, gy.f[y], 0, gw, g.data());
                for (int x = xa; x < xb; x++) t[x] *= g[gx.i0[x]] + gx.f[x] * (g[gx.i1[x]] - g[gx.i0[x]]);
            }
            lerpRow(lum.data() + (size_t)ly.i0[y] * cw, lum.data() + (size_t)ly.i1[y] * cw, ly.f[y], 0, cw, lr.data());
            for (int x = xa; x < xb; x++) {
                const float e = t[x] * st;
                if (e <= 0.004f) continue;
                const uint32_t c = (uint32_t)o[x];
                const float R = (float)((c >> 16) & 0xFF), G = (float)((c >> 8) & 0xFF), B = (float)(c & 0xFF);
                // toward white on dark colours, black on bright ones: seen on both
                const float to = lr[lx.i0[x]] + lx.f[x] * (lr[lx.i1[x]] - lr[lx.i0[x]]) < 128.f ? 255.f : 0.f;
                o[x] = (Px)(0xFF000000u | (uint32_t)(int)(R + e * (to - R) + 0.5f) << 16 |
                            (uint32_t)(int)(G + e * (to - G) + 0.5f) << 8 | (uint32_t)(int)(B + e * (to - B) + 0.5f));
            }
        }
    });
}


/**
 * Wide search into [out] (upW × upH): the visible frame seen through the window
 * (left, top, side: Fusion.wideWindow) in grey, the thermal picture [th] (tw × tH; null: none)
 * on its footprint at [strength], scaled by [cover] (0..255 per thermal pixel, or null); a thin
 * outline round the footprint, so the inset is found at a glance.
 */
template <class Px, class Par>
void wide(Session& s, const Luma& l, const Px* th, int tw, int tH, const uint8_t* cover, float strength,
          float zoom, float dx, float dy, const float win[3], Px* out, int parts, Par&& par) {
    const int uw = l.upW(), uh = l.upH();
    const float z = std::max(zoom, 0.05f), st = std::min(std::max(strength, 0.f), 1.f);
    Axis ax, ay, tx, ty;
    for (int i = 0; i < uw; i++) {
        const float n = win[0] + (i + 0.5f) / uw * win[2];
        ax.add(std::min(std::max(n * uw, 0.f), uw - 0.01f), uw);
        if (th) tx.add(((n - 0.5f - dx) * z + 0.5f) * tw, tw);
    }
    for (int i = 0; i < uh; i++) {
        const float n = win[1] + (i + 0.5f) / uh * win[2];
        ay.add(std::min(std::max(n * uh, 0.f), uh - 0.01f), uh);
        if (th) ty.add(((n - 0.5f - dy) * z + 0.5f) * tH, tH);
    }
    turn(s, l, Rect{ax.lo, ay.lo, ax.hi + 1, ay.hi + 1}, parts, par);
    int xa = 0, xb = uw;
    if (th) { while (xa < uw && tx.i0[xa] < 0) xa++; while (xb > xa && tx.i0[xb - 1] < 0) xb--; }
    const bool plain = win[2] >= 1.f;                    // the whole frame: pixel for pixel
    par(parts, [&](int k) {
        std::vector<float> v(uw), gr(uw), row[4];
        for (auto& c : row) c.resize(th ? tw : 0);
        for (int y = uh * k / parts; y < uh * (k + 1) / parts; y++) {
            Px* o = out + (size_t)y * uw;
            const uint8_t* a = s.up.data() + (size_t)ay.i0[y] * uw;
            if (plain) for (int x = 0; x < uw; x++) gr[x] = a[x];
            else {
                lerpRow(a, s.up.data() + (size_t)ay.i1[y] * uw, ay.f[y], ax.lo, ax.hi + 1, v.data());
                for (int x = 0; x < uw; x++) gr[x] = v[ax.i0[x]] + ax.f[x] * (v[ax.i1[x]] - v[ax.i0[x]]);
            }
            for (int x = 0; x < uw; x++) o[x] = (Px)(0xFF000000u | (uint32_t)(int)(gr[x] + 0.5f) * 0x010101u);
            if (!th || ty.i0[y] < 0) continue;
            // the thermal row between its two, per channel, then across
            const Px* p = th + (size_t)ty.i0[y] * tw; const Px* q = th + (size_t)ty.i1[y] * tw;
            const float fy = ty.f[y];
            const int c0 = tx.lo, c1 = tx.hi + 1;
            for (int c = 0; c < 3; c++) {
                float* d = row[c].data(); const int sh = 16 - 8 * c;
                for (int x = c0; x < c1; x++) {
                    const float A = (float)(((uint32_t)p[x] >> sh) & 0xFF), B = (float)(((uint32_t)q[x] >> sh) & 0xFF);
                    d[x] = A + fy * (B - A);
                }
            }
            if (cover) lerpRow(cover + (size_t)ty.i0[y] * tw, cover + (size_t)ty.i1[y] * tw, fy, c0, c1, row[3].data());
            for (int x = xa; x < xb; x++) {
                const int i = tx.i0[x], j = tx.i1[x]; const float f = tx.f[x];
                const float sa = cover ? st * (1.f / 255.f) * (row[3][i] + f * (row[3][j] - row[3][i])) : st;
                const float R = row[0][i] + f * (row[0][j] - row[0][i]), G = row[1][i] + f * (row[1][j] - row[1][i]);
                const float B = row[2][i] + f * (row[2][j] - row[2][i]), ck = std::min(CHROMA * sa, 1.f);
                const float w = (1.f - sa) * gr[x] + (sa - ck) * (0.299f * R + 0.587f * G + 0.114f * B) + 0.5f;
                o[x] = (Px)(0xFF000000u | byteOf(w + ck * R) << 16 | byteOf(w + ck * G) << 8 | byteOf(w + ck * B));
            }
        }
    });
    // Fusion.composeWide's rectangle; 1 px per 480 of the frame
    const float L = (0.5f + dx - 0.5f / z - win[0]) / win[2], T = (0.5f + dy - 0.5f / z - win[1]) / win[2], S = 1.f / z / win[2];
    const int x0 = (int)std::floor(L * uw), x1 = (int)std::ceil((L + S) * uw), y0 = (int)std::floor(T * uh), y1 = (int)std::ceil((T + S) * uh);
    const int line = std::max(1, std::min(uw, uh) / 480);
    const Px frame = (Px)0xFFE0E0E0u;
    auto fill = [&](int fx0, int fy0, int fx1, int fy1) {
        fx0 = std::max(fx0, std::max(x0, 0)); fx1 = std::min(fx1, std::min(x1, uw));
        fy0 = std::max(fy0, std::max(y0, 0)); fy1 = std::min(fy1, std::min(y1, uh));
        for (int y = fy0; y < fy1; y++) for (int x = fx0; x < fx1; x++) out[(size_t)y * uw + x] = frame;
    };
    fill(x0, y0, x1, y0 + line); fill(x0, y1 - line, x1, y1);
    fill(x0, y0, x0 + line, y1); fill(x1 - line, y0, x1, y1);
}

/** The visible frame as the camera hands it over (YUV_420_888: rows of [ys] bytes, chroma with
 *  strides [cs] / [cp]) → [y] w×h and, unless null, [uv] w×(h/2) as U V pairs, tightly packed;
 *  [half]: (w/2)×(h/2) means of [y], what everything but the display works on, and unless
 *  null its colour ([hu], [hv]: (w/4)×(h/4) means of [uv]). */
inline void take(const uint8_t* sy, int ys, const uint8_t* su, const uint8_t* sv, int cs, int cp, int w, int h,
                 uint8_t* y, uint8_t* uv, uint8_t* half, uint8_t* hu = nullptr, uint8_t* hv = nullptr) {
    const int hw = w / 2, hh = h / 2;
    for (int r = 0; r < hh; r++) {
        uint8_t* __restrict a = y + (size_t)2 * r * w;
        uint8_t* __restrict b = a + w;
        std::memcpy(a, sy + (size_t)2 * r * ys, w);
        std::memcpy(b, sy + (size_t)(2 * r + 1) * ys, w);
        uint8_t* __restrict d = half + (size_t)r * hw;
        for (int x = 0; x < hw; x++) d[x] = (uint8_t)((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1] + 2) >> 2);
        if (!uv) continue;
        uint8_t* __restrict c = uv + (size_t)r * w;
        const uint8_t* u = su + (size_t)r * cs; const uint8_t* v = sv + (size_t)r * cs;
        if (cp == 2 && v == u + 1) std::memcpy(c, u, (size_t)2 * hw - 1), c[2 * hw - 1] = v[2 * (hw - 1)];
        else for (int x = 0; x < hw; x++) { c[2 * x] = u[(size_t)x * cp]; c[2 * x + 1] = v[(size_t)x * cp]; }
        if (!hu || !(r & 1)) continue;
        const int qw = w / 4;
        const uint8_t* __restrict e = c - w;                // the chroma row above
        uint8_t* __restrict pu = hu + (size_t)(r / 2) * qw;
        uint8_t* __restrict pv = hv + (size_t)(r / 2) * qw;
        for (int x = 0; x < qw; x++) {
            pu[x] = (uint8_t)((e[4 * x] + e[4 * x + 2] + c[4 * x] + c[4 * x + 2] + 2) >> 2);
            pv[x] = (uint8_t)((e[4 * x + 1] + e[4 * x + 3] + c[4 * x + 1] + c[4 * x + 3] + 2) >> 2);
        }
    }
}

}  // namespace fusionhd
