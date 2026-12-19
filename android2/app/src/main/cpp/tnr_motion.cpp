// JNI for TnrMotion.kt: temporal denoise's motion compensation (tnr_motion.h). One caller at a
// time (the processing thread); the mutex only guards the shared buffers.
#include <jni.h>
#include <mutex>
#include <vector>
#include "tnr_motion.h"

namespace {
std::mutex g_mu;
tnrmotion::State g_state;
std::vector<float> g_cur, g_hist;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_TnrMotion_nativeShift(JNIEnv* env, jclass, jfloatArray cur, jfloatArray hist,
                                                       jint w, jint h, jintArray out) {
    const jsize n = w * h;
    if (w <= 0 || h <= 0 || env->GetArrayLength(cur) < n || env->GetArrayLength(hist) < n ||
        env->GetArrayLength(out) < 2) return JNI_FALSE;
    std::lock_guard<std::mutex> lk(g_mu);
    g_cur.resize(n); g_hist.resize(n);
    env->GetFloatArrayRegion(cur, 0, n, g_cur.data());
    env->GetFloatArrayRegion(hist, 0, n, g_hist.data());
    int m[2] = {0, 0};
    if (!tnrmotion::shift(g_cur.data(), g_hist.data(), w, h, g_state, m[0], m[1])) return JNI_FALSE;
    const jint o[2] = {m[0], m[1]};
    env->SetIntArrayRegion(out, 0, 2, o);
    return JNI_TRUE;
}
