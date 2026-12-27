// uvcraw on Windows: a Media Foundation source reader on the camera's own (native) media
// type, converters off, so the bytes are the camera's (uvcraw.h). The stock UVC driver
// serves the thermal modules: nothing to install. The reader is asynchronous: a camera that
// sends nothing ends a read by its timeout, and can be closed (issue #99).
#include "uvcraw.h"

#include <windows.h>
#include <mfapi.h>
#include <mferror.h>
#include <mfidl.h>
#include <mfreadwrite.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <map>
#include <mutex>

namespace {

/** COM on every thread that calls in (JNI calls come from several), never undone: the
 *  multithreaded apartment must outlive objects shared between those threads. */
void comThread() {
    thread_local bool done = false;
    if (!done) { CoInitializeEx(nullptr, COINIT_MULTITHREADED); done = true; }
}

std::once_flag mfOnce;
bool mfOk = false;
bool mfStart() {
    comThread();
    std::call_once(mfOnce, [] { mfOk = SUCCEEDED(MFStartup(MF_VERSION, MFSTARTUP_FULL)); });
    return mfOk;
}

template <class T> void release(T*& p) { if (p) { p->Release(); p = nullptr; } }

std::string narrow(const wchar_t* w) {
    int n = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
    if (n <= 1) return {};
    std::string s(size_t(n - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, w, -1, &s[0], n, nullptr, nullptr);
    return s;
}

std::wstring widen(const std::string& s) {
    int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, nullptr, 0);
    if (n <= 1) return {};
    std::wstring w(size_t(n - 1), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, &w[0], n);
    return w;
}

/** MF's video subtypes are FOURCC GUIDs (Data1); YUY2 is V4L2's YUYV. */
uint32_t fourccOf(const GUID& sub) {
    uint32_t f = sub.Data1;
    return f == uvc_fourcc("YUY2") ? uvc_fourcc("YUYV") : f;
}

void frameSize(IMFMediaType* t, int& w, int& h) {
    UINT64 v = 0;
    t->GetUINT64(MF_MT_FRAME_SIZE, &v);
    w = int(v >> 32); h = int(v & 0xffffffffu);
}

/** "ReadSample 0xC00D3EA2 (unplugged or reset)": the code is what a report needs. */
std::string hrText(const char* what, HRESULT hr) {
    const char* say = "";
    switch (hr) {
    case MF_E_VIDEO_RECORDING_DEVICE_INVALIDATED: say = " (unplugged or reset)"; break;
    case MF_E_VIDEO_RECORDING_DEVICE_PREEMPTED:   say = " (another program took it)"; break;
    case MF_E_HW_MFT_FAILED_START_STREAMING:      say = " (it could not start streaming)"; break;
    case MF_E_SHUTDOWN:                           say = " (already shut down)"; break;
    case E_ACCESSDENIED:                          say = " (access denied: see Windows' camera privacy settings)"; break;
    case HRESULT_FROM_WIN32(ERROR_BUSY):
    case HRESULT_FROM_WIN32(ERROR_SHARING_VIOLATION): say = " (in use by another program)"; break;
    case HRESULT_FROM_WIN32(ERROR_GEN_FAILURE):   say = " (the camera does not respond)"; break;
    case HRESULT_FROM_WIN32(ERROR_NO_SYSTEM_RESOURCES): say = " (not enough USB bandwidth)"; break;
    default: break;
    }
    char b[160];
    snprintf(b, sizeof b, "%s 0x%08lX%s", what, static_cast<unsigned long>(hr), say);
    return b;
}

HRESULT createSource(const std::wstring& link, IMFMediaSource** src) {
    IMFAttributes* a = nullptr;
    HRESULT hr = MFCreateAttributes(&a, 2);
    if (FAILED(hr)) return hr;
    a->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
    a->SetString(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_SYMBOLIC_LINK, link.c_str());
    hr = MFCreateDeviceSource(a, src);
    release(a);
    return hr;
}

/** What the source reader hands over, on threads of its own: the newest frame asked for. It is
 *  reference counted, so a late answer finds it even after the camera was closed. */
class Answers : public IMFSourceReaderCallback {
    std::atomic<ULONG> refs{1};
public:
    virtual ~Answers() = default;
    std::mutex m;
    std::condition_variable cv;
    bool asked = false, ready = false, ended = false, flushed = false;
    HRESULT hr = S_OK;
    std::vector<uint8_t> frame;

    STDMETHODIMP QueryInterface(REFIID id, void** out) override {
        if (!out) return E_POINTER;
        if (IsEqualIID(id, __uuidof(IUnknown)) || IsEqualIID(id, __uuidof(IMFSourceReaderCallback))) {
            *out = static_cast<IMFSourceReaderCallback*>(this); AddRef(); return S_OK;
        }
        *out = nullptr;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return ++refs; }
    STDMETHODIMP_(ULONG) Release() override { ULONG n = --refs; if (!n) delete this; return n; }

