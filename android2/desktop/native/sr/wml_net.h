// wml_net.h: Thermal SR through Windows ML (AMD's Ryzen AI NPUs, NVIDIA's RTX GPUs), beside ncnn
// and OpenVINO (ltsr_jni.cpp). ONNX Runtime from the folder the package carries (WinMl.kt) runs
// the network; the maker's engine ("execution provider") is Windows' own download, found through
// Windows ML's catalogue. Everything is opened at run time, so without the folder the app is as
// before. A library given alone (no catalogue) offers ONNX Runtime's CPU: only for tests.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>
#ifdef _WIN32
#include <windows.h>
#else
#include <dlfcn.h>
#endif
#include "third_party/winml/include/onnxruntime_c_api.h"

namespace wml {

#ifdef _WIN32
inline std::wstring path(const std::string& s) {
    std::wstring w(std::max(1, MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, nullptr, 0)), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, &w[0], (int)w.size());
    w.resize(w.size() - 1);
    return w;
}
// WinMLEpCatalog.h (Microsoft.Windows.AI.MachineLearning 2.1), the part used
struct EpInfo {
    const char *name, *version, *packageFamilyName, *libraryPath, *packageRootPath;
    int readyState, certification;      // ready, not ready, not present; unknown, certified, not
};
typedef BOOL(CALLBACK* EnumFn)(void*, const EpInfo*, void*);
struct Catalog {
    HRESULT(WINAPI* create)(void**) = nullptr;
    HRESULT(WINAPI* each)(void*, EnumFn, void*) = nullptr;
    HRESULT(WINAPI* find)(void*, const char*, const char*, void**) = nullptr;
    HRESULT(WINAPI* ensure)(void*) = nullptr;
    HRESULT(WINAPI* pathSize)(void*, size_t*) = nullptr;
    HRESULT(WINAPI* libPath)(void*, size_t, char*, size_t*) = nullptr;
    void* h = nullptr;
};
#else
inline std::string path(const std::string& s) { return s; }
#endif

struct Rt {
    const OrtApi* o = nullptr;
    OrtEnv* env = nullptr;
    std::vector<std::string> ready;     // the engines registered
    bool cuda = false;
    std::string version;
#ifdef _WIN32
    Catalog cat;
#endif
};
inline Rt& rt() { static Rt r; return r; }
inline const char* const CPU_EP = "CPUExecutionProvider";
inline const char* const VITIS_EP = "VitisAIExecutionProvider";
inline const char* const CUDA_EP = "CUDAExecutionProvider";   // Linux: Cuda.kt's download

#ifdef _WIN32
/** The engine library [dll] by way of a directory junction in the user's own folders: AMD's
 *  compiler opens its own library by the short (8.3) path, which Windows cuts off after
 *  "WindowsApps\\" for a user who may not list that folder, and then ends the process
 *  (github.com/amd/RyzenAI-SW/issues/413). A junction needs no rights. [dll] itself when it
 *  can't be made. */
