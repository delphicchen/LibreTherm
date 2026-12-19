// Wide search's per-pixel loop (Fusion.composeWide, pipeline/Fusion.kt) in native code: the
// grayscale visible base, bilinear from the luma frame, with the thermal inset blended in.
// Kotlin builds the per-column and per-row tables and draws the outline; this does the 300k+
// pixels on 4 threads of its own, with the same float arithmetic as the Kotlin loop:
// this file is built with -ffp-contract=off (CMakeLists.txt), as ART never fuses a multiply
// and an add, so the output is the Kotlin loop's bit for bit. Fusion.kt checks that on the
// first frame and keeps to Kotlin if it is not.
#include <jni.h>

#include <cstdint>
#include <mutex>

#include "row_pool.h"

namespace {

constexpr int BANDS = 4;
std::mutex g_mu;    // the render and the present thread both compose wide frames

RowPool& pool() {
    static RowPool* p = new RowPool(BANDS - 1);   // lives for the process, as frame_interp's
    return *p;
}

/** Kotlin's Float.toInt() for the values here (0 .. 255.5, never NaN): truncation. */
inline int toInt(float v) { return (int)v; }

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_magnity_viewer_pipeline_FusionNative_nativeWideRows(
        JNIEnv* env, jclass, jintArray jthermal, jint tw, jbyteArray jluma, jintArray jout,
        jint uw, jint uh, jintArray jcol0, jintArray jcol1, jfloatArray jcolF, jintArray jtCol,
        jintArray jrowR0, jintArray jrowR1, jfloatArray jrowFy, jintArray jrowT, jfloat s,
        jbyteArray jalpha) {
    if (env->GetArrayLength(jout) < uw * uh || env->GetArrayLength(jcol0) < uw ||
        env->GetArrayLength(jrowR0) < uh) return JNI_FALSE;
    auto crit = [env](jarray a) { return a ? env->GetPrimitiveArrayCritical(a, nullptr) : nullptr; };
    auto* thermal = static_cast<const int32_t*>(crit(jthermal));
    auto* luma = static_cast<const uint8_t*>(crit(jluma));
    auto* out = static_cast<int32_t*>(crit(jout));
    auto* col0 = static_cast<const int32_t*>(crit(jcol0));
    auto* col1 = static_cast<const int32_t*>(crit(jcol1));
    auto* colF = static_cast<const float*>(crit(jcolF));
    auto* tCol = static_cast<const int32_t*>(crit(jtCol));
    auto* rowR0 = static_cast<const int32_t*>(crit(jrowR0));
    auto* rowR1 = static_cast<const int32_t*>(crit(jrowR1));
    auto* rowFy = static_cast<const float*>(crit(jrowFy));
    auto* rowT = static_cast<const int32_t*>(crit(jrowT));
    auto* alpha = static_cast<const uint8_t*>(crit(jalpha));
    const bool ok = thermal && luma && out && col0 && col1 && colF && tCol && rowR0 && rowR1 &&
                    rowFy && rowT && (alpha || !jalpha);
    if (ok) {
        // one output row: Fusion.composeWide's inner loop, operation for operation
        auto rows = [&](int y0, int y1) {
            for (int y = y0; y < y1; y++) {
                const int r0 = rowR0[y], r1 = rowR1[y], trow = rowT[y];
                const float fy = rowFy[y];
                int32_t* o = out + (size_t)y * uw;
                for (int x = 0; x < uw; x++) {
                    const int c0 = col0[x], c1 = col1[x];
                    const float fx = colF[x];
                    const float top = (float)luma[r0 + c0] * (1.f - fx) + (float)luma[r0 + c1] * fx;
                    const float bot = (float)luma[r1 + c0] * (1.f - fx) + (float)luma[r1 + c1] * fx;
                    const int g = toInt(top + (bot - top) * fy + 0.5f);
                    const int txi = trow >= 0 ? tCol[x] : -1;
                    if (txi < 0) {
                        o[x] = (int32_t)(0xFF000000u | (uint32_t)g << 16 | (uint32_t)g << 8 | (uint32_t)g);
                    } else {
                        const uint32_t c = (uint32_t)thermal[trow + txi];
                        const float sa = alpha ? s * (float)alpha[trow + txi] * (1.f / 255.f) : s;
                        const int r2 = toInt((1.f - sa) * (float)g + sa * (float)((c >> 16) & 0xFF));
                        const int g2 = toInt((1.f - sa) * (float)g + sa * (float)((c >> 8) & 0xFF));
                        const int b2 = toInt((1.f - sa) * (float)g + sa * (float)(c & 0xFF));
                        o[x] = (int32_t)(0xFF000000u | (uint32_t)r2 << 16 | (uint32_t)g2 << 8 | (uint32_t)b2);
                    }
                }
            }
        };
        std::lock_guard<std::mutex> lk(g_mu);
        pool().run(BANDS, [&](int i) { rows(uh * i / BANDS, uh * (i + 1) / BANDS); });
    }
    // release in reverse order; only [out] was written
    auto rel = [env](jarray a, void* p, jint mode) { if (a && p) env->ReleasePrimitiveArrayCritical(a, p, mode); };
    rel(jalpha, (void*)alpha, JNI_ABORT); rel(jrowT, (void*)rowT, JNI_ABORT);
    rel(jrowFy, (void*)rowFy, JNI_ABORT); rel(jrowR1, (void*)rowR1, JNI_ABORT);
    rel(jrowR0, (void*)rowR0, JNI_ABORT); rel(jtCol, (void*)tCol, JNI_ABORT);
    rel(jcolF, (void*)colF, JNI_ABORT); rel(jcol1, (void*)col1, JNI_ABORT);
    rel(jcol0, (void*)col0, JNI_ABORT); rel(jout, (void*)out, 0);
    rel(jluma, (void*)luma, JNI_ABORT); rel(jthermal, (void*)thermal, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}
