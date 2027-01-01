// ncnn + Vulkan bridge for the thermal super-resolution model.
//
// The contract: in goes the scalar temperature field (before
// colouring), out comes palette-mapped ARGB at 4x. Doing the normalisation, the network
// and the palette lookup in one call keeps the per-frame JNI traffic to two arrays.
//
// The model is SRVGGNetCompact x4 (see sr_train/), values in 0..1. The first release is
// 3-channel: the grey field is replicated across RGB on the way in and the channels are
// averaged on the way out. The v2 recipe is 1-channel and takes the field as-is. The
// Kotlin side reads which from the .param and passes it in; the output side simply
// averages however many channels come back.
//
// v6 models take N frames (input blob `frames` instead of `data`): the current field and
// the ones before it, all normalised by the current display range. The caller passes as
// many planes as it has; channels without one get plane 0 — the first release's RGB
// (one plane, three channels) and a v6 model at the start of a stream alike.
//
// Range guard: every output pixel is clamped to [min, max] of the current field's 3×3
// neighbourhood around it (bilinearly upsampled, − GUARD_MARGIN_LO / + _HI). The network may sharpen
// an edge but cannot draw a spot hotter or colder than anything the sensor read nearby —
// the fake hot spot a thermal camera must not show. It removed ~95 % of them at no PSNR
// or sharpness cost (sr_train/PLAN_V6.md; reference: sr_train/scripts/guard_eval.py, `b01`).
//
// The NPU path (LiteRtSr.kt, android2/PLAN_NPU_SR.md) runs the same network through LiteRT
// instead: nativePrepNhwc and nativePost are this file's normalisation and range guard +
// palette around it, so both paths draw the same picture.

#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <chrono>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

#include "net.h"
#include "row_pool.h"
#include "sr_core.h"
#include "sr_detail.h"
#include "sr_finish.h"
#include "v8_align.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "MagViewerNcnn", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "MagViewerNcnn", __VA_ARGS__)

