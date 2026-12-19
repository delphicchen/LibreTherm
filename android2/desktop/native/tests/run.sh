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
# frame interpolation: the vector warp against the plain per-pixel code, bit for bit
# (BENCH=1 sh run.sh also times the warp of both)
g++ -std=c++17 -O2 -Wall -pthread -o "$out/frame_interp_test" frame_interp_test.cpp
g++ -std=c++17 -O2 -Wall -pthread -DFRAME_INTERP_SCALAR -o "$out/frame_interp_test_scalar" frame_interp_test.cpp
"$out/frame_interp_test" ${BENCH:+bench} > "$out/fi_vector.txt"
"$out/frame_interp_test_scalar" ${BENCH:+bench} > "$out/fi_plain.txt"
if cmp -s "$out/fi_vector.txt" "$out/fi_plain.txt"; then
    echo "frame_interp: vector warp = plain warp, $(wc -l < "$out/fi_vector.txt") cases"
else
    echo "FAIL frame_interp: the vector warp differs from the plain one"
    diff "$out/fi_plain.txt" "$out/fi_vector.txt"
    exit 1
fi
