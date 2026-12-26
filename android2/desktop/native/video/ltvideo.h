// The pictures shown → an H.264 MP4 any player opens. minih264 encodes (Constrained Baseline,
// a key frame every 2 s or so), minimp4 writes the file; each frame lasts until the next one's
// time, so a camera that stutters plays back as it was.
#pragma once
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <vector>
#ifdef _WIN32
#include <windows.h>
#endif

#include "third_party/minih264e.h"
#include "third_party/minimp4.h"

namespace ltvideo {

class Writer {
public:
    /** [path] UTF-8; [w], [h] even. Null and [why] when it cannot. */
    static std::unique_ptr<Writer> open(const std::string& path, int w, int h, std::string& why) {
        if (w < 32 || h < 32 || (w | h) & 1 || w > 4096 || h > 4096) { why = "picture size"; return nullptr; }
        std::unique_ptr<Writer> v(new Writer(w, h));
        H264E_create_param_t p{};
        p.width = w; p.height = h;
        p.gop = 50;
        p.const_input_flag = 1;
        int persist = 0, scratch = 0;
        if (H264E_sizeof(&p, &persist, &scratch)) { why = "encoder"; return nullptr; }
        v->enc_ = aligned(persist); v->scratch_ = aligned(scratch);
        if (H264E_init(static_cast<H264E_persist_t*>(v->enc_.get()), &p)) { why = "encoder"; return nullptr; }
#ifdef _WIN32
        std::wstring wide(size_t(MultiByteToWideChar(CP_UTF8, 0, path.c_str(), -1, nullptr, 0)), L'\0');
        MultiByteToWideChar(CP_UTF8, 0, path.c_str(), -1, &wide[0], int(wide.size()));
        v->f_ = _wfopen(wide.c_str(), L"wb");
#else
        v->f_ = fopen(path.c_str(), "wb");
#endif
        if (!v->f_) { why = "cannot write there"; return nullptr; }
        v->mux_ = MP4E_open(0, 0, v.get(), put);
        if (!v->mux_ || mp4_h26x_write_init(&v->nal_, v->mux_, w, h, 0)) { why = "mp4"; return nullptr; }
        v->started_ = true;
        return v;
    }

    /** One picture, 0xRRGGBB a pixel, shown from [ms] on. False once the file cannot be written. */
    bool add(const uint32_t* rgb, int64_t ms) {
        toYuv(rgb);
        H264E_io_yuv_t in;
        in.yuv[0] = y_.data(); in.yuv[1] = u_.data(); in.yuv[2] = v_.data();
        in.stride[0] = pw_; in.stride[1] = in.stride[2] = pw_ / 2;
        H264E_run_param_t run{};
        run.encode_speed = 9;                              // half the time of 2, the same quality
        run.qp_min = 20; run.qp_max = 34;
        run.desired_frame_bytes = w_ * h_ / 50;            // 1024 × 768 at 25 fps: about 3 Mbit/s
        uint8_t* out = nullptr; int n = 0;
        if (H264E_encode(static_cast<H264E_persist_t*>(enc_.get()), static_cast<H264E_scratch_t*>(scratch_.get()), &run, &in, &out, &n)) return false;
        if (held_) flush(ms - heldMs_);
        bits_.assign(out, out + n); heldMs_ = ms; held_ = true;
        return ok_;
    }

    /** The last picture and the file's index. */
    bool close() {
        if (held_) flush(lastMs_ > 0 ? lastMs_ : 40);
        held_ = false;
        if (mux_) { if (MP4E_close(mux_)) ok_ = false; mux_ = nullptr; }
        if (started_) { mp4_h26x_write_close(&nal_); started_ = false; }
        if (f_) { if (fclose(f_)) ok_ = false; f_ = nullptr; }
        return ok_;
    }
    ~Writer() { close(); }

private:
    Writer(int w, int h) : w_(w), h_(h), pw_((w + 15) & ~15), ph_((h + 15) & ~15),
        y_(size_t(pw_) * ph_, 16), u_(size_t(pw_) * ph_ / 4, 128), v_(size_t(pw_) * ph_ / 4, 128) {}

