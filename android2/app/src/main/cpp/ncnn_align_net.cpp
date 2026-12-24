// ncnn bridge for the alignment net: estimates a residual (ddx, ddy) offset correction
// to add on top of FusionCalibration so the existing SR pipeline runs unchanged.
//
// in0  thermal frame, 30×40
// in1  visible search window around the calibrated footprint, 100×136, or the wide look's
//      140×192 (sizes come from NcnnAlignNet.kt)
// out  3 floats: [ddx, ddy, confidence] — footprint fractions, softmax peak
// The graph is run up to its two normalised feature maps (convolutions: any window size);
// the match itself is align_match.h, as after the NPU's encoders.

#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <string>
#include <vector>

#include "align_match.h"
#include "layer.h"
#include "net.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  "MagViewerAlign", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "MagViewerAlign", __VA_ARGS__)

namespace {

struct AlignSession {
    ncnn::Net net;
    int ft = -1, fv = -1;          // blobs: thermal / visible features, normalised
};

// the two Normalize layers' outputs, thermal first (the order of SearchAlignNet.forward)
bool findFeatures(AlignSession& s) {
    for (const ncnn::Layer* l : s.net.layers()) {
        if (l->type != "Normalize" || l->tops.empty()) continue;
        if (s.ft < 0) s.ft = l->tops[0];
        else if (s.fv < 0) s.fv = l->tops[0];
        else return false;
    }
    return s.fv >= 0;
}

// ncnn's c planes of h×w → channels last
void channelsLast(const ncnn::Mat& m, std::vector<float>& out) {
    out.resize(size_t(m.w) * m.h * m.c);
    for (int k = 0; k < m.c; k++) {
        const float* p = m.channel(k);
        for (int i = 0; i < m.w * m.h; i++) out[size_t(i) * m.c + k] = p[i];
    }
}

// the soft-argmax is too touchy for fp16; the net costs ~nothing
void fp32(ncnn::Option& o) {
    o.use_fp16_packed = false;
    o.use_fp16_storage = false;
    o.use_fp16_arithmetic = false;
}

} // namespace

