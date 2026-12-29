// NpuIo.kt: float <-> int16 around the int8-weight NPU models. Plain loops clang vectorises.
#include <jni.h>
#include <cmath>
#include <cstdint>
#include <algorithm>

#include "align_io.h"

extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NpuIo_toInt16(JNIEnv* env, jobject, jfloatArray jx, jfloat scale, jshortArray jout) {
    const jsize n = env->GetArrayLength(jx);
    if (env->GetArrayLength(jout) < n) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "output shorter than the input");
        return;
    }
    auto* x = static_cast<const float*>(env->GetPrimitiveArrayCritical(jx, nullptr));
    auto* o = static_cast<int16_t*>(env->GetPrimitiveArrayCritical(jout, nullptr));
    if (x && o) {
        const float k = 1.0f / scale;
        for (jsize i = 0; i < n; i++) {
            float v = std::floor(x[i] * k + 0.5f);
            v = v > -32768.0f ? v : -32768.0f;          // NaN ends up here, not undefined
            v = v < 32767.0f ? v : 32767.0f;
            o[i] = static_cast<int16_t>(static_cast<int32_t>(v));
        }
    }
    if (o) env->ReleasePrimitiveArrayCritical(jout, o, 0);
    if (x) env->ReleasePrimitiveArrayCritical(jx, const_cast<float*>(x), JNI_ABORT);
}

extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NpuIo_fromInt16(JNIEnv* env, jobject, jshortArray jsrc, jfloat scale,
                                                 jint w, jint h, jint stride, jfloatArray jout) {
    if (w <= 0 || h <= 0 || stride < w || env->GetArrayLength(jsrc) < (jlong)stride * (h - 1) + w ||
        env->GetArrayLength(jout) < (jlong)w * h) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "NPU output does not match the frame");
        return;
    }
    auto* s = static_cast<const int16_t*>(env->GetPrimitiveArrayCritical(jsrc, nullptr));
    auto* o = static_cast<float*>(env->GetPrimitiveArrayCritical(jout, nullptr));
    if (s && o) {
        for (jint y = 0; y < h; y++) {
            const int16_t* a = s + (size_t)y * stride;
            float* b = o + (size_t)y * w;
            for (jint x = 0; x < w; x++) b[x] = (float)a[x] * scale;
        }
    }
    if (o) env->ReleasePrimitiveArrayCritical(jout, o, 0);
    if (s) env->ReleasePrimitiveArrayCritical(jsrc, const_cast<int16_t*>(s), JNI_ABORT);
}

/** A network without its last step (sr_train/scripts/export_core.py): [src] has 16 planes on the sensor's grid,
 *  rows [stride] pixels long, times [scale]; each pixel's 16 go to its 4 × 4 in [o] (4w wide), on
 *  top of the first of [in]'s [ch] planes, the frame itself. */
template <class T>
static void layCore(const T* src, float scale, const float* in, int ch, int w, int h, int stride, float* o) {
    for (int y = 0; y < h; y++) {
        const T* s = src + (size_t)y * stride * 16;
        const float* lead = in + (size_t)y * stride * ch;
        for (int j = 0; j < 4; j++) {
            float* __restrict d = o + (size_t)(4 * y + j) * 4 * w;
            const T* __restrict q = s + 4 * j;
            for (int x = 0; x < w; x++)
                for (int k = 0; k < 4; k++) d[4 * x + k] = (float)q[16 * x + k] * scale + lead[(size_t)x * ch];
        }
    }
}
static bool coreArgs(JNIEnv* env, jarray src, jfloatArray in, jint ch, jint w, jint h, jint stride, jfloatArray out) {
    const bool ok = w > 0 && h > 0 && ch > 0 && stride >= w && env->GetArrayLength(src) >= (jlong)stride * h * 16 &&
                    env->GetArrayLength(in) >= (jlong)stride * h * ch && env->GetArrayLength(out) >= (jlong)w * h * 16;
    if (!ok) env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "NPU output does not match the frame");
    return ok;
}
template <class T>
static void coreToPicture(JNIEnv* env, jarray jsrc, float scale, jfloatArray jin, jint ch, jint w, jint h, jint stride, jfloatArray jout) {
    if (!coreArgs(env, jsrc, jin, ch, w, h, stride, jout)) return;
    auto* s = static_cast<const T*>(env->GetPrimitiveArrayCritical(jsrc, nullptr));
    auto* in = static_cast<const float*>(env->GetPrimitiveArrayCritical(jin, nullptr));
    auto* o = static_cast<float*>(env->GetPrimitiveArrayCritical(jout, nullptr));
    if (s && in && o) layCore(s, scale, in, ch, w, h, stride, o);
    if (o) env->ReleasePrimitiveArrayCritical(jout, o, 0);
    if (in) env->ReleasePrimitiveArrayCritical(jin, const_cast<float*>(in), JNI_ABORT);
    if (s) env->ReleasePrimitiveArrayCritical(jsrc, const_cast<T*>(s), JNI_ABORT);
}
extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NpuIo_coreInt16(JNIEnv* env, jobject, jshortArray src, jfloat scale, jfloatArray in,
                                                 jint ch, jint w, jint h, jint stride, jfloatArray out) {
    coreToPicture<int16_t>(env, src, scale, in, ch, w, h, stride, out);
}
extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NpuIo_coreFloat(JNIEnv* env, jobject, jfloatArray src, jfloatArray in,
                                                 jint ch, jint w, jint h, jint stride, jfloatArray out) {
    coreToPicture<float>(env, src, 1.f, in, ch, w, h, stride, out);
}