    struct Free { void operator()(void* p) const {
#ifdef _WIN32
        _aligned_free(p);
#else
        free(p);
#endif
    } };
    using Mem = std::unique_ptr<void, Free>;
    static Mem aligned(int n) {
        size_t s = (size_t(n) + 127) & ~size_t(63);
#ifdef _WIN32
        void* p = _aligned_malloc(s, 64);
#else
        void* p = aligned_alloc(64, s);
#endif
        if (p) memset(p, 0, s);
        return Mem(p);
    }

    static int put(int64_t at, const void* b, size_t n, void* self) {
        Writer* w = static_cast<Writer*>(self);
        if (at != w->pos_) {
#ifdef _WIN32
            if (_fseeki64(w->f_, at, SEEK_SET)) { w->ok_ = false; return 1; }
#else
            if (fseeko(w->f_, off_t(at), SEEK_SET)) { w->ok_ = false; return 1; }
#endif
        }
        w->pos_ = at + int64_t(n);
        if (fwrite(b, 1, n, w->f_) != n) { w->ok_ = false; return 1; }
        return 0;
    }

    void flush(int64_t ms) {
        ms = ms < 1 ? 1 : ms > 10000 ? 10000 : ms;
        if (mp4_h26x_write_nal(&nal_, bits_.data(), int(bits_.size()), unsigned(ms * 90))) ok_ = false;
        lastMs_ = ms;
    }

    /** BT.709, limited range, 4:2:0; the rows and columns past the picture repeat its edge. */
    void toYuv(const uint32_t* rgb) {
        for (int y = 0; y < ph_; y++) {
            const uint32_t* s = rgb + size_t(y < h_ ? y : h_ - 1) * w_;
            uint8_t* d = &y_[size_t(y) * pw_];
            for (int x = 0; x < w_; x++) {
                const int c = int(s[x]), r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
                d[x] = uint8_t((11966 * r + 40254 * g + 4064 * b + (16 << 16) + 32768) >> 16);
            }
            for (int x = w_; x < pw_; x++) d[x] = d[w_ - 1];
        }
        const int cw = pw_ / 2;
        for (int y = 0; y < ph_ / 2; y++) {
            const int y0 = 2 * y < h_ ? 2 * y : h_ - 2;
            const uint32_t* a = rgb + size_t(y0) * w_; const uint32_t* e = a + w_;
            uint8_t* du = &u_[size_t(y) * cw]; uint8_t* dv = &v_[size_t(y) * cw];
            for (int x = 0; x < w_ / 2; x++) {
                const uint32_t p0 = a[2 * x], p1 = a[2 * x + 1], p2 = e[2 * x], p3 = e[2 * x + 1];
                const int r = int((p0 >> 16 & 255) + (p1 >> 16 & 255) + (p2 >> 16 & 255) + (p3 >> 16 & 255));
                const int g = int((p0 >> 8 & 255) + (p1 >> 8 & 255) + (p2 >> 8 & 255) + (p3 >> 8 & 255));
                const int b = int((p0 & 255) + (p1 & 255) + (p2 & 255) + (p3 & 255));
                du[x] = uint8_t((-6596 * r - 22189 * g + 28785 * b + (128 << 18) + 131072) >> 18);
                dv[x] = uint8_t((28785 * r - 26145 * g - 2640 * b + (128 << 18) + 131072) >> 18);
            }
            for (int x = w_ / 2; x < cw; x++) { du[x] = du[w_ / 2 - 1]; dv[x] = dv[w_ / 2 - 1]; }
        }
    }

    const int w_, h_, pw_, ph_;
    std::vector<uint8_t> y_, u_, v_, bits_;
    Mem enc_, scratch_;
    FILE* f_ = nullptr;
    MP4E_mux_t* mux_ = nullptr;
    mp4_h26x_writer_t nal_{};
    bool started_ = false, held_ = false, ok_ = true;
    int64_t heldMs_ = 0, lastMs_ = 0, pos_ = 0;
};

}  // namespace ltvideo
