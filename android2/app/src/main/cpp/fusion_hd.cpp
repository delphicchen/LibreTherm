// JNI for fusion_hd.h (pipeline/FusionHd.kt).
#include <jni.h>

#include <functional>

#include "fusion_hd.h"
#include "fusion_pool.h"

namespace {

auto onPool = [](int parts, const std::function<void(int)>& fn) { fusionPool().run(parts, fn); };

/** The arrays of one call, pinned for its few milliseconds and given back in reverse. */
struct Pins {
    JNIEnv* env;
    struct P { jarray a; void* p; jint mode; } all[6];
    int n = 0;
    explicit Pins(JNIEnv* e) : env(e) {}
    ~Pins() { while (n > 0) { n--; if (all[n].p) env->ReleasePrimitiveArrayCritical(all[n].a, all[n].p, all[n].mode); } }
    template <class T> T* get(jarray a, bool write = false) {
        if (!a) return nullptr;
        void* p = env->GetPrimitiveArrayCritical(a, nullptr);
        all[n++] = P{a, p, write ? 0 : JNI_ABORT};
        return static_cast<T*>(p);
    }
};

/** Bytes the caller gave as a direct buffer or as an array; 0 = too small for w × h. */
bool fits(JNIEnv* env, jobject buf, jbyteArray arr, jint w, jint h) {
    const jlong n = buf ? env->GetDirectBufferCapacity(buf) : arr ? env->GetArrayLength(arr) : 0;
    return w > 7 && h > 7 && n >= (jlong)w * h;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_magnity_viewer_pipeline_FusionHd_nativeNew(JNIEnv*, jclass) {
    return reinterpret_cast<jlong>(new fusionhd::Session());
}

extern "C" JNIEXPORT void JNICALL
Java_com_magnity_viewer_pipeline_FusionHd_nativeFree(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<fusionhd::Session*>(handle);
}

/** fusionhd::overlay; the luma as a direct buffer [jbuf] or an array [jarr]. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_FusionHd_nativeOverlay(
        JNIEnv* env, jclass, jlong handle, jobject jbuf, jbyteArray jarr, jint w, jint h, jint rot, jlong id,
        jintArray jpx, jint W, jint H, jboolean lines, jfloat strength, jfloat zoom, jfloat dx, jfloat dy,
        jfloatArray jgate, jint gw, jint gh) {
    auto* s = reinterpret_cast<fusionhd::Session*>(handle);
    if (!s || !fits(env, jbuf, jarr, w, h) || env->GetArrayLength(jpx) < W * H ||
        (jgate && env->GetArrayLength(jgate) < gw * gh)) return JNI_FALSE;
    const auto* direct = jbuf ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(jbuf)) : nullptr;
    std::lock_guard<std::mutex> lk(fusionMutex());
    Pins pins(env);
    const auto* y = direct ? direct : pins.get<const uint8_t>(jarr);
    auto* px = pins.get<int32_t>(jpx, true);
    const auto* gate = pins.get<const float>(jgate);
    if (!y || !px || (jgate && !gate)) return JNI_FALSE;
    fusionhd::overlay(*s, fusionhd::Luma{y, w, h, rot, id}, px, W, H, lines == JNI_TRUE, strength, zoom, dx, dy,
                      gate, gw, gh, FUSION_BANDS, onPool);
    return JNI_TRUE;
}

/** fusionhd::wide into [jout] (the upright frame's size); [jth] null = no thermal picture. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_FusionHd_nativeWide(
        JNIEnv* env, jclass, jlong handle, jobject jbuf, jbyteArray jarr, jint w, jint h, jint rot, jlong id,
        jintArray jth, jint tw, jint th, jbyteArray jcover, jfloat strength, jfloat zoom, jfloat dx, jfloat dy,
        jfloat left, jfloat top, jfloat side, jintArray jout) {
    auto* s = reinterpret_cast<fusionhd::Session*>(handle);
    if (!s || !fits(env, jbuf, jarr, w, h) || env->GetArrayLength(jout) < w * h ||
        (jth && env->GetArrayLength(jth) < tw * th) || (jcover && env->GetArrayLength(jcover) < tw * th)) return JNI_FALSE;
    const auto* direct = jbuf ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(jbuf)) : nullptr;
    std::lock_guard<std::mutex> lk(fusionMutex());
    Pins pins(env);
    const auto* y = direct ? direct : pins.get<const uint8_t>(jarr);
    const auto* t = pins.get<const int32_t>(jth);
    const auto* cover = pins.get<const uint8_t>(jcover);
    auto* out = pins.get<int32_t>(jout, true);
    if (!y || !out || (jth && !t) || (jcover && !cover)) return JNI_FALSE;
    const float win[3] = {left, top, side};
    fusionhd::wide(*s, fusionhd::Luma{y, w, h, rot, id}, t, tw, th, cover, strength, zoom, dx, dy, win, out,
                   FUSION_BANDS, onPool);
    return JNI_TRUE;
}

/** fusionhd::take: a camera frame's planes (direct buffers) → [jy], [juv] (direct, juv may be
 *  null) and the half-size [jhalf], its colour [jhu], [jhv] (null = without). */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_FusionHd_nativeTake(
        JNIEnv* env, jclass, jobject sy, jint ys, jobject su, jobject sv, jint cs, jint cp, jint w, jint h,
        jobject jy, jobject juv, jbyteArray jhalf, jbyteArray jhu, jbyteArray jhv) {
    auto at = [&](jobject b) { return b ? static_cast<uint8_t*>(env->GetDirectBufferAddress(b)) : nullptr; };
    auto cap = [&](jobject b) { return b ? env->GetDirectBufferCapacity(b) : 0; };
    const jlong n = (jlong)w * h, chroma = (jlong)(h / 2 - 1) * cs + (jlong)(w / 2 - 1) * cp + 1;
    if (!at(sy) || !at(jy) || cap(sy) < (jlong)(h - 1) * ys + w || cap(jy) < n ||
        env->GetArrayLength(jhalf) < (w / 2) * (h / 2)) return JNI_FALSE;
    if (juv && (!at(su) || !at(sv) || cap(su) < chroma || cap(sv) < chroma || cap(juv) < n / 2)) return JNI_FALSE;
    if (jhu && (!juv || !jhv || env->GetArrayLength(jhu) < (w / 4) * (h / 4) ||
                env->GetArrayLength(jhv) < (w / 4) * (h / 4))) return JNI_FALSE;
    Pins pins(env);
    auto* half = pins.get<uint8_t>(jhalf, true);
    auto* hu = pins.get<uint8_t>(jhu, true); auto* hv = pins.get<uint8_t>(jhv, true);
    if (!half || (jhu && (!hu || !hv))) return JNI_FALSE;
    fusionhd::take(at(sy), ys, at(su), at(sv), cs, cp, w, h, at(jy), at(juv), half, hu, hv);
    return JNI_TRUE;
}