    STDMETHODIMP OnReadSample(HRESULT status, DWORD, DWORD flags, LONGLONG, IMFSample* s) override {
        std::lock_guard<std::mutex> g(m);
        asked = false;
        if (FAILED(status)) hr = status;
        else if (flags & MF_SOURCE_READERF_ERROR) hr = E_FAIL;
        else if (flags & MF_SOURCE_READERF_ENDOFSTREAM) ended = true;
        else if (s) {                                       // else a stream tick, no frame
            IMFMediaBuffer* b = nullptr;
            BYTE* p = nullptr; DWORD mx = 0, len = 0;
            HRESULT r = s->ConvertToContiguousBuffer(&b);
            if (SUCCEEDED(r)) r = b->Lock(&p, &mx, &len);
            if (SUCCEEDED(r)) { frame.assign(p, p + len); ready = true; b->Unlock(); } else hr = r;
            release(b);
        }
        cv.notify_all();
        return S_OK;
    }
    STDMETHODIMP OnFlush(DWORD) override {
        std::lock_guard<std::mutex> g(m);
        flushed = true; cv.notify_all();
        return S_OK;
    }
    STDMETHODIMP OnEvent(DWORD, IMFMediaEvent*) override { return S_OK; }
};

/** [to] null: a synchronous reader, good for asking the formats only. */
HRESULT createReader(IMFMediaSource* src, Answers* to, IMFSourceReader** r) {
    IMFAttributes* a = nullptr;
    HRESULT hr = MFCreateAttributes(&a, 2);
    if (FAILED(hr)) return hr;
    a->SetUINT32(MF_READWRITE_DISABLE_CONVERTERS, TRUE);   // the camera's own bytes
    if (to) a->SetUnknown(MF_SOURCE_READER_ASYNC_CALLBACK, to);
    hr = MFCreateSourceReaderFromMediaSource(src, a, r);
    release(a);
    return hr;
}

struct Cam {
    std::string id;
    IMFMediaSource* src = nullptr;
    IMFSourceReader* rd = nullptr;
    Answers* got = new Answers();
};

/** The formats each camera listed, and the ones streaming now. Asking a camera for its formats
 *  opens it a second time, so one in use is answered from here, and so is one that does not
 *  answer any more. */
std::mutex knownLock;
std::map<std::string, std::vector<UvcFormat>> known;
std::map<std::string, int> inUse;

/** [src]'s formats in the order listed, each once; why not in [problem]. */
std::vector<UvcFormat> formatsOf(IMFMediaSource* src, std::string& problem) {
    std::vector<UvcFormat> out;
    IMFSourceReader* rd = nullptr;
    HRESULT hr = createReader(src, nullptr, &rd);
    if (FAILED(hr)) { problem = hrText("source reader", hr); return out; }
    for (DWORD k = 0;; k++) {
        IMFMediaType* t = nullptr;
        hr = rd->GetNativeMediaType(DWORD(MF_SOURCE_READER_FIRST_VIDEO_STREAM), k, &t);
        if (FAILED(hr)) break;
        GUID sub{};
        t->GetGUID(MF_MT_SUBTYPE, &sub);
        UvcFormat f{fourccOf(sub), 0, 0};
        frameSize(t, f.w, f.h);
        release(t);
        bool dup = false;
        for (auto& g : out) dup |= g.fourcc == f.fourcc && g.w == f.w && g.h == f.h;
        if (!dup) out.push_back(f);
    }
    if (out.empty()) problem = hrText("its formats", hr);
    release(rd);
    return out;
}

void closeCam(Cam* c) {
    if (c->rd && SUCCEEDED(c->got->hr)) {                   // no answer may come after the reader is gone
        if (SUCCEEDED(c->rd->Flush(DWORD(MF_SOURCE_READER_ALL_STREAMS)))) {
            std::unique_lock<std::mutex> l(c->got->m);
            c->got->cv.wait_for(l, std::chrono::seconds(1), [&] { return c->got->flushed; });
        }
    }
    release(c->rd);
    if (c->src) { c->src->Shutdown(); release(c->src); }
    c->got->Release();
    delete c;
}

/** [c]->src set: the reader on its [w]×[h] [fourcc] format; false and why otherwise. */
bool startReader(Cam* c, int w, int h, uint32_t fourcc, std::string& err) {
    HRESULT hr = createReader(c->src, c->got, &c->rd);
    if (FAILED(hr)) { err = hrText("source reader", hr); return false; }
    IMFMediaType* pick = nullptr;
    for (DWORD k = 0; !pick; k++) {
        IMFMediaType* t = nullptr;
        if (FAILED(c->rd->GetNativeMediaType(DWORD(MF_SOURCE_READER_FIRST_VIDEO_STREAM), k, &t))) break;
        GUID sub{};
        t->GetGUID(MF_MT_SUBTYPE, &sub);
        int tw = 0, th = 0;
        frameSize(t, tw, th);
        if (fourccOf(sub) == fourcc && tw == w && th == h) pick = t; else release(t);
    }
    if (!pick) { err = "the camera has no such format"; return false; }
    hr = c->rd->SetCurrentMediaType(DWORD(MF_SOURCE_READER_FIRST_VIDEO_STREAM), nullptr, pick);
    release(pick);
    if (FAILED(hr)) { err = hrText("SetCurrentMediaType", hr); return false; }
    c->rd->SetStreamSelection(DWORD(MF_SOURCE_READER_ALL_STREAMS), FALSE);
    c->rd->SetStreamSelection(DWORD(MF_SOURCE_READER_FIRST_VIDEO_STREAM), TRUE);
    return true;
}

} // namespace

