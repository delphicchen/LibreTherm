// ov_net.h: Thermal SR through OpenVINO (Intel GPUs and NPUs), beside ncnn (ltsr_jni.cpp).
// OpenVINO's C API, opened at run time from the folder the package carries (OpenVino.kt) — no
// link to it, so without the folder, or without an Intel device, the app is as before.
// The few declarations used are written out here (openvino/c/*.h, 2026.5).
#pragma once
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
#ifdef _WIN32
#include <windows.h>
#else
#include <dlfcn.h>
#endif

namespace ov_net {

struct Shape { int64_t rank; int64_t* dims; };
struct Devices { char** devices; size_t size; };
enum { OV_F32 = 4, OV_U8 = 16 };     // ov_element_type_e

struct Api {
    int (*core_create)(void**) = nullptr;
    int (*get_devices)(const void*, Devices*) = nullptr;
    void (*devices_free)(Devices*) = nullptr;
    int (*get_property)(const void*, const char*, const char*, char**) = nullptr;
    int (*read_model)(const void*, const char*, size_t, const void*, void**) = nullptr;
    int (*compile)(const void*, const void*, const char*, size_t, void**, ...) = nullptr;
    int (*tensor_from)(int, Shape, void*, void**) = nullptr;
    int (*tensor_data)(const void*, void**) = nullptr;
    int (*create_request)(const void*, void**) = nullptr;
    int (*get_input)(const void*, void**) = nullptr;
    int (*get_output)(const void*, void**) = nullptr;
    int (*infer)(void*) = nullptr;
    void (*free_str)(const char*) = nullptr;
    const char* (*last_error)() = nullptr;
    void (*model_free)(void*) = nullptr;
    void (*compiled_free)(void*) = nullptr;
    void (*request_free)(void*) = nullptr;
    void (*tensor_free)(void*) = nullptr;
    void* core = nullptr;
};

inline Api& api() { static Api a; return a; }

/** Opens the libraries [files] (full paths, in dependency order, the C API last), then the
 *  core. Empty when done, else why not. */
inline std::string open(const std::vector<std::string>& files) {
    static std::mutex mu; std::lock_guard lk(mu);
    Api& a = api();
    if (a.core) return "";
#ifdef _WIN32
    HMODULE lib = nullptr;
    for (auto& f : files) {
        std::wstring w(MultiByteToWideChar(CP_UTF8, 0, f.c_str(), -1, nullptr, 0), L'\0');
        MultiByteToWideChar(CP_UTF8, 0, f.c_str(), -1, &w[0], (int)w.size());
        lib = LoadLibraryExW(w.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
        if (!lib) return f + ": error " + std::to_string(GetLastError());
    }
    auto sym = [&](const char* n) { return reinterpret_cast<void*>(GetProcAddress(lib, n)); };
#else
    void* lib = nullptr;
    for (auto& f : files) {
        lib = dlopen(f.c_str(), RTLD_NOW | RTLD_GLOBAL);
        if (!lib) return dlerror();
    }
    auto sym = [&](const char* n) { return dlsym(lib, n); };
#endif
    if (!lib) return "no library";
    std::string missing;
    auto get = [&](auto& fn, const char* n) {
        fn = reinterpret_cast<std::remove_reference_t<decltype(fn)>>(sym(n));
        if (!fn) missing = n;
    };
    get(a.core_create, "ov_core_create"); get(a.get_devices, "ov_core_get_available_devices");
    get(a.devices_free, "ov_available_devices_free"); get(a.get_property, "ov_core_get_property");
    get(a.read_model, "ov_core_read_model_from_memory_buffer"); get(a.compile, "ov_core_compile_model");
    get(a.tensor_from, "ov_tensor_create_from_host_ptr"); get(a.tensor_data, "ov_tensor_data");
    get(a.create_request, "ov_compiled_model_create_infer_request");
    get(a.get_input, "ov_infer_request_get_input_tensor"); get(a.get_output, "ov_infer_request_get_output_tensor");
    get(a.infer, "ov_infer_request_infer"); get(a.free_str, "ov_free"); get(a.last_error, "ov_get_last_err_msg");
    get(a.model_free, "ov_model_free"); get(a.compiled_free, "ov_compiled_model_free");
    get(a.request_free, "ov_infer_request_free"); get(a.tensor_free, "ov_tensor_free");
    if (!missing.empty()) return "no " + missing;
    void* core = nullptr;
    if (a.core_create(&core) != 0) return std::string("OpenVINO: ") + a.last_error();
    a.core = core;
    return "";
}

/** The Intel GPUs and NPUs: "id\tname" each. */
inline std::vector<std::string> devices() {
    std::vector<std::string> r;
    Api& a = api();
    Devices d{nullptr, 0};
    if (!a.core || a.get_devices(a.core, &d) != 0) return r;
    for (size_t i = 0; i < d.size; i++) {
        const std::string id = d.devices[i];
        if (id.rfind("GPU", 0) != 0 && id.rfind("NPU", 0) != 0) continue;
        char* name = nullptr;
        const bool ok = a.get_property(a.core, id.c_str(), "FULL_DEVICE_NAME", &name) == 0 && name;
        r.push_back(id + "\t" + (ok ? name : id.c_str()));
        if (name) a.free_str(name);
    }
    a.devices_free(&d);
    return r;
}

/** One model for one picture size on one device. */
struct Net {
    std::vector<char> weights;      // the graph's constants point into it
    void *wt = nullptr, *model = nullptr, *compiled = nullptr, *req = nullptr, *in = nullptr, *out = nullptr;
    float* input = nullptr;         // channels × h × w
    float* output = nullptr;        // 4h × 4w

    ~Net() {
        Api& a = api();
        if (in) a.tensor_free(in);
        if (out) a.tensor_free(out);
        if (req) a.request_free(req);
        if (compiled) a.compiled_free(compiled);
        if (model) a.model_free(model);
        if (wt) a.tensor_free(wt);
    }

    /** Empty when ready. [cache]: where the device keeps its compiled kernels. */
    std::string init(const std::string& xml, const std::string& dev, const std::string& cache) {
        Api& a = api();
        auto err = [&](const char* what) { return std::string("OpenVINO ") + what + ": " + a.last_error(); };
        if (!a.core) return "OpenVINO is not loaded";
        int64_t n = (int64_t)weights.size();
        if (a.tensor_from(OV_U8, Shape{1, &n}, weights.data(), &wt) != 0) return err("weights");
        if (a.read_model(a.core, xml.c_str(), xml.size(), wt, &model) != 0) return err("model");
        // the NPU: the driver's own compiler (OpenVINO's, 100 MB, is not in the package)
        const int rc = dev.rfind("NPU", 0) == 0
            ? a.compile(a.core, model, dev.c_str(), 6, &compiled, "PERFORMANCE_HINT", "LATENCY",
                        "CACHE_DIR", cache.c_str(), "NPU_COMPILER_TYPE", "DRIVER")
            : a.compile(a.core, model, dev.c_str(), 4, &compiled, "PERFORMANCE_HINT", "LATENCY",
                        "CACHE_DIR", cache.c_str());
        if (rc != 0) return err("compile");
        void *pi = nullptr, *po = nullptr;
        if (a.create_request(compiled, &req) != 0 || a.get_input(req, &in) != 0 || a.get_output(req, &out) != 0 ||
            a.tensor_data(in, &pi) != 0 || a.tensor_data(out, &po) != 0) return err("request");
        input = static_cast<float*>(pi); output = static_cast<float*>(po);
        return "";
    }

    bool run() { return api().infer(req) == 0; }
};

}  // namespace ov_net
