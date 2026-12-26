// ltvideo for the JVM (com.magnity.desktop.Mp4).
#include "ltvideo.h"

#include <jni.h>

namespace { thread_local std::string lastError; }

extern "C" {

JNIEXPORT jlong JNICALL Java_com_magnity_desktop_Mp4_nativeOpen(JNIEnv* env, jobject, jbyteArray path, jint w, jint h) {
    std::string p(size_t(env->GetArrayLength(path)), '\0');
    env->GetByteArrayRegion(path, 0, jsize(p.size()), reinterpret_cast<jbyte*>(&p[0]));
    return reinterpret_cast<jlong>(ltvideo::Writer::open(p, w, h, lastError).release());
}

JNIEXPORT jstring JNICALL Java_com_magnity_desktop_Mp4_nativeLastError(JNIEnv* env, jobject) {
    return env->NewStringUTF(lastError.c_str());
}

/** [rgb]: w × h, as nativeOpen was told (the caller checks). */
JNIEXPORT jboolean JNICALL Java_com_magnity_desktop_Mp4_nativeAdd(JNIEnv* env, jobject, jlong v, jintArray rgb, jlong ms) {
    jint* p = env->GetIntArrayElements(rgb, nullptr);
    if (!p) return JNI_FALSE;
    const bool ok = reinterpret_cast<ltvideo::Writer*>(v)->add(reinterpret_cast<const uint32_t*>(p), ms);
    env->ReleaseIntArrayElements(rgb, p, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_magnity_desktop_Mp4_nativeClose(JNIEnv*, jobject, jlong v) {
    std::unique_ptr<ltvideo::Writer> w(reinterpret_cast<ltvideo::Writer*>(v));
    return w->close() ? JNI_TRUE : JNI_FALSE;
}

}
