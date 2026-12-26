// ltvideo: moving pictures of several sizes, unevenly timed → MP4s, read back with minimp4's own
// reader. video_test <dir>: also leaves <n>.rgb, the pictures as given, for run.sh to compare
// with what ffmpeg decodes. BENCH: ms a picture.
#include "../video/ltvideo.h"

#include <chrono>
#include <cmath>

static int readAt(int64_t at, void* b, size_t n, void* f) {
    return fseeko(static_cast<FILE*>(f), off_t(at), SEEK_SET) || fread(b, 1, n, static_cast<FILE*>(f)) != n;
}

int main(int argc, char** argv) {
    const std::string dir = argc > 1 ? argv[1] : ".";
    const int sizes[][2] = {{714, 480}, {1098, 768}, {842, 576}, {554, 640}, {1354, 960}};
    int bad = 0, i = 0;
    for (auto& s : sizes) {
        const int w = s[0], h = s[1], n = 60;
        const std::string name = dir + "/v" + std::to_string(i++);
        std::string why;
        auto v = ltvideo::Writer::open(name + ".mp4", w, h, why);
        if (!v) { printf("FAIL open: %s\n", why.c_str()); return 1; }
        FILE* raw = fopen((name + ".rgb").c_str(), "wb");
        std::vector<uint32_t> p(size_t(w) * h); std::vector<uint8_t> b(p.size() * 3);
        unsigned seed = 1; int64_t ms = 1000; double enc = 0;
        std::vector<int64_t> times;
        for (int k = 0; k < n; k++) {
            const float cx = w * (0.3f + 0.005f * k), cy = h * (0.5f + 0.1f * std::sin(k * 0.2f));
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                const float d = std::hypot(x - cx, y - cy) / h;
                seed = seed * 1664525u + 1013904223u;
                const float t = 0.2f * x / w + (d < 0.25f ? 0.7f : 0.7f * std::exp(-(d - 0.25f) * 14)) + float(seed >> 24) / 255 * 0.02f;
                const int r = int(std::fmin(255.f, 380 * t)), g = int(std::fmax(0.f, std::fmin(255.f, 340 * (t - 0.35f)))), bl = int(110 * (1 - t) + 20);
                uint8_t* q = &b[(size_t(y) * w + x) * 3];
                q[0] = uint8_t(r); q[1] = uint8_t(g); q[2] = uint8_t(bl);
                p[size_t(y) * w + x] = uint32_t(r) << 16 | uint32_t(g) << 8 | uint32_t(bl);
            }
            fwrite(b.data(), 1, b.size(), raw);
            const auto t0 = std::chrono::steady_clock::now();
            if (!v->add(p.data(), ms)) { printf("FAIL add\n"); bad++; }
            enc += std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            times.push_back(ms);
            ms += k % 10 == 7 ? 200 : 40;                       // a stutter now and then
        }
        fclose(raw);
        if (!v->close()) { printf("FAIL close\n"); bad++; }
        FILE* f = fopen((name + ".mp4").c_str(), "rb");
        fseeko(f, 0, SEEK_END); const int64_t size = ftello(f);
        MP4D_demux_t mp4{};
        int frames = 0, keys = 0;
        if (!MP4D_open(&mp4, readAt, f, size) || mp4.track_count != 1) { printf("FAIL read back\n"); bad++; }
        else {
            frames = int(mp4.track[0].sample_count);
            for (int k = 0; k < frames; k++) {
                unsigned bytes, dts, pts, dur; int sync;
                MP4D_frame_offset(&mp4, 0, unsigned(k), &bytes, &dts, &pts, &dur, &sync);
                keys += sync != 0;
                if (k < n && pts != unsigned((times[size_t(k)] - times[0]) * 90)) { printf("FAIL time of picture %d: %u\n", k, pts); bad++; }
            }
            MP4D_close(&mp4);
        }
        fclose(f);
        if (frames != n || keys != 2) { printf("FAIL %d pictures, %d keys\n", frames, keys); bad++; }
        printf("%dx%d %d pictures, %lld kB", w, h, frames, static_cast<long long>(size / 1000));
        if (getenv("BENCH")) printf(", %.1f ms each", enc / n);
        printf("\n");
    }
    // what must fail does
    std::string why;
    if (ltvideo::Writer::open(dir + "/none/x.mp4", 640, 480, why) || ltvideo::Writer::open(dir + "/x.mp4", 641, 480, why)) { printf("FAIL opened\n"); bad++; }
    if (auto v = ltvideo::Writer::open("/dev/full", 640, 480, why)) {        // a full disk
        std::vector<uint32_t> p(640 * 480, 0x808080);
        bool ok = true;
        for (int k = 0; k < 3; k++) ok = v->add(p.data(), k * 40) && ok;
        ok = v->close() && ok;
        if (ok) { printf("FAIL a full disk went unnoticed\n"); bad++; }
    }
    return bad ? 1 : 0;
}