inline std::wstring viaJunction(const std::wstring& dll, const std::string& name) {
    const size_t cut = dll.find_last_of(L"\\/");
    wchar_t base[MAX_PATH];
    const DWORD bn = GetEnvironmentVariableW(L"LOCALAPPDATA", base, MAX_PATH);
    if (cut == std::wstring::npos || bn == 0 || bn >= MAX_PATH) return dll;
    const std::wstring target = dll.substr(0, cut);
    std::wstring link = base;
    for (const std::wstring& part : {std::wstring(L"\\LibreTherm"), std::wstring(L"\\winml"), L"\\ep-" + path(name)}) {
        link += part;
        CreateDirectoryW(link.c_str(), nullptr);        // there already: as good
    }
    // REPARSE_DATA_BUFFER for a mount point: header, four offsets and lengths, the two names
    const std::wstring sub = L"\\??\\" + target;
    const size_t names = (sub.size() + 1 + target.size() + 1) * sizeof(wchar_t);
    std::vector<unsigned char> b(16 + names, 0);
    auto u16 = [&](size_t at, size_t v) { b[at] = (unsigned char)v; b[at + 1] = (unsigned char)(v >> 8); };
    u16(0, 0x0003); u16(2, 0xA000);                     // IO_REPARSE_TAG_MOUNT_POINT
    u16(4, 8 + names);
    u16(8, 0); u16(10, sub.size() * 2);
    u16(12, (sub.size() + 1) * 2); u16(14, target.size() * 2);
    memcpy(&b[16], sub.c_str(), sub.size() * 2);
    memcpy(&b[16 + (sub.size() + 1) * 2], target.c_str(), target.size() * 2);
    // set anew each time: an update of the engine comes in another folder
    HANDLE f = CreateFileW(link.c_str(), GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING,
                           FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_BACKUP_SEMANTICS, nullptr);
    DWORD err = 0, got = 0;
    if (f == INVALID_HANDLE_VALUE) err = GetLastError();
    else {
        if (!DeviceIoControl(f, 0x000900A4 /* FSCTL_SET_REPARSE_POINT */, b.data(), (DWORD)b.size(), nullptr, 0, &got, nullptr)) err = GetLastError();
        CloseHandle(f);
    }
    const std::wstring there = link + dll.substr(cut);
    if (!err && GetFileAttributesW(there.c_str()) == INVALID_FILE_ATTRIBUTES) err = GetLastError();
    fprintf(stderr, "LOG\tengine folder link: %s (%lu)\n", err ? "not made" : "ok", (unsigned long)err);
    fflush(stderr);
    return err ? dll : there;
}
#endif

/** A status' message (freed), empty when it is none. */
inline std::string msg(OrtStatus* s) {
    if (!s) return "";
    std::string m = rt().o->GetErrorMessage(s);
    rt().o->ReleaseStatus(s);
    return m.empty() ? "unknown error" : m;
}