namespace {

struct Session {
    ncnn::Net net;
    bool vulkan = false;
    std::string input = "data";  // the model's input blob: data, or frames (v6)
    // last nativeRun split, ms: input fill, network (input + extract), palette + copy-out
    float prepMs = 0.f, netMs = 0.f, postMs = 0.f;
    std::vector<jint> argb;      // output staging, kept across frames (1.2 MB at 640x480)
    std::vector<float> gmin, gmax;  // range guard: the input's 3×3 min / max
    std::vector<int> tx0, tx1;      // range guard: bilinear column taps of the output
    std::vector<float> tfx;
    std::vector<float> c0;          // NPU path: the normalised current field, for the guard
    v8align::Scratch v8;            // v8: the shift estimate's pyramid (sr_train/PLAN_V8.md)
    std::vector<float> planar, frac;  // v8: the aligned frames, their sub-pixel remainders
    // HD (sr_finish.h), set per frame by nativeHd: the picture averaged over time, hdScale × 4
    int hdScale = 0;                // 0 = off: the plain range guard + palette
    int hdStream = 0;               // whose average: 0 none, 1 live, 2 playback, 3 live's, left as it is
    bool hdFresh = false;           // the average starts again with this frame
    bool hdTexture = true;          // sraccum::detail: what the network left out, averaged and added back
    float hdDetail = 0.f;           // detail enhancement (sr_detail.h): 0 = none … 1
    float lo = 0.f, hi = 1.f;       // NPU path: the display range of the last prep
    const float* raw = nullptr;     // the current field as raw as the model gets it, 0..1
    srfinish::Buffers hd;
    sraccum::State live, play;
    sraccum::State look;            // hdStream 3's copy of live, from the prep to the picture (v9)
    srdetail::State detLive, detPlay, detOnce;   // detOnce: a picture that joins no average
    srdetail::Work det;
    int ready = -1;                 // v9: sraccum::recall's answer for this frame, 0 or 1; −1 = not a v9 model
};

using namespace srcore;

/** The SR's worker threads: the range guard + palette's row bands and v8's history frames.
 *  One pool for every session, so one run at a time ([g_pool_mu]). */
constexpr int POST_BANDS = 4;
std::mutex g_pool_mu;

RowPool& srPool() {
    static RowPool* pool = new RowPool(POST_BANDS - 1);   // lives for the process, as frame_interp's
    return *pool;
}

/** The range guard + palette over [POST_BANDS] row bands at once, as the desktop does
 *  (desktop/native/sr/ltsr_jni.cpp): ~3 ms of a 160×120 frame on one core. */
void postBands(Session* s, const float* o0, const float* o1, const float* o2, int w, int h,
               const jint* lut, jint* argb) {
    guardTaps(s, w);
    const int oh = h * 4;
    std::lock_guard<std::mutex> lk(g_pool_mu);
    srPool().run(POST_BANDS, [&](int i) {
        guardPaletteRows(s, o0, o1, o2, w, h, lut, argb, oh * i / POST_BANDS, oh * (i + 1) / POST_BANDS);
    });
}

using ParFn = std::function<void(int)>;
void onPool(int parts, const ParFn& fn) { srPool().run(parts, fn); }

/** The average this frame joins, as set by nativeHd; null = none. */
sraccum::State* average(Session* s) {
    if (s->hdStream == 3) { s->look = s->live; return &s->look; }
    sraccum::State* acc = s->hdStream == 1 ? &s->live : s->hdStream == 2 ? &s->play : nullptr;
    if (acc && s->hdFresh) acc->reset();
    return acc;
}

/** v9, before the network: the average moved to this frame and laid into the network's last
 *  planes ([dst], [cs], [ps]: sraccum::statePlanes). No HD = no average, planes of 0. */
void prepState(Session* s, int w, int h, float lo, float hi, float* dst, size_t cs, size_t ps) {
    std::lock_guard<std::mutex> lk(g_pool_mu);
    sraccum::State* acc = s->hdScale ? average(s) : nullptr;
    sraccum::Params P; P.keep = sraccum::KEEP_V9;
    const bool have = acc && sraccum::recall(*acc, s->raw, s->c0.data(), w, h, lo, hi, P, POST_BANDS, onPool);
    static const sraccum::State none;
    sraccum::statePlanes(have ? *acc : none, have, s->c0.data(), w, h, lo, hi, dst, cs, ps, POST_BANDS, onPool);
    s->ready = have ? 1 : 0;
}

/** [postBands] for HD: [argb] is (w·4·hdScale) × (h·4·hdScale). [s]->raw and [s]->c0 are the
 *  frame's field, unfiltered and as it leads the model's input. */
void postHd(Session* s, const float* o0, const float* o1, const float* o2, int w, int h, float lo, float hi,
            const jint* lut, jint* argb) {
    std::lock_guard<std::mutex> lk(g_pool_mu);
    sraccum::Params P;
    if (!s->hdTexture) P.detail = 0.f;
    sraccum::State* acc;
    if (s->ready < 0) acc = average(s);
    else {                                        // [prepState] has it ready
        acc = s->hdStream == 1 ? &s->live : s->hdStream == 2 ? &s->play : s->hdStream == 3 ? &s->look : nullptr;
        P.keep = sraccum::KEEP_V9;
    }
    srfinish::picture(s, s->hd, acc, o0, o1, o2, s->raw, s->c0.data(), w, h, lo, hi, POST_BANDS, onPool, P, s->ready);
    if (s->hdStream == 3) s->detOnce = s->detLive;
    else if (s->hdStream == 0) s->detOnce.reset();
    srdetail::State& det = s->hdStream == 1 ? s->detLive : s->hdStream == 2 ? s->detPlay : s->detOnce;
    if (s->hdDetail > 0.f)
        srdetail::enhance(det, s->det, acc && acc->kept >= srdetail::SAME ? &acc->m : nullptr, s->hd.sharp.data(),
                          s->raw, s->c0.data(), w, h, lo, hi, acc != nullptr, s->hdDetail, POST_BANDS, onPool);
    else det.reset();
    srfinish::colour(s->hd, w, h, s->hdScale, lut, argb, POST_BANDS, onPool);
    if (s->hdStream == 3) s->look = {};
}

using v8align::alignedFrames;
using v8align::leadOf;
using v8align::stateOf;

/** v8align::prepAligned with the history frames on the pool, one each. */
void prepAligned(Session* s, const float* field, int np, int F, int w, int h, float lo, float inv) {
    std::lock_guard<std::mutex> lk(g_pool_mu);
    v8align::prepAligned(s, field, np, F, w, h, lo, inv,
                         [](int parts, const std::function<void(int)>& fn) { srPool().run(parts, fn); });
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativeInit(
        JNIEnv* env, jobject, jstring jparam, jstring jbin, jboolean useVulkan) {
    const char* param = env->GetStringUTFChars(jparam, nullptr);
    const char* bin = env->GetStringUTFChars(jbin, nullptr);

    auto* s = new Session();
    // fp16 storage/arithmetic is what the exported model was verified against; packing
    // and winograd are ncnn's own speed options and do not change the graph.
    s->net.opt.use_vulkan_compute = useVulkan == JNI_TRUE;
    s->net.opt.use_fp16_packed = true;
    s->net.opt.use_fp16_storage = true;
    s->net.opt.use_fp16_arithmetic = true;
    s->net.opt.num_threads = 4;

    int rc = s->net.load_param(param);
    if (rc != 0) {
        LOGE("load_param(%s) failed: %d", param, rc);
        delete s;
        s = nullptr;
    } else if ((rc = s->net.load_model(bin)) != 0) {
        LOGE("load_model(%s) failed: %d", bin, rc);
        delete s;
        s = nullptr;
    } else {
        s->vulkan = s->net.opt.use_vulkan_compute;
        if (!s->net.input_names().empty()) s->input = s->net.input_names()[0];
        LOGI("model loaded (%s), vulkan=%d, input %s", param, (int)s->vulkan, s->input.c_str());
    }

    env->ReleaseStringUTFChars(jparam, param);
    env->ReleaseStringUTFChars(jbin, bin);
    return reinterpret_cast<jlong>(s);
}

/** Same, but reading the model straight out of the APK's assets. */
extern "C" JNIEXPORT jlong JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativeInitAsset(
        JNIEnv* env, jobject, jobject assetManager, jstring jparam, jstring jbin,
        jboolean useVulkan) {
    AAssetManager* mgr = AAssetManager_fromJava(env, assetManager);
    if (mgr == nullptr) {
        LOGE("AAssetManager_fromJava failed");
        return 0;
    }
    const char* param = env->GetStringUTFChars(jparam, nullptr);
    const char* bin = env->GetStringUTFChars(jbin, nullptr);

    auto* s = new Session();
    s->net.opt.use_vulkan_compute = useVulkan == JNI_TRUE;
    s->net.opt.use_fp16_packed = true;
    s->net.opt.use_fp16_storage = true;
    s->net.opt.use_fp16_arithmetic = true;
    s->net.opt.num_threads = 4;

    int rc = s->net.load_param(mgr, param);
    if (rc != 0) {
        LOGE("asset load_param(%s) failed: %d", param, rc);
        delete s;
        s = nullptr;
    } else if ((rc = s->net.load_model(mgr, bin)) != 0) {
        LOGE("asset load_model(%s) failed: %d", bin, rc);
        delete s;
        s = nullptr;
    } else {
        s->vulkan = s->net.opt.use_vulkan_compute;
        if (!s->net.input_names().empty()) s->input = s->net.input_names()[0];
        LOGI("model loaded from assets (%s), vulkan=%d, input %s", param, (int)s->vulkan,
             s->input.c_str());
    }

    env->ReleaseStringUTFChars(jparam, param);
    env->ReleaseStringUTFChars(jbin, bin);
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativeRelease(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Session*>(handle);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativeGpuAvailable(JNIEnv*, jobject) {
    return ncnn::get_gpu_count() > 0 ? JNI_TRUE : JNI_FALSE;
}

/**
 * field   planes × w*h scalars (°C): the current field, then (v6) the ones before it
 * planes  how many fields [field] holds (≥ 1)
 * lo/hi   the current display range; the network sees (v - lo) / (hi - lo) clamped to 0..1
 * lut     256 ARGB entries
 * inCh    the network's input channels (read from the .param); a channel past [planes]
 *         gets plane 0
 * aligned v8: inCh = F frames + 2(F−1) shift planes; the history is aligned here first
 *         (v8align::leadOf has the kinds; for v9 the average is moved to this frame here too)
 * out     (w*4)*(h*4) ARGB, caller-allocated
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativeRun(
        JNIEnv* env, jobject, jlong handle, jfloatArray jfield, jint planes, jint w, jint h,
        jfloat lo, jfloat hi, jintArray jlut, jint inCh, jint aligned, jintArray jout) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr) return JNI_FALSE;

    const int ow = w * 4, oh = h * 4, hd = s->hdScale;
    if (env->GetArrayLength(jout) < (jsize)(ow * oh * std::max(1, hd * hd))) {
        LOGE("output array too small");
        return JNI_FALSE;
    }

    using clock = std::chrono::steady_clock;
    auto ms = [](clock::time_point a, clock::time_point b) {
        return std::chrono::duration<float, std::milli>(b - a).count();
    };
    const auto t0 = clock::now();
    const int n = w * h;
    const int ic = std::max(1, (int)inCh);
    const int L = leadOf(aligned);
    const int F = aligned ? alignedFrames(ic, aligned) : ic;
    const int np = std::max(1 + L, std::min((int)planes, F + L));
    if (env->GetArrayLength(jfield) < (jsize)(np * n)) {
        LOGE("field array too small for %d planes", np);
        return JNI_FALSE;
    }
    jfloat* field = env->GetFloatArrayElements(jfield, nullptr);

    ncnn::Mat in(w, h, ic);
    const float inv = 1.0f / std::max(hi - lo, 1e-6f);
    if (aligned) {
        if (L) normalise(field, n, lo, inv, in.channel(0), 1);
        prepAligned(s, field + (size_t)L * n, np - L, F, w, h, lo, inv);
        for (int c = 0; c < F; c++)
            std::copy(s->planar.begin() + (size_t)c * n, s->planar.begin() + (size_t)(c + 1) * n,
                      static_cast<float*>(in.channel(L + c)));
        for (int c = L + F; c < ic - stateOf(aligned); c++) in.channel(c).fill(s->frac[c - L - F]);
    } else {
        for (int c = 0; c < np; c++) normalise(field + (size_t)c * n, n, lo, inv, in.channel(c), 1);
        const float* f0 = in.channel(0);
        for (int c = np; c < ic; c++) {   // first-release RGB: R = G = B; v6: no history yet
            std::copy(f0, f0 + n, static_cast<float*>(in.channel(c)));
        }
    }
    const float* c0 = in.channel(0);
    env->ReleaseFloatArrayElements(jfield, field, JNI_ABORT);
    neighbourRange(c0, w, h, s->gmin, s->gmax);   // before the net: it may reuse [in]
    s->ready = -1;
    if (hd || stateOf(aligned)) {
        s->c0.assign(c0, c0 + n);
        s->raw = aligned ? s->planar.data() : s->c0.data();
    }
    if (stateOf(aligned)) prepState(s, w, h, lo, hi, in.channel(ic - stateOf(aligned)), in.cstep, 1);

    const auto t1 = clock::now();
    ncnn::Mat out;
    {
        ncnn::Extractor ex = s->net.create_extractor();
        ex.set_light_mode(true);
        if (ex.input(s->input.c_str(), in) != 0) {
            LOGE("input blob '%s' not found", s->input.c_str());
            return JNI_FALSE;
        }
        if (ex.extract("output", out) != 0) {
            LOGE("output blob 'output' not found");
            return JNI_FALSE;
        }
    }
    const auto t2 = clock::now();
    if (out.w != ow || out.h != oh) {
        LOGE("unexpected output %dx%d, wanted %dx%d", out.w, out.h, ow, oh);
        return JNI_FALSE;
    }

    jint* lut = env->GetIntArrayElements(jlut, nullptr);
    // back to one channel: 1-channel models as-is, RGB ones averaged
    const int oc = out.c;
    const float* o0 = out.channel(0);
    const float* o1 = oc >= 3 ? static_cast<const float*>(out.channel(1)) : nullptr;
    const float* o2 = oc >= 3 ? static_cast<const float*>(out.channel(2)) : nullptr;
    if (hd) {
        jint* px = env->GetIntArrayElements(jout, nullptr);
        postHd(s, o0, o1, o2, w, h, lo, hi, lut, px);
        env->ReleaseIntArrayElements(jout, px, 0);
    } else {
        s->argb.resize((size_t)ow * oh);
        postBands(s, o0, o1, o2, w, h, lut, s->argb.data());
        env->SetIntArrayRegion(jout, 0, ow * oh, s->argb.data());
    }
    env->ReleaseIntArrayElements(jlut, lut, JNI_ABORT);
    const auto t3 = clock::now();
    s->prepMs = ms(t0, t1);
    s->netMs = ms(t1, t2);
    s->postMs = ms(t2, t3);
    return JNI_TRUE;
}

/**
 * NPU path, before the network: nativeRun's normalisation, the planes interleaved into
 * [jdst] as h × w × inCh (NHWC, channel 0 the current field), and the range guard's
 * neighbourhood taken from the current field. Arguments as nativeRun's. [jready], or null: what
 * nativeAlignAhead made of the same frames (lo, hi and F the same).
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativePrepNhwc(
        JNIEnv* env, jobject, jlong handle, jfloatArray jfield, jint planes, jint w, jint h,
        jfloat lo, jfloat hi, jint inCh, jint aligned, jfloatArray jready, jfloatArray jdst) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr) return JNI_FALSE;
    const auto t0 = std::chrono::steady_clock::now();
    const int n = w * h;
    const int ic = std::max(1, (int)inCh);
    const int L = leadOf(aligned);
    const int F = aligned ? alignedFrames(ic, aligned) : ic;
    const int np = std::max(1 + L, std::min((int)planes, F + L));
    if (env->GetArrayLength(jfield) < (jsize)(np * n) || env->GetArrayLength(jdst) < (jsize)(ic * n)) {
        LOGE("NPU prep: arrays too small for %d planes of %dx%d", np, w, h);
        return JNI_FALSE;
    }
    jfloat* field = env->GetFloatArrayElements(jfield, nullptr);
    jfloat* dst = env->GetFloatArrayElements(jdst, nullptr);
    const float inv = 1.0f / std::max(hi - lo, 1e-6f);
    if (aligned) {
        if (L) normalise(field, n, lo, inv, dst, ic);
        const size_t fn = (size_t)F * n, rest = (size_t)2 * (F - 1);
        if (jready != nullptr && env->GetArrayLength(jready) == (jsize)(fn + rest)) {
            s->planar.resize(fn); s->frac.resize(rest);
            env->GetFloatArrayRegion(jready, 0, (jsize)fn, s->planar.data());
            env->GetFloatArrayRegion(jready, (jsize)fn, (jsize)rest, s->frac.data());
        } else {
            prepAligned(s, field + (size_t)L * n, np - L, F, w, h, lo, inv);
        }
        for (int c = 0; c < F; c++) {
            const float* p = s->planar.data() + (size_t)c * n;
            for (int i = 0; i < n; i++) dst[(size_t)i * ic + L + c] = p[i];
        }
        for (int c = L + F; c < ic - stateOf(aligned); c++)
            for (int i = 0; i < n; i++) dst[(size_t)i * ic + c] = s->frac[c - L - F];
    } else {
        for (int c = 0; c < np; c++) normalise(field + (size_t)c * n, n, lo, inv, dst + c, ic);
        for (int c = np; c < ic; c++) {   // v6 at the start of a stream: no history yet
            for (int i = 0; i < n; i++) dst[(size_t)i * ic + c] = dst[(size_t)i * ic];
        }
    }
    s->c0.resize(n);
    for (int i = 0; i < n; i++) s->c0[i] = dst[(size_t)i * ic];
    env->ReleaseFloatArrayElements(jfield, field, JNI_ABORT);
    s->raw = aligned ? s->planar.data() : s->c0.data();
    s->ready = -1;
    if (stateOf(aligned)) prepState(s, w, h, lo, hi, dst + ic - stateOf(aligned), 1, ic);
    env->ReleaseFloatArrayElements(jdst, dst, 0);
    neighbourRange(s->c0.data(), w, h, s->gmin, s->gmax);
    s->lo = lo; s->hi = hi;
    s->prepMs = std::chrono::duration<float, std::milli>(std::chrono::steady_clock::now() - t0).count();
    return JNI_TRUE;
}

/**
 * A frame's alignment ahead of its nativePrepNhwc, on the caller's thread (one at a time) while the
 * network still draws the frame before it: the F frames of [jfield] (w × h each, newest first; [planes]
 * of them there) normalised and moved onto the newest, then the 2·(F−1) remainders, into [jdst].
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_AlignAhead_nativeAlignAhead(
        JNIEnv* env, jobject, jfloatArray jfield, jint planes, jint F, jint w, jint h, jfloat lo, jfloat hi,
        jfloatArray jdst) {
    struct Ahead { v8align::Scratch v8; std::vector<float> planar, frac; };
    static Ahead* a = new Ahead;                             // lives for the process, as srPool's threads
    const size_t n = (size_t)w * h, fn = (size_t)F * n, rest = (size_t)2 * (F - 1);
    if (F < 1 || planes < 1 || planes > F || (size_t)env->GetArrayLength(jfield) < planes * n ||
        (size_t)env->GetArrayLength(jdst) != fn + rest) return JNI_FALSE;
    jfloat* field = env->GetFloatArrayElements(jfield, nullptr);
    v8align::prepAligned(a, field, planes, F, w, h, lo, 1.0f / std::max(hi - lo, 1e-6f));
    env->ReleaseFloatArrayElements(jfield, field, JNI_ABORT);
    env->SetFloatArrayRegion(jdst, 0, (jsize)fn, a->planar.data());
    env->SetFloatArrayRegion(jdst, (jsize)fn, (jsize)rest, a->frac.data());
    return JNI_TRUE;
}

/**
 * NPU path, after the network: [jnet] is its (w*4)×(h*4) one-channel output, 0..1 but not
 * clamped; out comes ARGB as nativeRun's, range guard included (the neighbourhood from the
 * last nativePrepNhwc).
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativePost(
        JNIEnv* env, jobject, jlong handle, jfloatArray jnet, jint w, jint h, jintArray jlut,
        jintArray jout) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr) return JNI_FALSE;
    const auto t0 = std::chrono::steady_clock::now();
    const int ow = w * 4, oh = h * 4, hd = s->hdScale;
    if (env->GetArrayLength(jnet) < (jsize)(ow * oh) ||
        env->GetArrayLength(jout) < (jsize)(ow * oh * std::max(1, hd * hd)) ||
        s->gmin.size() != (size_t)w * h) {
        LOGE("NPU post: %dx%d does not match the arrays or the last prep", w, h);
        return JNI_FALSE;
    }
    jfloat* net = env->GetFloatArrayElements(jnet, nullptr);
    jint* lut = env->GetIntArrayElements(jlut, nullptr);
    if (hd) {
        jint* px = env->GetIntArrayElements(jout, nullptr);
        postHd(s, net, nullptr, nullptr, w, h, s->lo, s->hi, lut, px);
        env->ReleaseIntArrayElements(jout, px, 0);
    } else {
        s->argb.resize((size_t)ow * oh);
        postBands(s, net, nullptr, nullptr, w, h, lut, s->argb.data());
        env->SetIntArrayRegion(jout, 0, ow * oh, s->argb.data());
    }
    env->ReleaseIntArrayElements(jlut, lut, JNI_ABORT);
    env->ReleaseFloatArrayElements(jnet, net, JNI_ABORT);
    s->postMs = std::chrono::duration<float, std::milli>(std::chrono::steady_clock::now() - t0).count();
    return JNI_TRUE;
}

/**
 * How the next nativeRun / nativePost finishes its picture: [scale] 0 = the range guard and the
 * palette, 4w × 4h; 1 or 2 = averaged over time as well (sr_finish.h), 4w·scale × 4h·scale.
 * [stream], [fresh], [texture] and [detail]: Session::hdStream, hdFresh, hdTexture, hdDetail.
 */
extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativeHd(
        JNIEnv*, jobject, jlong handle, jint scale, jint stream, jboolean fresh, jboolean texture,
        jfloat detail) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr) return;
    s->hdScale = scale; s->hdStream = stream; s->hdFresh = fresh == JNI_TRUE; s->hdTexture = texture == JNI_TRUE;
    s->hdDetail = detail;
}

/** The last nativeRun's split in ms: {input fill, network, palette + copy-out}. */
extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NcnnUpscaler_nativeTimings(
        JNIEnv* env, jobject, jlong handle, jfloatArray jout) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr || env->GetArrayLength(jout) < 3) return;
    const jfloat t[3] = {s->prepMs, s->netMs, s->postMs};
    env->SetFloatArrayRegion(jout, 0, 3, t);
}
