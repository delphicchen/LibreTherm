// AC020 commands libircmd020 has but its Java side does not offer (X3Source, issue #99).
// Called on the SDK's own handle, so they take the vendor's own USB path. Signatures from the
// library's header for the MINI2 modules (the X3 is one: its ISP says MINI2384).
#include <dlfcn.h>
#include <jni.h>
#include <cstdint>

namespace {
struct Point { uint16_t x, y; };
struct MaxMin { float hi, lo; Point hiAt, loAt; };
struct VideoOut { int32_t on, format, fps, num; };

template <class F> F sym(const char* name) {
    static void* h = dlopen("libircmd020.so", RTLD_NOW | RTLD_NOLOAD);
    return h ? reinterpret_cast<F>(dlsym(h, name)) : nullptr;
}
}  // namespace

/** Runs [op] with [in], fills [out]; the library's return code (0 = done), -9999 = not there. */
extern "C" JNIEXPORT jint JNICALL
Java_com_magnity_viewer_usb_X3Cmds_run(JNIEnv* env, jobject, jlong handle, jint op, jintArray in, jfloatArray out) {
    constexpr jint missing = -9999;
    void* h = reinterpret_cast<void*>(handle);
    if (!h || env->GetArrayLength(in) < 4 || env->GetArrayLength(out) < 6) return missing;
    jint a[4]; env->GetIntArrayRegion(in, 0, 4, a);
    float o[6] = {};
    // room to spare behind the structs, in case the library's are longer than the header's
    int32_t v[16] = {};
    int rc = missing;
    switch (op) {
        case 0: {   // hottest and coldest of the whole picture, °C, and where
            union { MaxMin m; int32_t pad[16]; } u = {};
            if (auto f = sym<int (*)(void*, MaxMin*)>("basic_frame_temp_info_get")) rc = f(h, &u.m);
            o[0] = u.m.hi; o[1] = u.m.lo; o[2] = u.m.hiAt.x; o[3] = u.m.hiAt.y; o[4] = u.m.loAt.x; o[5] = u.m.loAt.y;
            break;
        }
        case 1: {   // one point, °C
            if (auto f = sym<int (*)(void*, Point, float*)>("basic_point_temp_info_get"))
                rc = f(h, Point{(uint16_t)a[0], (uint16_t)a[1]}, &o[0]);
            break;
        }
        case 2: {   // output: on, format, fps
            if (auto f = sym<int (*)(void*, VideoOut*)>("adv_digital_video_output_get"))
                rc = f(h, reinterpret_cast<VideoOut*>(v));
            for (int i = 0; i < 3; i++) o[i] = (float)v[i];
            break;
        }
        case 3:
            if (auto f = sym<int (*)(void*, VideoOut)>("adv_digital_video_output_set"))
                rc = f(h, VideoOut{a[0], a[1], a[2], 0});
            break;
        case 4:
            if (auto f = sym<int (*)(void*, int*)>("stream_source_mode_get_for_wn2")) rc = f(h, v);
            o[0] = (float)v[0];
            break;
        case 5:
            if (auto f = sym<int (*)(void*, int)>("stream_source_mode_set_for_wn2")) rc = f(h, a[0]);
            break;
        default: break;
    }
    env->SetFloatArrayRegion(out, 0, 6, o);
    return rc;
}