// ── AI 對齊's inputs (align_io.h) ─────────────────────────────────────────────
// xs / ys index src as xs[i] + ys[j]: checked once here, not per sample
static bool boxArgs(JNIEnv* env, jsize n, jintArray jx, jintArray jy, jint nw, jint nh, jfloatArray jout,
                    std::vector<int32_t>& xs, std::vector<int32_t>& ys) {
    bool ok = nw > 0 && nh > 0 && env->GetArrayLength(jx) == 4 * nw && env->GetArrayLength(jy) == 4 * nh &&
              env->GetArrayLength(jout) >= nw * nh;
    if (ok) {
        xs.resize(4 * nw); ys.resize(4 * nh);
        env->GetIntArrayRegion(jx, 0, 4 * nw, xs.data());
        env->GetIntArrayRegion(jy, 0, 4 * nh, ys.data());
        const auto x = std::minmax_element(xs.begin(), xs.end()), y = std::minmax_element(ys.begin(), ys.end());
        ok = *x.first >= 0 && *y.first >= 0 && int64_t(*x.second) + *y.second < n;
    }
    if (!ok) env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "samples outside the picture");
    return ok;
}

extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NpuIo_boxLuma(JNIEnv* env, jobject, jbyteArray jsrc, jintArray jx, jintArray jy,
                                               jint nw, jint nh, jfloatArray jout) {
    std::vector<int32_t> xs, ys;
    if (!boxArgs(env, env->GetArrayLength(jsrc), jx, jy, nw, nh, jout, xs, ys)) return;
    auto* s = static_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jsrc, nullptr));
    auto* o = static_cast<float*>(env->GetPrimitiveArrayCritical(jout, nullptr));
    if (s && o) boxCellsU8(s, xs.data(), ys.data(), nw, nh, o);
    if (o) env->ReleasePrimitiveArrayCritical(jout, o, 0);
    if (s) env->ReleasePrimitiveArrayCritical(jsrc, const_cast<uint8_t*>(s), JNI_ABORT);
}

extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NpuIo_boxField(JNIEnv* env, jobject, jfloatArray jsrc, jfloat lo, jfloat range,
                                                jintArray jx, jintArray jy, jint nw, jint nh, jfloatArray jout) {
    std::vector<int32_t> xs, ys;
    if (!boxArgs(env, env->GetArrayLength(jsrc), jx, jy, nw, nh, jout, xs, ys)) return;
    auto* s = static_cast<const float*>(env->GetPrimitiveArrayCritical(jsrc, nullptr));
    auto* o = static_cast<float*>(env->GetPrimitiveArrayCritical(jout, nullptr));
    if (s && o) boxCellsF32(s, lo, range, xs.data(), ys.data(), nw, nh, o);
    if (o) env->ReleasePrimitiveArrayCritical(jout, o, 0);
    if (s) env->ReleasePrimitiveArrayCritical(jsrc, const_cast<float*>(s), JNI_ABORT);
}

extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_NpuIo_standardise(JNIEnv* env, jobject, jfloatArray jx, jfloatArray jout) {
    const jsize n = env->GetArrayLength(jx);
    if (n == 0 || env->GetArrayLength(jout) < n) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "output shorter than the input");
        return;
    }
    auto* x = static_cast<const float*>(env->GetPrimitiveArrayCritical(jx, nullptr));
    auto* o = static_cast<float*>(env->GetPrimitiveArrayCritical(jout, nullptr));
    if (x && o) standardise(x, n, o);
    if (o) env->ReleasePrimitiveArrayCritical(jout, o, 0);
    if (x) env->ReleasePrimitiveArrayCritical(jx, const_cast<float*>(x), JNI_ABORT);
}