extern "C" {

// ── init from file paths ──────────────────────────────────────────────────────
JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_NcnnAlignNet_nativeInitFile(
        JNIEnv* env, jobject thiz,
        jstring jParamPath, jstring jBinPath) {
    auto* s = new AlignSession();
    s->net.opt.use_vulkan_compute = false;
    // its own thread, beside the render thread's SR: two cores, the frame does not wait on it
    s->net.opt.num_threads = 2;
    fp32(s->net.opt);
    const char* p = env->GetStringUTFChars(jParamPath, nullptr);
    const char* b = env->GetStringUTFChars(jBinPath,   nullptr);
    int rp = s->net.load_param(p), rb = s->net.load_model(b);
    env->ReleaseStringUTFChars(jParamPath, p);
    env->ReleaseStringUTFChars(jBinPath,   b);
    if (rp || rb) { LOGE("load_param/model failed %d/%d", rp, rb); delete s; return JNI_FALSE; }
    if (!findFeatures(*s)) { LOGE("not a search align net"); delete s; return JNI_FALSE; }
    auto* f = reinterpret_cast<jfieldID>(env->GetFieldID(env->GetObjectClass(thiz), "handle", "J"));
    env->SetLongField(thiz, f, (jlong)s);
    LOGI("loaded from files");
    return JNI_TRUE;
}

// ── init from assets ─────────────────────────────────────────────────────────
JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_NcnnAlignNet_nativeInitAsset(
        JNIEnv* env, jobject thiz,
        jobject assetMgr, jstring jParamName, jstring jBinName) {
    AAssetManager* mgr = AAssetManager_fromJava(env, assetMgr);
    auto* s = new AlignSession();
    s->net.opt.use_vulkan_compute = false;
    // its own thread, beside the render thread's SR: two cores, the frame does not wait on it
    s->net.opt.num_threads = 2;
    fp32(s->net.opt);
    const char* p = env->GetStringUTFChars(jParamName, nullptr);
    const char* b = env->GetStringUTFChars(jBinName,   nullptr);
    int rp = s->net.load_param(mgr, p), rb = s->net.load_model(mgr, b);
    env->ReleaseStringUTFChars(jParamName, p);
    env->ReleaseStringUTFChars(jBinName,   b);
    if (rp || rb) { LOGE("asset load failed %d/%d", rp, rb); delete s; return JNI_FALSE; }
    if (!findFeatures(*s)) { LOGE("not a search align net"); delete s; return JNI_FALSE; }
    auto* f = reinterpret_cast<jfieldID>(env->GetFieldID(env->GetObjectClass(thiz), "handle", "J"));
    env->SetLongField(thiz, f, (jlong)s);
    LOGI("loaded from assets");
    return JNI_TRUE;
}

// ── run ──────────────────────────────────────────────────────────────────────
JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_NcnnAlignNet_nativeRun(
        JNIEnv* env, jobject thiz,
        jfloatArray jTField, jint tW, jint tH,
        jfloatArray jVLuma, jint vW, jint vH,
        jfloat temp, jfloatArray jOut) {
    auto* f = reinterpret_cast<jfieldID>(env->GetFieldID(env->GetObjectClass(thiz), "handle", "J"));
    auto* s = reinterpret_cast<AlignSession*>(env->GetLongField(thiz, f));
    if (!s) return JNI_FALSE;
    if (env->GetArrayLength(jTField) < tW * tH || env->GetArrayLength(jVLuma) < vW * vH) {
        LOGE("input arrays smaller than %dx%d / %dx%d", tW, tH, vW, vH);
        return JNI_FALSE;
    }

    jfloat* tData = env->GetFloatArrayElements(jTField, nullptr);
    jfloat* vData = env->GetFloatArrayElements(jVLuma,  nullptr);

    // ncnn Mat is W×H×C. 3-D with c = 1, as pnnx exported the graph: its first per-sample
    // mean reduces axes (h, w) of a 3-D blob — on a 2-D Mat it took the wrong axes
    // (wrong output on x86, NaN on the phone; test9)
    ncnn::Mat inT = ncnn::Mat(tW, tH, 1, (void*)tData, sizeof(float));
    ncnn::Mat inV = ncnn::Mat(vW, vH, 1, (void*)vData, sizeof(float));

    ncnn::Extractor ex = s->net.create_extractor();
    ex.input("in0", inT);
    ex.input("in1", inV);

    ncnn::Mat mt, mv;
    int rc = ex.extract(s->ft, mt);
    if (rc == 0) rc = ex.extract(s->fv, mv);

    env->ReleaseFloatArrayElements(jTField, tData, JNI_ABORT);
    env->ReleaseFloatArrayElements(jVLuma,  vData, JNI_ABORT);

    if (rc != 0 || mt.c != mv.c || mv.w < mt.w || mv.h < mt.h || (mv.w - mt.w) % 2 || (mv.h - mt.h) % 2) {
        LOGE("extract failed %d", rc);
        return JNI_FALSE;
    }
    std::vector<float> ft, fv;
    channelsLast(mt, ft);
    channelsLast(mv, fv);
    jfloat out[3];
    if (!alignMatch(ft, fv, mt.h, mt.w, (mv.h - mt.h) / 2, (mv.w - mt.w) / 2, mt.c, temp, out)) return JNI_FALSE;
    env->SetFloatArrayRegion(jOut, 0, 3, out);
    return JNI_TRUE;
}

// ── LiteRtAlign: the match after the NPU's encoders ──────────────────────────
// ft (fh, fw, c) and fv (fh+2ry, fw+2rx, c), channels last, not normalised.
JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_LiteRtAlign_nativeMatch(
        JNIEnv* env, jobject /*thiz*/,
        jfloatArray jFt, jfloatArray jFv, jint fh, jint fw, jint ry, jint rx, jint c,
        jfloat temp, jfloatArray jOut) {
    const int vh = fh + 2 * ry, vw = fw + 2 * rx;
    if (fh <= 0 || fw <= 0 || ry < 0 || rx < 0 || c <= 0 ||
        env->GetArrayLength(jFt) < fh * fw * c || env->GetArrayLength(jFv) < vh * vw * c ||
        env->GetArrayLength(jOut) < 3) {
        LOGE("nativeMatch: arrays smaller than %dx%dx%d / %dx%dx%d", fh, fw, c, vh, vw, c);
        return JNI_FALSE;
    }
    std::vector<float> ft(fh * fw * c), fv(vh * vw * c);
    env->GetFloatArrayRegion(jFt, 0, fh * fw * c, ft.data());
    env->GetFloatArrayRegion(jFv, 0, vh * vw * c, fv.data());
    jfloat out[3];
    if (!alignMatch(ft, fv, fh, fw, ry, rx, c, temp, out)) return JNI_FALSE;
    env->SetFloatArrayRegion(jOut, 0, 3, out);
    return JNI_TRUE;
}

// ── close ─────────────────────────────────────────────────────────────────────
JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NcnnAlignNet_nativeClose(
        JNIEnv* env, jobject thiz) {
    auto* f = reinterpret_cast<jfieldID>(env->GetFieldID(env->GetObjectClass(thiz), "handle", "J"));
    delete reinterpret_cast<AlignSession*>(env->GetLongField(thiz, f));
    env->SetLongField(thiz, f, 0L);
}

} // extern "C"
