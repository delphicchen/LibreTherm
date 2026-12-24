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
