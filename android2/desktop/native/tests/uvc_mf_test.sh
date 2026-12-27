#!/bin/sh
# uvcraw's Windows reader against a stand-in camera, under Wine (needs Docker):
#   sh native/tests/uvc_mf_test.sh
set -e
cd "$(dirname "$0")/.."
out=${TMPDIR:-/tmp}/libretherm_native_tests/mf
mkdir -p "$out"
docker build -q -t magviewer-mingw:1 - < Dockerfile.mingw > /dev/null
docker run --rm -u "$(id -u):$(id -g)" -v "$PWD:/src:ro" -v "$out:/out" magviewer-mingw:1 \
    x86_64-w64-mingw32-g++-posix -O2 -std=c++17 -static -Wall /src/tests/uvc_mf_test.cpp -o /out/uvc_mf_test.exe \
    -lmfplat -lmf -lmfreadwrite -lmfuuid -lole32 -luuid
docker run --rm -e WINEDEBUG=-all -v "$out:/t:ro" --entrypoint wine "${WINE_IMAGE:-tobix/pywine:3.12}" /t/uvc_mf_test.exe
