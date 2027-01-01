// ltsr: the phone's thermal SR (ncnn_upscaler.cpp) for the desktop app (ThermalSr.kt).
// Same contract: the scalar field in (the current one, then the ones before it for a
// multi-frame model; a v8c one takes the denoised current field in front, and its history is
// aligned here: v8_align.h), palette-mapped ARGB at 4x out, through the shared range guard
// (sr_core.h) — for a v9 model averaged over time as well (sr_accum.h, sr_finish.h), which it
// sees as 17 more input planes. ncnn runs on a Vulkan GPU — Intel, AMD, NVIDIA, whichever the user picks,
// the discrete one by default — or on the CPU when there is none. Intel GPUs and NPUs also run
// it through OpenVINO (ov_net.h), several times faster; AMD NPUs and NVIDIA RTX GPUs through
// Windows ML (wml_net.h).
#include <jni.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

#include "gpu.h"
#include "net.h"
#include "ov_net.h"
#include "row_pool.h"
#include "sr_core.h"
#include "sr_detail.h"
#include "sr_finish.h"
#include "v8_align.h"
#include "wml_net.h"

using namespace srcore;

namespace {

std::mutex g_err_mu;
std::string g_err;
void set_error(const std::string& e) { std::lock_guard lk(g_err_mu); g_err = e; }

struct Session {
    ncnn::Net net;
    std::unique_ptr<ov_net::Net> ov;  // set: OpenVINO runs the model, [net] is empty
    std::unique_ptr<wml::Net> wm;   // set: Windows ML runs it
    int ovW = 0, ovH = 0;           // the size [ov] / [wm] was made for
    int gpu = -1;                   // -1: the CPU
    std::string input = "data";     // data, frames (v6), aligned (v8), aligned_iir (v8c), aligned_iir_state (v9)
    int mode = 0;                   // v8align::leadOf's input kind, from [input]
    v8align::Scratch v8;            // v8: the shift estimate's buffers
    std::vector<float> planar, frac;  // v8: the aligned frames, their sub-pixel remainders
    // v9: the picture averaged over time ([picture]); where it stood before the last frame, to draw that one again
    sraccum::State acc, before;
    srfinish::Buffers hd;
    std::vector<float> c0;          // the frame's denoised field, 0..1
    float detail = 0.f;             // detail enhancement (sr_detail.h), 0 = none … 1; its states as [acc] and [before]
    srdetail::State det, detBefore;
    srdetail::Work detWork;
    int next = 0;                   // nativeNext: 0 = the average starts again, 1 = goes on, 2 = the last frame once more
    float prepMs = 0.f, netMs = 0.f, postMs = 0.f;
    std::vector<int32_t> argb;
    std::vector<float> gmin, gmax;  // range guard (sr_core.h)
    std::vector<int> tx0, tx1;
    std::vector<float> tfx;
};

/** The range guard + palette over [POST_BANDS] row bands at once: on the GPU path it is
 *  the biggest CPU step of a frame (8 ms of a 50 ms frame on a UHD 620, ~1.5 ms split). One
 *  pool for every session, so one run at a time ([g_post_mu]). */
constexpr int POST_BANDS = 4;
std::mutex g_post_mu;

RowPool& srPool() {
    static RowPool* pool = new RowPool(POST_BANDS - 1);   // lives for the process, as frame_interp's
    return *pool;
}

template <class Px>
void postBands(Session* s, const float* o0, const float* o1, const float* o2, int w, int h,
               const Px* lut, Px* argb) {
    guardTaps(s, w);
    const int oh = h * 4;
    std::lock_guard lk(g_post_mu);
    srPool().run(POST_BANDS, [&](int i) {
        guardPaletteRows(s, o0, o1, o2, w, h, lut, argb, oh * i / POST_BANDS, oh * (i + 1) / POST_BANDS);
    });
}

void onPool(int parts, const std::function<void(int)>& fn) { srPool().run(parts, fn); }

sraccum::Params averaging() { sraccum::Params p; p.keep = sraccum::KEEP_V9; return p; }

/** v9, before the network: the average moved to this frame, into the network's last planes. */
bool recallAverage(Session* s, int w, int h, float lo, float hi, float* dst, size_t cs) {
    std::lock_guard lk(g_post_mu);
    if (s->next == 2) s->acc = s->before;
    else if (s->next == 0) s->acc.reset();
    s->before = s->acc;
    const bool have = sraccum::recall(s->acc, s->planar.data(), s->c0.data(), w, h, lo, hi, averaging(), POST_BANDS, onPool);
    sraccum::statePlanes(s->acc, have, s->c0.data(), w, h, lo, hi, dst, cs, 1, POST_BANDS, onPool);
    return have;
}

std::string jstr(JNIEnv* env, jstring s) {
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

const char* kind(int t) {
    switch (t) {
    case 0: return "discrete";
    case 1: return "integrated";
    case 2: return "virtual";
    default: return "cpu";
    }
}

}  // namespace

extern "C" {

/** The Vulkan devices, one "index\tname\tkind" each; empty without a Vulkan driver. */
JNIEXPORT jobjectArray JNICALL Java_com_magnity_desktop_ThermalSr_nativeGpus(JNIEnv* env, jclass) {
    int n = ncnn::get_gpu_count();
    jobjectArray a = env->NewObjectArray(n, env->FindClass("java/lang/String"), nullptr);
    for (int i = 0; i < n; i++) {
        const ncnn::GpuInfo& g = ncnn::get_gpu_info(i);
        std::string s = std::to_string(i) + "\t" + g.device_name() + "\t" + kind(g.type());
        env->SetObjectArrayElement(a, i, env->NewStringUTF(s.c_str()));
    }
    return a;
}

/** ncnn's pick: the first discrete GPU, else the first integrated one; -1 without any. */
JNIEXPORT jint JNICALL Java_com_magnity_desktop_ThermalSr_nativeDefaultGpu(JNIEnv*, jclass) {
    return ncnn::get_gpu_count() > 0 ? ncnn::get_default_gpu_index() : -1;
}

JNIEXPORT jstring JNICALL Java_com_magnity_desktop_ThermalSr_nativeLastError(JNIEnv* env, jclass) {
    std::lock_guard lk(g_err_mu);
    return env->NewStringUTF(g_err.c_str());
}

/** The model from [param] / [bin] on GPU [gpu] (-1: the CPU, [threads] of it); 0 on failure. */
JNIEXPORT jlong JNICALL Java_com_magnity_desktop_ThermalSr_nativeInit(
        JNIEnv* env, jclass, jstring jparam, jstring jbin, jint gpu, jint threads) {
    auto* s = new Session();
    const bool vk = gpu >= 0 && gpu < ncnn::get_gpu_count();
    s->net.opt.use_vulkan_compute = vk;
    if (vk) s->net.set_vulkan_device(gpu);
    s->net.opt.use_fp16_packed = true;
    s->net.opt.use_fp16_storage = true;
    s->net.opt.use_fp16_arithmetic = true;
    s->net.opt.num_threads = std::max(1, (int)threads);
    const std::string param = jstr(env, jparam), bin = jstr(env, jbin);
    int rc = s->net.load_param(param.c_str());
    if (rc == 0) rc = s->net.load_model(bin.c_str());
    if (rc != 0) {
        set_error("cannot load the model (" + param + "): " + std::to_string(rc));
        delete s;
        return 0;
    }
    s->gpu = vk ? (int)gpu : -1;
    if (!s->net.input_names().empty()) s->input = s->net.input_names()[0];
    s->mode = s->input == "aligned_iir_state" ? 3 : s->input == "aligned_iir" ? 2 : s->input == "aligned" ? 1 : 0;
    return reinterpret_cast<jlong>(s);
}

/** Linux: the system's libstdc++ (OpenVINO's), before Skia's library is loaded. That one has a
 *  copy of its own inside and exports its "unique" symbols, which the whole process then shares:
 *  first in, they leave OpenVINO's streams without their locale (a crash at the first number). */
JNIEXPORT void JNICALL Java_com_magnity_desktop_OpenVino_nativePrepare(JNIEnv*, jclass) {
#ifndef _WIN32
    dlopen("libstdc++.so.6", RTLD_NOW | RTLD_GLOBAL);
#endif
}

/** Opens OpenVINO's libraries [jfiles]; null when done, else why not. */
JNIEXPORT jstring JNICALL Java_com_magnity_desktop_OpenVino_nativeOpen(JNIEnv* env, jclass, jobjectArray jfiles) {
    std::vector<std::string> files;
    for (jsize i = 0; i < env->GetArrayLength(jfiles); i++)
        files.push_back(jstr(env, (jstring)env->GetObjectArrayElement(jfiles, i)));
    const std::string e = ov_net::open(files);
    return e.empty() ? nullptr : env->NewStringUTF(e.c_str());
}

JNIEXPORT jobjectArray JNICALL Java_com_magnity_desktop_OpenVino_nativeDevices(JNIEnv* env, jclass) {
    const auto d = ov_net::devices();
    jobjectArray a = env->NewObjectArray((jsize)d.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < d.size(); i++) env->SetObjectArrayElement(a, (jsize)i, env->NewStringUTF(d[i].c_str()));
    return a;
}

/** A session for [w]×[h] on OpenVINO's device [jdev] from the graph [jxml] and its [jweights];
 *  [mode]: as Session::mode. 0 on failure. */
JNIEXPORT jlong JNICALL Java_com_magnity_desktop_OpenVino_nativeInit(
        JNIEnv* env, jclass, jstring jxml, jbyteArray jweights, jstring jdev, jstring jcache, jint w, jint h, jint mode) {
    auto s = std::make_unique<Session>();
    s->ov = std::make_unique<ov_net::Net>();
    s->ovW = w; s->ovH = h; s->mode = mode;
    s->ov->weights.resize((size_t)env->GetArrayLength(jweights));
    env->GetByteArrayRegion(jweights, 0, (jsize)s->ov->weights.size(), reinterpret_cast<jbyte*>(s->ov->weights.data()));
    const std::string e = s->ov->init(jstr(env, jxml), jstr(env, jdev), jstr(env, jcache));
    if (!e.empty()) { set_error(e); return 0; }
    return reinterpret_cast<jlong>(s.release());
}

static jobjectArray strings(JNIEnv* env, const std::vector<std::string>& v) {
    jobjectArray a = env->NewObjectArray((jsize)v.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < v.size(); i++) env->SetObjectArrayElement(a, (jsize)i, env->NewStringUTF(v[i].c_str()));
    return a;
}

/** Windows ML's libraries: ONNX Runtime [jort] and the engine catalogue [jcat] (empty: only its
 *  CPU, for tests); null when done, else why not. */
JNIEXPORT jstring JNICALL Java_com_magnity_desktop_WinMl_nativeOpen(JNIEnv* env, jclass, jstring jort, jstring jcat) {
    const std::string e = wml::open(jstr(env, jort), jstr(env, jcat));
    return e.empty() ? nullptr : env->NewStringUTF(e.c_str());
}

JNIEXPORT jobjectArray JNICALL Java_com_magnity_desktop_WinMl_nativeEngines(JNIEnv* env, jclass) {
    return strings(env, wml::engines());
}

/** Engine [jname] ready for use (downloaded by Windows if need be); null when done. */
JNIEXPORT jstring JNICALL Java_com_magnity_desktop_WinMl_nativeReady(JNIEnv* env, jclass, jstring jname) {
    const std::string e = wml::ready(jstr(env, jname));
    return e.empty() ? nullptr : env->NewStringUTF(e.c_str());
}

/** Engine [jname]'s kinds of device: npu, gpu, cpu. */
JNIEXPORT jobjectArray JNICALL Java_com_magnity_desktop_WinMl_nativeKinds(JNIEnv* env, jclass, jstring jname) {
    std::vector<std::string> v;
    if (jstr(env, jname) == wml::CUDA_EP) return strings(env, {"gpu"});    // the session finds out
    for (auto* d : wml::devices(jstr(env, jname))) {
        const std::string t = wml::type(d);
        if (std::find(v.begin(), v.end(), t) == v.end()) v.push_back(t);
    }
    return strings(env, v);
}

/** A session for [w]×[h] of the .onnx [jmodel] on engine [jep]'s [jkind]; [jcompiled]: its
 *  compiled form's file; [mode]: as Session::mode; [sx], [sy]: a quantised model's steps, else 0;
 *  [whole]: refuse one the engine leaves a part of to the CPU; [comp]: it may be compiled. 0 on failure. */
JNIEXPORT jlong JNICALL Java_com_magnity_desktop_WinMl_nativeInit(
        JNIEnv* env, jclass, jstring jmodel, jstring jcompiled, jstring jep, jstring jkind, jint ch, jint w, jint h, jint mode,
        jfloat sx, jfloat sy, jboolean whole, jboolean comp) {
    auto s = std::make_unique<Session>();
    s->wm = std::make_unique<wml::Net>();
    s->ovW = w; s->ovH = h; s->mode = mode;
    const std::string e = s->wm->init(jstr(env, jmodel), jstr(env, jcompiled), jstr(env, jep), jstr(env, jkind), ch, w, h, sx, sy, whole, comp);
    if (!e.empty()) { set_error(e); return 0; }
    return reinterpret_cast<jlong>(s.release());
}

JNIEXPORT void JNICALL Java_com_magnity_desktop_ThermalSr_nativeRelease(JNIEnv*, jclass, jlong h) {
    delete reinterpret_cast<Session*>(h);
}

/** How the next nativeRun's frame follows the last (Session::next), a v9 model's average goes by it;
 *  [detail]: how strong detail enhancement is, 0 = none … 1. */
JNIEXPORT void JNICALL Java_com_magnity_desktop_ThermalSr_nativeNext(JNIEnv*, jclass, jlong h, jint next, jfloat detail) {
    if (auto* s = reinterpret_cast<Session*>(h)) { s->next = next; s->detail = detail; }
}

/** Input fill, network, palette + copy-out of the last run, ms, into [out] (3 floats). */
JNIEXPORT void JNICALL Java_com_magnity_desktop_ThermalSr_nativeTimings(JNIEnv* env, jclass, jlong h, jfloatArray out) {
    auto* s = reinterpret_cast<Session*>(h);
    if (!s) return;
    const float t[3] = {s->prepMs, s->netMs, s->postMs};
    env->SetFloatArrayRegion(out, 0, 3, t);
}

/**
 * field   planes × w*h scalars (°C): the current field, then the ones before it; a v8c model
 *         has the denoised current field in front of them
 * lo/hi   the display range; the network sees (v - lo) / (hi - lo) clamped to 0..1
 * lut     256 ARGB entries
 * inCh    the network's input channels (from the .param); a channel past [planes] gets plane 0
 * out     (w*4)*(h*4) ARGB
 */
JNIEXPORT jboolean JNICALL Java_com_magnity_desktop_ThermalSr_nativeRun(
        JNIEnv* env, jclass, jlong h, jfloatArray jfield, jint planes, jint w, jint hh,
        jfloat lo, jfloat hi, jintArray jlut, jint inCh, jintArray jout) {
    auto* s = reinterpret_cast<Session*>(h);
    if (!s) return JNI_FALSE;
    const int ow = w * 4, oh = hh * 4, n = w * hh;
    if (env->GetArrayLength(jout) < (jsize)(ow * oh)) { set_error("output array too small"); return JNI_FALSE; }
    using clock = std::chrono::steady_clock;
    auto ms = [](clock::time_point a, clock::time_point b) { return std::chrono::duration<float, std::milli>(b - a).count(); };
    const auto t0 = clock::now();
    const int ic = std::max(1, (int)inCh);
    const int L = v8align::leadOf(s->mode);
    const int F = s->mode ? v8align::alignedFrames(ic, s->mode) : ic;
    const int np = std::max(1 + L, std::min((int)planes, F + L));
    if (env->GetArrayLength(jfield) < (jsize)(np * n)) { set_error("field array too small"); return JNI_FALSE; }

    ncnn::Mat in(w, hh, ic);
    const float inv = 1.0f / std::max(hi - lo, 1e-6f);
    jfloat* field = env->GetFloatArrayElements(jfield, nullptr);
    if (s->mode) {
        if (L) normalise(field, n, lo, inv, in.channel(0), 1);
        std::lock_guard lk(g_post_mu);              // the history frames on the pool, one each
        v8align::prepAligned(s, field + (size_t)L * n, np - L, F, w, hh, lo, inv,
                             [](int parts, const std::function<void(int)>& fn) { srPool().run(parts, fn); });
    } else {
        for (int c = 0; c < np; c++) normalise(field + (size_t)c * n, n, lo, inv, in.channel(c), 1);
    }
    env->ReleaseFloatArrayElements(jfield, field, JNI_ABORT);
    const float* c0 = in.channel(0);
    if (s->mode) {
        for (int c = 0; c < F; c++)
            std::copy(s->planar.begin() + (size_t)c * n, s->planar.begin() + (size_t)(c + 1) * n,
                      static_cast<float*>(in.channel(L + c)));
        for (int c = L + F; c < ic - v8align::stateOf(s->mode); c++) in.channel(c).fill(s->frac[c - L - F]);
    } else {
        for (int c = np; c < ic; c++) std::copy(c0, c0 + n, static_cast<float*>(in.channel(c)));
    }
    neighbourRange(c0, w, hh, s->gmin, s->gmax);
    bool have = false;
    const bool state = v8align::stateOf(s->mode);
    if (state || s->detail > 0.f) s->c0.assign(c0, c0 + n);
    if (state) {
        have = recallAverage(s, w, hh, lo, hi, in.channel(ic - v8align::stateOf(s->mode)), in.cstep);
    }

    const auto t1 = clock::now();
    ncnn::Mat out;
    if (s->ov) {
        if (w != s->ovW || hh != s->ovH) { set_error("the model was made for another size"); return JNI_FALSE; }
        for (int c = 0; c < ic; c++) {
            const float* p = in.channel(c);
            std::copy(p, p + n, s->ov->input + (size_t)c * n);
        }
        if (!s->ov->run()) { set_error(std::string("OpenVINO: ") + ov_net::api().last_error()); return JNI_FALSE; }
        out = ncnn::Mat(ow, oh, 1, s->ov->output);
    } else if (s->wm) {
        if (w != s->ovW || hh != s->ovH || s->wm->input.size() != (size_t)ic * n) { set_error("the model was made for another size"); return JNI_FALSE; }
        for (int c = 0; c < ic; c++) {
            const float* p = in.channel(c);
            std::copy(p, p + n, s->wm->input.data() + (size_t)c * n);
        }
        if (!s->wm->run()) { set_error("Windows ML: " + s->wm->error); return JNI_FALSE; }
        out = ncnn::Mat(ow, oh, 1, s->wm->output.data());
    } else {
        ncnn::Extractor ex = s->net.create_extractor();
        ex.set_light_mode(true);
        if (ex.input(s->input.c_str(), in) != 0) { set_error("input blob '" + s->input + "' not found"); return JNI_FALSE; }
        if (ex.extract("output", out) != 0) { set_error("output blob 'output' not found"); return JNI_FALSE; }
    }
    const auto t2 = clock::now();
    if (out.w != ow || out.h != oh) {
        set_error("unexpected output " + std::to_string(out.w) + "x" + std::to_string(out.h));
        return JNI_FALSE;
    }
    jint* lut = env->GetIntArrayElements(jlut, nullptr);
    s->argb.resize((size_t)ow * oh);
    const float* o0 = out.channel(0);
    const float* o1 = out.c >= 3 ? static_cast<const float*>(out.channel(1)) : nullptr;
    const float* o2 = out.c >= 3 ? static_cast<const float*>(out.channel(2)) : nullptr;
    if (s->detail <= 0.f) { s->det.reset(); s->detBefore.reset(); }
    if (state || s->detail > 0.f) {
        std::lock_guard lk(g_post_mu);
        const float* raw = s->mode ? s->planar.data() : s->c0.data();
        srfinish::picture(s, s->hd, state ? &s->acc : nullptr, o0, o1, o2, raw, s->c0.data(), w, hh, lo, hi, POST_BANDS, onPool,
                          averaging(), have ? 1 : 0);
        if (s->detail > 0.f) {
            if (s->next == 2) s->det = s->detBefore;
            else if (s->next == 0) s->det.reset();
            s->detBefore = s->det;
            srdetail::enhance(s->det, s->detWork, state && s->acc.kept >= srdetail::SAME ? &s->acc.m : nullptr, s->hd.sharp.data(),
                              raw, s->c0.data(), w, hh, lo, hi, state, s->detail, POST_BANDS, onPool);
        }
        srfinish::colour(s->hd, w, hh, 1, reinterpret_cast<const int32_t*>(lut), s->argb.data(), POST_BANDS, onPool);
    } else postBands(s, o0, o1, o2, w, hh, reinterpret_cast<const int32_t*>(lut), s->argb.data());
    env->ReleaseIntArrayElements(jlut, lut, JNI_ABORT);
    env->SetIntArrayRegion(jout, 0, ow * oh, reinterpret_cast<const jint*>(s->argb.data()));
    const auto t3 = clock::now();
    s->prepMs = ms(t0, t1); s->netMs = ms(t1, t2); s->postMs = ms(t2, t3);
    return JNI_TRUE;
}

}  // extern "C"

// ---- frame interpolation ×2: the phone's frame_interp.cpp, for com.magnity.desktop.Interp ----

extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_FrameInterp_nativeInterpolate(
    JNIEnv* env, jobject thiz, jfloatArray prevField, jfloatArray curField, jint w, jint h,
    jfloat lo, jfloat hi, jintArray prevPx, jintArray curPx, jint outW, jint outH,
    jintArray out, jfloatArray stats);

extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_desktop_Interp_nativeInterpolate(
    JNIEnv* env, jobject thiz, jfloatArray prevField, jfloatArray curField, jint w, jint h,
    jfloat lo, jfloat hi, jintArray prevPx, jintArray curPx, jint outW, jint outH,
    jintArray out, jfloatArray stats) {
    return Java_com_magnity_viewer_pipeline_FrameInterp_nativeInterpolate(
        env, thiz, prevField, curField, w, h, lo, hi, prevPx, curPx, outW, outH, out, stats);
}
