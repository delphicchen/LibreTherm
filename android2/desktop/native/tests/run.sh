#!/bin/sh
# Native tests (host g++): sh native/tests/run.sh from android2/desktop, or from here.
set -e
cd "$(dirname "$0")"
out=${TMPDIR:-/tmp}/libretherm_native_tests
mkdir -p "$out"
# SR post-processing; the vector range guard + palette against the plain per-pixel code, bit for
# bit (BENCH=1 also times both)
g++ -std=c++17 -O2 -Wall -o "$out/sr_core_test" sr_core_test.cpp
g++ -std=c++17 -O2 -Wall -DSR_CORE_SCALAR -o "$out/sr_core_test_scalar" sr_core_test.cpp
"$out/sr_core_test" ${BENCH:+bench} > "$out/sr_vector.txt" || { cat "$out/sr_vector.txt"; exit 1; }
"$out/sr_core_test_scalar" ${BENCH:+bench} > "$out/sr_plain.txt" || { cat "$out/sr_plain.txt"; exit 1; }
tail -n 1 "$out/sr_vector.txt"
if cmp -s "$out/sr_vector.txt" "$out/sr_plain.txt"; then
    echo "sr_core: vector guard = plain guard, $(grep -c '^guard' "$out/sr_vector.txt") cases"
else
    echo "FAIL sr_core: the vector guard differs from the plain one"
    diff "$out/sr_plain.txt" "$out/sr_vector.txt"
    exit 1
fi
# v8 alignment: the vector Lucas–Kanade against the plain one — the same whole-pixel moves,
# remainders within 1e-3 px (BENCH=1 also times it)
g++ -std=c++17 -O2 -Wall -pthread -o "$out/v8_align_test" v8_align_test.cpp
g++ -std=c++17 -O2 -Wall -pthread -DV8_ALIGN_SCALAR -o "$out/v8_align_test_scalar" v8_align_test.cpp
"$out/v8_align_test" ${BENCH:+bench} > "$out/v8_vector.txt" || { cat "$out/v8_vector.txt"; exit 1; }
"$out/v8_align_test_scalar" ${BENCH:+bench} > "$out/v8_plain.txt" || { cat "$out/v8_plain.txt"; exit 1; }
tail -n 1 "$out/v8_vector.txt"
paste -d' ' "$out/v8_vector.txt" "$out/v8_plain.txt" | awk '
    $1 == "v8" { n++; d6 = $6 - $13; d7 = $7 - $14; if (d6 < 0) d6 = -d6; if (d7 < 0) d7 = -d7
                 if ($5 != $12 || d6 > 1e-3 || d7 > 1e-3) { print "FAIL v8 vector vs plain: " $0; bad = 1 }
                 if (d6 > worst) worst = d6; if (d7 > worst) worst = d7 }
    END { if (bad) exit 1; printf "v8_align: vector = plain within %.1e px, %d frames\n", worst, n }'
# frame interpolation: the vector warp against the plain per-pixel code, bit for bit
# (BENCH=1 sh run.sh also times the warp of both)
g++ -std=c++17 -O2 -Wall -pthread -o "$out/frame_interp_test" frame_interp_test.cpp
g++ -std=c++17 -O2 -Wall -pthread -DFRAME_INTERP_SCALAR -o "$out/frame_interp_test_scalar" frame_interp_test.cpp
"$out/frame_interp_test" ${BENCH:+bench} > "$out/fi_vector.txt"
"$out/frame_interp_test_scalar" ${BENCH:+bench} > "$out/fi_plain.txt"
if cmp -s "$out/fi_vector.txt" "$out/fi_plain.txt"; then
    echo "frame_interp: vector warp = plain warp, $(grep -vc '^flow' "$out/fi_vector.txt") cases"
else
    echo "FAIL frame_interp: the vector warp differs from the plain one"
    diff "$out/fi_plain.txt" "$out/fi_vector.txt"
    exit 1
fi
# the flow's patch fits: the vector sums against the plain ones, within 0.01 field px — 0.1 in
# the noisy case (c6), where an iteration's stop can flip (0.05 px seen, far under its noise)
g++ -std=c++17 -O2 -Wall -pthread -DFRAME_INTERP_FLOW_SCALAR -o "$out/frame_interp_test_flowplain" frame_interp_test.cpp
"$out/frame_interp_test_flowplain" > "$out/fi_flowplain.txt"
paste -d' ' "$out/fi_vector.txt" "$out/fi_flowplain.txt" | awk '
    $1 == "flow" { n++; d = $4 - $9; e = $5 - $10; if (d < 0) d = -d; if (e < 0) e = -e; if (e > d) d = e
                   if (d > worst) worst = d; if (d > 0.01) over++; if (d > ($2 == "c6" ? 0.1 : 0.01)) bad++ }
    END { printf "frame_interp: vector patch fits = plain within %.1e px (%d of %d flow samples over 0.01)\n", worst, over, n
          if (bad) { print "FAIL frame_interp: the vector patch fits stray from the plain ones"; exit 1 } }'
# the phone's high-quality picture: averaging over time, its finish, fusion from large frames
g++ -std=c++17 -O2 -Wall -pthread -o "$out/hd_test" hd_test.cpp
"$out/hd_test" ${BENCH:+bench}
# the MP4 writer: read back with its own reader; where ffmpeg is, also decoded and compared
../video/fetch_minih264.sh
gcc -O3 -w -c -o "$out/h264.o" ../video/h264.c
gcc -O3 -w -c -o "$out/mp4.o" ../video/mp4.c
g++ -std=c++17 -O3 -Wall -o "$out/video_test" video_test.cpp "$out/h264.o" "$out/mp4.o"
mkdir -p "$out/video"
"$out/video_test" "$out/video" > "$out/video.txt" || { cat "$out/video.txt"; exit 1; }
[ -z "$BENCH" ] || cat "$out/video.txt"
if command -v ffmpeg > /dev/null; then
    n=0
    while read -r s _; do
        f="$out/video/v$n"; n=$((n + 1))
        db=$(ffmpeg -nostdin -v info -i "$f.mp4" -f rawvideo -pix_fmt rgb24 -s "$s" -r 25 -i "$f.rgb" -lavfi \
            "[0:v]setpts=N/25/TB,format=gbrp[a];[1:v]setpts=N/25/TB,format=gbrp[b];[a][b]psnr" -f null - 2>&1 |
            grep -o 'average:[0-9]*' | cut -d: -f2)
        [ "${db:-0}" -ge 35 ] || { echo "FAIL video $s: ${db:-no} dB decoded"; exit 1; }
    done < "$out/video.txt"
    echo "video: $n MP4s read back and decoded, at least 35 dB"
else
    echo "video: $(wc -l < "$out/video.txt") MP4s read back"
fi
rm -f "$out"/video/v*.rgb
