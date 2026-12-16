#!/usr/bin/env bash
# Open an SDK someone sent inside a sandbox (bubblewrap): no network, no home directory, an
# empty environment, and nothing of yours writable but the one folder given
# (docs/SUPPLY_CHAIN.md). For unpacking and reading vendor files; never run a vendor .exe or
# installer on the host, and inside here only to see what it does.
#   tools/sdk_sandbox.sh <folder> [command ...]          (default command: bash)
# The folder shows up as /work: make a new one for each SDK and put the zip in it first, e.g.
#   d=$(mktemp -d ~/sdk_intake/tiny1c.XXXX); cp ~/Downloads/Tiny1C-SDK.zip "$d"/
#   tools/sdk_sandbox.sh "$d" unzip -q Tiny1C-SDK.zip -d sdk
#   tools/sdk_sandbox.sh "$d" sh -c 'find sdk -name "*.so" | xargs sha256sum'
# Inside: /usr read-only (unzip, readelf, strings, file, sha256sum, ...), Android Studio's
# JDK at /opt/jbr (javap) when present.
set -euo pipefail
dir=${1:?usage: tools/sdk_sandbox.sh <folder> [command ...]}
shift
[ -d "$dir" ] || { echo "no folder $dir" >&2; exit 2; }
dir=$(cd "$dir" && pwd -P)
home=$(cd "$HOME" && pwd -P)
# the folder must not be (or hold) your home, nor sit among your secrets
case "$home/" in "$dir"/*) echo "refusing $dir: it holds your home directory" >&2; exit 2 ;; esac
case "$dir/" in
    "$home"/.ssh/*|"$home"/.gnupg/*|"$home"/keys/*|"$home"/.gradle/*|"$home"/.config/*|"$home"/.android/*)
        echo "refusing $dir: give a folder made for this SDK" >&2; exit 2 ;;
esac
args=(
    --unshare-all --die-with-parent --new-session
    --ro-bind /usr /usr
    --symlink usr/bin /bin --symlink usr/sbin /sbin
    --symlink usr/lib /lib --symlink usr/lib64 /lib64
    --ro-bind /etc /etc
    --proc /proc --dev /dev --tmpfs /tmp --tmpfs /run
    --bind "$dir" /work --chdir /work
    --clearenv
    --setenv HOME /work --setenv PATH /usr/bin:/usr/sbin:/opt/jbr/bin
    --setenv LANG "${LANG:-C.UTF-8}" --setenv TERM "${TERM:-xterm}"
)
jbr=${SANDBOX_JDK:-/opt/android-studio/jbr}
[ -d "$jbr" ] && args+=(--ro-bind "$jbr" /opt/jbr)
[ $# -gt 0 ] || set -- bash
exec bwrap "${args[@]}" "$@"
