// NpuIo.kt: float <-> int16 around the int8-weight NPU models. Plain loops clang vectorises.
#include <jni.h>
#include <cmath>
#include <cstdint>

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