std::vector<UvcDevice> uvc_list() {
    std::vector<UvcDevice> out;
    if (!mfStart()) return out;
    IMFAttributes* a = nullptr;
    IMFActivate** devs = nullptr;
    UINT32 n = 0;
    if (FAILED(MFCreateAttributes(&a, 1))) return out;
    a->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
    if (SUCCEEDED(MFEnumDeviceSources(a, &devs, &n))) {
        for (UINT32 i = 0; i < n; i++) {
            WCHAR* name = nullptr; WCHAR* link = nullptr; UINT32 len = 0;
            devs[i]->GetAllocatedString(MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME, &name, &len);
            devs[i]->GetAllocatedString(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_SYMBOLIC_LINK, &link, &len);
            UvcDevice d{link ? narrow(link) : std::string(), name ? narrow(name) : std::string("?"), {}, {}};
            CoTaskMemFree(name);
            CoTaskMemFree(link);
            bool busy;
            { std::lock_guard<std::mutex> g(knownLock); busy = inUse.count(d.id) && known.count(d.id); if (busy) d.formats = known[d.id]; }
            if (!busy) {
                IMFMediaSource* src = nullptr;
                HRESULT hr = devs[i]->ActivateObject(IID_PPV_ARGS(&src));
                if (SUCCEEDED(hr)) {
                    d.formats = formatsOf(src, d.problem);
                    src->Shutdown();
                    release(src);
                    devs[i]->ShutdownObject();
                } else d.problem = hrText("opening it", hr);
                std::lock_guard<std::mutex> g(knownLock);
                if (!d.formats.empty()) known[d.id] = d.formats;
                else if (known.count(d.id)) d.formats = known[d.id];
            }
            if (!d.id.empty()) out.push_back(d);
            devs[i]->Release();
        }
        CoTaskMemFree(devs);
    }
    release(a);
    return out;
}

void* uvc_open(const std::string& id, int w, int h, uint32_t fourcc, std::string& err) {
    if (!mfStart()) { err = "Media Foundation is not available"; return nullptr; }
    auto* c = new Cam();
    c->id = id;
    HRESULT hr = createSource(widen(id), &c->src);
    if (FAILED(hr)) { err = hrText("opening it", hr); closeCam(c); return nullptr; }
    if (!startReader(c, w, h, fourcc, err)) { closeCam(c); return nullptr; }
    std::lock_guard<std::mutex> g(knownLock);
    inUse[id]++;
    return c;
}

int uvc_read(void* h, uint8_t* dst, int cap, int timeout_ms, std::string& err) {
    comThread();
    auto* c = static_cast<Cam*>(h);
    Answers& a = *c->got;
    const auto until = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
    std::unique_lock<std::mutex> l(a.m);
    for (bool first = true;; first = false) {
        if (a.ready) {
            const int n = int(a.frame.size()) < cap ? int(a.frame.size()) : cap;
            memcpy(dst, a.frame.data(), size_t(n));
            a.ready = false;
            return n;
        }
        if (FAILED(a.hr)) { err = hrText("ReadSample", a.hr); return -1; }
        if (a.ended) { err = "ReadSample: the stream ended"; return -1; }
        if (!first && std::chrono::steady_clock::now() >= until) return 0;   // the request stays: the next read waits on
        if (!a.asked) {
            a.asked = true;
            l.unlock();                                     // the answer may come before this returns
            HRESULT hr = c->rd->ReadSample(DWORD(MF_SOURCE_READER_FIRST_VIDEO_STREAM), 0, nullptr, nullptr, nullptr, nullptr);
            l.lock();
            if (FAILED(hr)) { a.asked = false; a.hr = hr; continue; }
        }
        a.cv.wait_until(l, until, [&] { return a.ready || a.ended || FAILED(a.hr) || !a.asked; });
    }
}

void uvc_close(void* h) {
    if (!h) return;
    auto* c = static_cast<Cam*>(h);
    { std::lock_guard<std::mutex> g(knownLock); auto i = inUse.find(c->id); if (i != inUse.end() && --i->second <= 0) inUse.erase(i); }
    closeCam(c);
}
