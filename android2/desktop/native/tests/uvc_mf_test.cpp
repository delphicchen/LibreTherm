// uvcraw on Windows without a camera: a stand-in media source with the Thermal Master X3's two
// formats, that streams, sends nothing, or is unplugged after some frames. Built with MinGW and
// run on Windows or under Wine (uvc_mf_test.sh).
#include "../uvcraw_mf.cpp"

#include <thread>

enum Mode { STREAMS, SILENT, UNPLUGGED };

struct Fake;
struct FakeStream : IMFMediaStream {
    Fake* s; IMFMediaEventQueue* q = nullptr; IMFStreamDescriptor* sd = nullptr;
    explicit FakeStream(Fake* f) : s(f) { MFCreateEventQueue(&q); }
    STDMETHODIMP QueryInterface(REFIID id, void** o) override {
        if (IsEqualIID(id, __uuidof(IUnknown)) || IsEqualIID(id, __uuidof(IMFMediaEventGenerator)) || IsEqualIID(id, __uuidof(IMFMediaStream))) { *o = this; return S_OK; }
        *o = nullptr; return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return 2; }      // both live as long as the test
    STDMETHODIMP_(ULONG) Release() override { return 1; }
    STDMETHODIMP GetEvent(DWORD f, IMFMediaEvent** e) override { return q->GetEvent(f, e); }
    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* c, IUnknown* u) override { return q->BeginGetEvent(c, u); }
    STDMETHODIMP EndGetEvent(IMFAsyncResult* r, IMFMediaEvent** e) override { return q->EndGetEvent(r, e); }
    STDMETHODIMP QueueEvent(MediaEventType t, REFGUID g, HRESULT h, const PROPVARIANT* v) override { return q->QueueEventParamVar(t, g, h, v); }
    STDMETHODIMP GetMediaSource(IMFMediaSource** o) override;
    STDMETHODIMP GetStreamDescriptor(IMFStreamDescriptor** o) override { sd->AddRef(); *o = sd; return S_OK; }
    STDMETHODIMP RequestSample(IUnknown* token) override;
};

struct Fake : IMFMediaSource {
    Mode mode; FakeStream st{this}; IMFMediaEventQueue* q = nullptr; IMFPresentationDescriptor* pd = nullptr;
    std::atomic<int> sent{0}, shut{0}; int h = 0; Answers* tell = nullptr;
    explicit Fake(Mode m) : mode(m) {
        MFCreateEventQueue(&q);
        IMFMediaType* t[2];
        for (int i = 0; i < 2; i++) {
            MFCreateMediaType(&t[i]);
            t[i]->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video); t[i]->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_YUY2);
            t[i]->SetUINT64(MF_MT_FRAME_SIZE, UINT64(384) << 32 | (i ? 578 : 290));
            t[i]->SetUINT64(MF_MT_FRAME_RATE, UINT64(i ? 30 : 60) << 32 | 1);
        }
        MFCreateStreamDescriptor(0, 2, t, &st.sd);
        IMFMediaTypeHandler* mh; st.sd->GetMediaTypeHandler(&mh); mh->SetCurrentMediaType(t[0]); mh->Release();
        MFCreatePresentationDescriptor(1, &st.sd, &pd); pd->SelectStream(0);
    }
    STDMETHODIMP QueryInterface(REFIID id, void** o) override {
        if (IsEqualIID(id, __uuidof(IUnknown)) || IsEqualIID(id, __uuidof(IMFMediaEventGenerator)) || IsEqualIID(id, __uuidof(IMFMediaSource))) { *o = this; return S_OK; }
        *o = nullptr; return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return 2; }
    STDMETHODIMP_(ULONG) Release() override { return 1; }
    STDMETHODIMP GetEvent(DWORD f, IMFMediaEvent** e) override { return q->GetEvent(f, e); }
    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* c, IUnknown* u) override { return q->BeginGetEvent(c, u); }
    STDMETHODIMP EndGetEvent(IMFAsyncResult* r, IMFMediaEvent** e) override { return q->EndGetEvent(r, e); }
    STDMETHODIMP QueueEvent(MediaEventType t, REFGUID g, HRESULT hr, const PROPVARIANT* v) override { return q->QueueEventParamVar(t, g, hr, v); }
    STDMETHODIMP GetCharacteristics(DWORD* c) override { *c = MFMEDIASOURCE_IS_LIVE; return S_OK; }
    STDMETHODIMP CreatePresentationDescriptor(IMFPresentationDescriptor** o) override { return pd->Clone(o); }
    STDMETHODIMP Start(IMFPresentationDescriptor* p, const GUID*, const PROPVARIANT*) override {
        BOOL sel; IMFStreamDescriptor* sd; p->GetStreamDescriptorByIndex(0, &sel, &sd);
        IMFMediaTypeHandler* mh; sd->GetMediaTypeHandler(&mh); IMFMediaType* t; mh->GetCurrentMediaType(&t);
        int w; frameSize(t, w, h); t->Release(); mh->Release(); sd->Release();
        q->QueueEventParamUnk(MENewStream, GUID_NULL, S_OK, &st);
        PROPVARIANT v{}; v.vt = VT_I8;
        q->QueueEventParamVar(MESourceStarted, GUID_NULL, S_OK, &v);
        st.q->QueueEventParamVar(MEStreamStarted, GUID_NULL, S_OK, &v);
        return S_OK;
    }
    STDMETHODIMP Stop() override { return S_OK; }
    STDMETHODIMP Pause() override { return S_OK; }
    STDMETHODIMP Shutdown() override { shut++; q->Shutdown(); st.q->Shutdown(); return S_OK; }
};