/** Opens [ort] (ONNX Runtime) and [catalog] (Linux: the folder of NVIDIA's libraries; may be empty: tests). Empty when done, else why not. */
inline std::string open(const std::string& ort, const std::string& catalog) {
    static std::mutex mu; std::lock_guard lk(mu);
    Rt& r = rt();
    if (r.env) return "";
#ifdef _WIN32
    HMODULE lib = LoadLibraryExW(path(ort).c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
    if (!lib) return "onnxruntime.dll: error " + std::to_string(GetLastError());
    auto base = reinterpret_cast<const OrtApiBase*(ORT_API_CALL*)()>(reinterpret_cast<void*>(GetProcAddress(lib, "OrtGetApiBase")));
#else
    // NVIDIA's first, by path: ONNX Runtime's CUDA part then finds them loaded
    if (!catalog.empty()) {
        for (const char* n : {"libcudart.so.13", "libcublasLt.so.13", "libcublas.so.13", "libcurand.so.10", "libcudnn.so.9"})
            if (!dlopen((catalog + "/" + n).c_str(), RTLD_NOW | RTLD_GLOBAL)) return dlerror();
        r.cuda = true;
    }
    void* lib = dlopen(ort.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!lib) return dlerror();
    auto base = reinterpret_cast<const OrtApiBase* (*)()>(dlsym(lib, "OrtGetApiBase"));
#endif
    if (!base) return "no OrtGetApiBase";
    // an older run time has the same table, shorter: 22 has all that is called here
    const OrtApi* o = nullptr;
    for (uint32_t v = ORT_API_VERSION; v >= 22 && !o; v--) o = base()->GetApi(v);
    if (!o) return std::string("ONNX Runtime ") + base()->GetVersionString() + " is too old";
    r.o = o;
    r.version = base()->GetVersionString();
#ifdef _WIN32
    if (!catalog.empty()) {
        if (HMODULE com = LoadLibraryW(L"combase.dll"))
            if (auto init = reinterpret_cast<HRESULT(WINAPI*)(int)>(reinterpret_cast<void*>(GetProcAddress(com, "RoInitialize"))))
                init(1);                // multi-threaded; "already" is as good
        HMODULE c = LoadLibraryExW(path(catalog).c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
        if (!c) return "Windows ML: error " + std::to_string(GetLastError());
        bool all = true;
        auto get = [&](auto& fn, const char* n) {
            fn = reinterpret_cast<std::remove_reference_t<decltype(fn)>>(reinterpret_cast<void*>(GetProcAddress(c, n)));
            all = all && fn;
        };
        Catalog& k = r.cat;
        get(k.create, "WinMLEpCatalogCreate"); get(k.each, "WinMLEpCatalogEnumProviders");
        get(k.find, "WinMLEpCatalogFindProvider"); get(k.ensure, "WinMLEpEnsureReady");
        get(k.pathSize, "WinMLEpGetLibraryPathSize"); get(k.libPath, "WinMLEpGetLibraryPath");
        if (!all) return "Windows ML: a function is missing";
        const HRESULT hr = k.create(&k.h);
        if (FAILED(hr) || !k.h) { char b[64]; snprintf(b, sizeof b, "Windows ML's catalogue: 0x%08lx", (unsigned long)hr); return b; }
    }
#endif
    OrtEnv* env = nullptr;
    const std::string e = msg(o->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "LibreTherm", &env));
    if (!e.empty()) return e;
    msg(o->DisableTelemetryEvents(env));
    r.env = env;
    return "";
}

/** The engines Windows has for this computer, "name\tversion\tstate" each (state 0: ready,
 *  1: installed, 2: to be downloaded). */
inline std::vector<std::string> engines() {
    std::vector<std::string> v;
#ifdef _WIN32
    Catalog& k = rt().cat;
    if (k.h) {
        k.each(k.h, [](void*, const EpInfo* i, void* ctx) -> BOOL {
            if (i && i->name && i->certification == 1)
                static_cast<std::vector<std::string>*>(ctx)->push_back(
                    std::string(i->name) + "\t" + (i->version ? i->version : "") + "\t" + std::to_string(i->readyState));
            return TRUE;
        }, &v);
        return v;
    }
#endif
    if (rt().cuda) v.push_back(std::string(CUDA_EP) + "\t" + rt().version + "\t0");
    else if (rt().env) v.push_back(std::string(CPU_EP) + "\t" + "test\t0");
    return v;
}

/** Makes engine [name] usable here — Windows downloads it first when it isn't installed. Empty
 *  when done, else why not. */
inline std::string ready(const std::string& name) {
    static std::mutex mu; std::lock_guard lk(mu);
    Rt& r = rt();
    if (!r.env) return "Windows ML is not loaded";
    if (std::find(r.ready.begin(), r.ready.end(), name) != r.ready.end()) return "";
#ifdef _WIN32
    Catalog& k = r.cat;
    if (k.h) {
        auto hex = [](const char* what, HRESULT hr) {
            char b[96]; snprintf(b, sizeof b, "%s: 0x%08lx", what, (unsigned long)hr); return std::string(b); };
        void* ep = nullptr;
        HRESULT hr = k.find(k.h, name.c_str(), nullptr, &ep);
        if (FAILED(hr) || !ep) return hex("not offered by Windows", hr);
        hr = k.ensure(ep);
        if (FAILED(hr)) return hex("could not be installed", hr);
        size_t n = 0;
        hr = k.pathSize(ep, &n);
        if (FAILED(hr) || n == 0) return hex("no library", hr);
        std::string p(n, '\0');
        hr = k.libPath(ep, n, &p[0], nullptr);
        if (FAILED(hr)) return hex("no library", hr);
        std::wstring dll = path(p.c_str());
        if (name == VITIS_EP) dll = viaJunction(dll, name);
        const std::string e = msg(r.o->RegisterExecutionProviderLibrary(r.env, name.c_str(), dll.c_str()));
        if (!e.empty()) return e;
    } else
#endif
    if (name != CPU_EP && !(r.cuda && name == CUDA_EP)) return "no such engine";
    r.ready.push_back(name);
    return "";
}

/** Engine [name]'s devices here, "npu" / "gpu" / "cpu" each. */
inline std::vector<const OrtEpDevice*> devices(const std::string& name) {
    std::vector<const OrtEpDevice*> v;
    const OrtEpDevice* const* d = nullptr; size_t n = 0;
    Rt& r = rt();
    if (!r.env || !msg(r.o->GetEpDevices(r.env, &d, &n)).empty()) return v;
    for (size_t i = 0; i < n; i++) if (name == r.o->EpDevice_EpName(d[i])) v.push_back(d[i]);
    return v;
}
inline const char* type(const OrtEpDevice* d) {
    switch (rt().o->HardwareDevice_Type(rt().o->EpDevice_Device(d))) {
    case OrtHardwareDeviceType_NPU: return "npu";
    case OrtHardwareDeviceType_GPU: return "gpu";
    default: return "cpu";
    }
}

/** One model for one picture size on one device: the network up to its 16 channels; what
 *  follows (add the first input plane, shuffle to ×4, clamp) is done here, so that no engine
 *  has to know those steps. */
struct Net {
    OrtSession* s = nullptr;
    OrtMemoryInfo* mem = nullptr;
    OrtValue *vi = nullptr, *vo = nullptr;
    int w = 0, h = 0;
    std::vector<float> input, res, output;   // channels × h × w, 16 × h × w, 4h × 4w
    std::vector<int16_t> qin, qres;          // the same two for a quantised model (xq, yq)
    float inScale = 0, outScale = 0;         // its steps; 0: a float model (x, y)
    std::string error;

    ~Net() {
        const OrtApi* o = rt().o;
        if (vi) o->ReleaseValue(vi);
        if (vo) o->ReleaseValue(vo);
        if (mem) o->ReleaseMemoryInfo(mem);
        if (s) o->ReleaseSession(s);
    }

    /** [model]: the .onnx, [compiled]: where the engine's compiled form of it is kept (made when
     *  missing), [dev]: npu / gpu / cpu. Empty when ready. */
    std::string init(const std::string& model, const std::string& compiled, const std::string& ep, const std::string& dev,
                     int ch, int ww, int hh, float sx, float sy, bool whole, bool mayCompile) {
        const OrtApi* o = rt().o;
        w = ww; h = hh; inScale = sx; outScale = sy;
        std::string e = ready(ep);
        if (!e.empty()) return ep + ": " + e;
        struct Opt { OrtSessionOptions* p = nullptr; ~Opt() { if (p) rt().o->ReleaseSessionOptions(p); } } so;
        if (!(e = msg(o->CreateSessionOptions(&so.p))).empty()) return e;
        if (ep == CUDA_EP) {
            msg(o->AddSessionConfigEntry(so.p, "session.disable_cpu_ep_fallback", "1"));
            OrtCUDAProviderOptionsV2* c = nullptr;
            if (!(e = msg(o->CreateCUDAProviderOptions(&c))).empty()) return e;
            e = msg(o->SessionOptionsAppendExecutionProvider_CUDA_V2(so.p, c));
            o->ReleaseCUDAProviderOptions(c);
            if (!e.empty()) return e;
        } else if (ep != CPU_EP) {
            const OrtEpDevice* use = nullptr;
            for (auto* d : devices(ep)) if (!use && dev == type(d)) use = d;
            if (!use) return ep + " has no " + dev + " here";
            // all of it on the device or not at all: a part left to the CPU would pass for the NPU
            // ([whole] false: the caller looks into the compiled form itself)
            if (whole) msg(o->AddSessionConfigEntry(so.p, "session.disable_cpu_ep_fallback", "1"));
            if (!(e = msg(o->SessionOptionsAppendExecutionProvider_V2(so.p, rt().env, &use, 1, nullptr, nullptr, 0))).empty()) return e;
            if (!exists(compiled) && (mayCompile || ep != VITIS_EP)) e = compile(so.p, model, compiled);
        }
        if (exists(compiled)) {
            e = msg(o->CreateSession(rt().env, path(compiled).c_str(), so.p, &s));
            if (!e.empty()) {                                      // from another version of the engine
                s = nullptr; erase(compiled);
                if (ep == VITIS_EP && mayCompile && (e = compile(so.p, model, compiled)).empty() &&
                    !(e = msg(o->CreateSession(rt().env, path(compiled).c_str(), so.p, &s))).empty()) s = nullptr;
            }
        }
        // AMD's compiler takes minutes: never by the way, and what it refused is not tried again
        if (!s && ep == VITIS_EP) return e.empty() ? "to be set up again" : e;
        if (!s && !(e = msg(o->CreateSession(rt().env, path(model).c_str(), so.p, &s))).empty()) { s = nullptr; return e; }
        input.assign((size_t)ch * w * h, 0.f); res.assign((size_t)16 * w * h, 0.f); output.assign((size_t)16 * w * h, 0.f);
        const int64_t si[4] = {1, ch, h, w}, sr[4] = {1, 16, h, w};
        if (!(e = msg(o->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &mem))).empty()) return e;
        if (inScale > 0) {
            qin.assign(input.size(), 0); qres.assign(res.size(), 0);
            if (!(e = msg(o->CreateTensorWithDataAsOrtValue(mem, qin.data(), qin.size() * 2, si, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT16, &vi))).empty()) return e;
            return msg(o->CreateTensorWithDataAsOrtValue(mem, qres.data(), qres.size() * 2, sr, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT16, &vo));
        }
        if (!(e = msg(o->CreateTensorWithDataAsOrtValue(mem, input.data(), input.size() * 4, si, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &vi))).empty()) return e;
        return msg(o->CreateTensorWithDataAsOrtValue(mem, res.data(), res.size() * 4, sr, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &vo));
    }

    bool run() {
        const bool q = inScale > 0;
        const char *in = q ? "xq" : "x", *out = q ? "yq" : "y";
        if (q) for (size_t i = 0; i < qin.size(); i++)
            qin[i] = (int16_t)std::lrintf(std::min(32767.f, std::max(-32768.f, input[i] / inScale)));
        error = msg(rt().o->Run(s, nullptr, &in, &vi, 1, &out, 1, &vo));
        if (!error.empty()) return false;
        if (q) for (size_t i = 0; i < res.size(); i++) res[i] = qres[i] * outScale;
        const size_t n = (size_t)w * h;
        for (int y = 0; y < h; y++) for (int a = 0; a < 4; a++) {
            float* d = output.data() + (size_t)(y * 4 + a) * w * 4;
            const float* base = input.data() + (size_t)y * w;
            const float *r0 = res.data() + (size_t)(a * 4) * n + (size_t)y * w, *r1 = r0 + n, *r2 = r1 + n, *r3 = r2 + n;
            for (int x = 0; x < w; x++, d += 4) {
                const float b = base[x];
                d[0] = std::min(1.f, std::max(0.f, b + r0[x])); d[1] = std::min(1.f, std::max(0.f, b + r1[x]));
                d[2] = std::min(1.f, std::max(0.f, b + r2[x])); d[3] = std::min(1.f, std::max(0.f, b + r3[x]));
            }
        }
        return true;
    }

private:
#ifdef _WIN32
    static bool exists(const std::string& p) { return !p.empty() && GetFileAttributesW(path(p).c_str()) != INVALID_FILE_ATTRIBUTES; }
    static void erase(const std::string& p) { DeleteFileW(path(p).c_str()); }
#else
    static bool exists(const std::string& p) { if (p.empty()) return false; FILE* f = fopen(p.c_str(), "rb"); if (f) fclose(f); return f; }
    static void erase(const std::string& p) { remove(p.c_str()); }
#endif
    /** The engine's compiled form into [to]: a later start loads it in place of compiling again.
     *  An engine without one leaves no file, and the model itself is used. Empty when done. */
    static std::string compile(OrtSessionOptions* so, const std::string& model, const std::string& to) {
        const OrtCompileApi* c = rt().o->GetCompileApi();
        OrtModelCompilationOptions* m = nullptr;
        std::string e;
        if (!c) return "no compile API";
        if (!(e = msg(c->CreateModelCompilationOptionsFromSessionOptions(rt().env, so, &m))).empty()) return e;
        (e = msg(c->ModelCompilationOptions_SetInputModelPath(m, path(model).c_str()))).empty() &&
            (e = msg(c->ModelCompilationOptions_SetOutputModelPath(m, path(to).c_str()))).empty() &&
            (e = msg(c->ModelCompilationOptions_SetEpContextEmbedMode(m, true))).empty() &&
            (e = msg(c->ModelCompilationOptions_SetFlags(m, OrtCompileApiFlags_ERROR_IF_NO_NODES_COMPILED))).empty() &&
            (e = msg(c->CompileModel(rt().env, m))).empty();
        c->ReleaseModelCompilationOptions(m);
        if (!e.empty()) erase(to);
        return e;
    }
};

}  // namespace wml
