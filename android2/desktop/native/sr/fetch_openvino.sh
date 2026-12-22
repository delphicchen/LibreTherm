#!/bin/sh
# OpenVINO's run-time libraries (Apache-2.0) from Intel's own PyPI wheels, checked by SHA-256,
# into third_party/openvino/{linux,windows}: the core, its C API, the IR reader, the Intel GPU
# and NPU plugins and TBB — what OpenVino.kt loads. Not the CPU plugin (ncnn is faster there)
# nor the 100 MB NPU compiler (the NPU's driver has one).
#   OPENVINO_WHEELS=<folder>: wheels already downloaded
set -e
cd "$(dirname "$0")"
v=2026.5.1
w=${OPENVINO_WHEELS:-third_party/openvino/wheels}
out=third_party/openvino
mkdir -p "$w" "$out"
get() {   # os, wheel's tail, sha256, pip platform, libraries…
    os=$1; f="$w/openvino-$v-23908-cp312-cp312-$2.whl"; sha=$3; plat=$4; shift 4
    [ -f "$f" ] || python3 -m pip download -q --no-deps --only-binary=:all: --platform "$plat" --python-version 3.12 -d "$w" openvino==$v
    echo "$sha  $f" | sha256sum -c - > /dev/null || { echo "$f: wrong checksum" >&2; exit 1; }
    mkdir -p "$out/$os"
    for l in "$@"; do unzip -qoj "$f" "openvino/libs/$l" -d "$out/$os"; done
    unzip -qoj "$f" 'openvino-*/licenses/LICENSE' 'openvino-*/licenses/licensing/*' -d "$out/licenses"
}
get linux manylinux_2_28_x86_64 e5861b1d6cc8ad199fe47700a5fe30b181d33363c8ad01663ee76f414b558d00 manylinux_2_28_x86_64 \
    'libopenvino.so.*' 'libopenvino_c.so.*' 'libopenvino_ir_frontend.so.*' libopenvino_intel_gpu_plugin.so \
    libopenvino_intel_npu_plugin.so libtbb.so.12 'libhwloc.so.*'
get windows win_amd64 4820625a8b4e1070738ada559b0007200e6942fd73694102cef897397a1aa969 win_amd64 \
    openvino.dll openvino_c.dll openvino_ir_frontend.dll openvino_intel_gpu_plugin.dll openvino_intel_npu_plugin.dll tbb12.dll