STDMETHODIMP FakeStream::GetMediaSource(IMFMediaSource** o) { *o = s; return S_OK; }
STDMETHODIMP FakeStream::RequestSample(IUnknown* token) {
    if (s->mode == SILENT) return S_OK;
    if (token) token->AddRef();
    std::thread([this, token] {
        CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
        const int k = s->sent++;
        if (s->mode == UNPLUGGED && k >= 5) {   // said to the reader's callback itself, as Windows does: Wine passes no MEError on
            s->tell->OnReadSample(MF_E_VIDEO_RECORDING_DEVICE_INVALIDATED, 0, MF_SOURCE_READERF_ERROR, 0, nullptr); return;
        }
        const DWORD n = DWORD(384 * s->h * 2);
        IMFSample* sm; IMFMediaBuffer* b; BYTE* p;
        MFCreateSample(&sm); MFCreateMemoryBuffer(n, &b);
        b->Lock(&p, nullptr, nullptr); memset(p, k & 255, n); b->Unlock(); b->SetCurrentLength(n);
        sm->AddBuffer(b); b->Release(); sm->SetSampleTime(k * 333333LL);
        if (token) { sm->SetUnknown(MFSampleExtension_Token, token); token->Release(); }
        q->QueueEventParamUnk(MEMediaSample, GUID_NULL, S_OK, sm); sm->Release();
    }).detach();
    return S_OK;
}

static int bad = 0;
static void check(bool ok, const std::string& what) { printf("%s %s\n", ok ? "ok  " : "FAIL", what.c_str()); fflush(stdout); if (!ok) bad++; }
static double now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

int main() {
    if (!mfStart()) { puts("FAIL no Media Foundation"); return 1; }
    std::vector<uint8_t> buf(384 * 578 * 2 + 4096);
    for (Mode m : {STREAMS, SILENT, UNPLUGGED}) {
        const char* name = m == STREAMS ? "streams" : m == SILENT ? "silent" : "unplugged";
        std::string why, err;
        auto fm = formatsOf(new Fake(m), why);              // its reader shuts the source down, as in uvc_list
        auto* f = new Fake(m);
        check(fm.size() == 2 && fm[1].w == 384 && fm[1].h == 578 && fm[1].fourcc == uvc_fourcc("YUYV"), std::string(name) + ": two formats " + why);
        auto* c = new Cam(); c->src = f; c->id = "x"; f->tell = c->got;
        const bool open = startReader(c, 384, 578, uvc_fourcc("YUYV"), err);
        check(open, std::string(name) + ": opened " + err);
        if (!open) continue;
        int frames = 0, timeouts = 0, r = 0, wrong = 0; const double t0 = now();
        while (frames < 40 && timeouts < 4) {
            r = uvc_read(c, buf.data(), int(buf.size()), 250, err);
            if (r < 0) break;
            if (r == 0) { timeouts++; continue; }
            if (r != 384 * 578 * 2 || buf[0] != (frames & 255) || buf[size_t(r) - 1] != (frames & 255)) wrong++;
            frames++;
        }
        const double t1 = now();
        printf("     %d frames, %d timeouts, %d wrong, last %d, %.2f s, \"%s\"\n", frames, timeouts, wrong, r, t1 - t0, err.c_str());
        if (m == STREAMS) check(frames == 40 && !wrong, "streams: every frame, in order");
        if (m == SILENT) check(frames == 0 && timeouts == 4 && t1 - t0 > 0.9 && t1 - t0 < 2, "silent: reads end by their timeout");
        if (m == UNPLUGGED) check(r == -1 && frames == 5 && err.find("0xC00D3EA2") != std::string::npos, "unplugged: the reason with its code");
        uvc_close(c);
        const double t2 = now();
        printf("     closed in %.2f s, shut down %d times\n", t2 - t1, f->shut.load());
        check(t2 - t1 < 0.5 && f->shut >= 1, std::string(name) + ": closed at once");
    }
    std::string err;
    if (GetProcAddress(GetModuleHandleA("ntdll.dll"), "wine_get_version")) {   // Wine has no MFCreateDeviceSource
        puts(bad ? "uvc_mf: FAILED" : "uvc_mf: all passed (under Wine)");
        fflush(stdout);
        _exit(bad ? 1 : 0);
    }
    void* none = uvc_open("\\\\?\\usb#none", 384, 578, uvc_fourcc("YUYV"), err);
    check(!none && err.find("0x") != std::string::npos, "no such camera: " + err);
    puts(bad ? "uvc_mf: FAILED" : "uvc_mf: all passed");
    fflush(stdout);
    _exit(bad ? 1 : 0);
}
