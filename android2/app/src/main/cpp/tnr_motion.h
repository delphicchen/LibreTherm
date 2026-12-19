// Temporal denoise's motion compensation (TemporalDenoise.kt, 2.17.27): the whole-pixel shift
// that moves the denoiser's history onto the current frame, from v8_align.h's global estimate
// (the multi-frame SR's: pyramid, whole-pixel search, Lucas–Kanade). Both fields are put on a
// 0..1 scale by the current frame's 1st..99th percentile (at least 1 °C, as AUTO's range), the
// scale v8_align's Huber weight expects.
#pragma once

#include "v8_align.h"
#include <algorithm>
#include <cmath>
#include <vector>

namespace tnrmotion {

struct State {
    v8align::Scratch s;
    v8align::Hist hb;
    std::vector<float> cur, hist, sample;
};

/** m with hist(p + m) ≈ cur(p), whole pixels; false = no trustworthy estimate (flat scene,
 *  more than 16 px, too small a frame). */
inline bool shift(const float* cur, const float* hist, int w, int h, State& st, int& mx, int& my) {
    const size_t n = (size_t)w * h;
    st.sample.clear();
    for (size_t i = 0; i < n; i += 7) st.sample.push_back(cur[i]);
    if (st.sample.size() < 100) return false;
    const size_t k1 = st.sample.size() / 100, k99 = st.sample.size() - 1 - k1;
    std::nth_element(st.sample.begin(), st.sample.begin() + k1, st.sample.end());
    const float lo = st.sample[k1];
    std::nth_element(st.sample.begin(), st.sample.begin() + k99, st.sample.end());
    const float inv = 1.f / std::max(st.sample[k99] - lo, 1.f);
    st.cur.resize(n); st.hist.resize(n);
    for (size_t i = 0; i < n; i++) { st.cur[i] = (cur[i] - lo) * inv; st.hist[i] = (hist[i] - lo) * inv; }
    if (!v8align::setCurrent(st.cur.data(), w, h, st.s)) return false;
    float dx = 0, dy = 0;
    if (!v8align::estimateAgainst(st.hist.data(), st.s, st.hb, dx, dy)) return false;
    mx = (int)std::lround(dx); my = (int)std::lround(dy);
    return true;
}

}  // namespace tnrmotion
