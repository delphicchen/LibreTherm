// The app's "high quality" picture (android2/app/src/main/cpp: sr_finish.h, sr_accum.h,
// sr_motion.h) as a C library for hd_eval.py, which builds it.
#include <functional>

#include "row_pool.h"
#include "sr_finish.h"

namespace {
struct Session { std::vector<float> gmin, gmax; srfinish::Buffers b; sraccum::State acc; };
RowPool& pool() { static RowPool* p = new RowPool(3); return *p; }      // made by its first user, after a fork
const auto par = [](int parts, const std::function<void(int)>& f) { pool().run(parts, f); };
}  // namespace

extern "C" {
Session* hd_new() { return new Session(); }

/** [net] 4w×4h, [raw] and [calm] w×h, all 0..1 of lo..hi. [knob]: keep, keepRes, detail, map.
 *  Out: the float picture; [info]: share kept, dx, dy, xx, xy, yx, yy. */
void hd_picture(Session* s, const float* net, const float* raw, const float* calm, int w, int h,
                float lo, float hi, const float* knob, float* out, float* info) {
    sraccum::Params p;
    p.keep = knob[0]; p.keepRes = knob[1]; p.detail = knob[2]; p.map = knob[3] != 0;
    srcore::neighbourRange(calm, w, h, s->gmin, s->gmax);
    srfinish::picture(s, s->b, &s->acc, net, nullptr, nullptr, raw, calm, w, h, lo, hi, 4, par, p);
    std::copy(s->b.sharp.begin(), s->b.sharp.end(), out);
    const srmotion::Motion& m = s->acc.m;
    const float v[7] = {s->acc.kept, m.dx, m.dy, m.xx, m.xy, m.yx, m.yy};
    std::copy(v, v + 7, info);
}

/** The last picture through a palette of 256 at 1 or 2 times 4w×4h. */
void hd_colour(Session* s, int w, int h, int scale, const uint32_t* lut, uint32_t* out) {
    srfinish::colour(s->b, w, h, scale, lut, out, 4, par);
}
}
