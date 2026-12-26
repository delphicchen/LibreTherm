#!/bin/sh
# minih264 and minimp4 (lieff, CC0): an H.264 encoder and an MP4 writer, one header each,
# into third_party/. Fixed commits, checked by SHA-256.
set -e
cd "$(dirname "$0")"
mkdir -p third_party
get() {     # <repo> <commit> <file> <sha256>
    [ -f "third_party/$3" ] && return 0
    curl -sSfL "https://raw.githubusercontent.com/lieff/$1/$2/$3" -o "third_party/$3.tmp"
    echo "$4  third_party/$3.tmp" | sha256sum -c - > /dev/null
    [ -z "$5" ] || patch -s "third_party/$3.tmp" "$5"
    mv "third_party/$3.tmp" "third_party/$3"
}
get minih264 5d2b0058143ae225a7eb9664bba1f7324ab4a098 minih264e.h \
    2e1741fd7eebd067d44410d089f7616f7283766fe79304d202a6ee94a4f7d365 minih264.patch
get minimp4 06f20cb7a5bb6efd3899eb7e1ff920782cb98392 minimp4.h \
    e627cd11f72760bfe68f80a2c314afb3014496464c30a72e40db731f8f388691
