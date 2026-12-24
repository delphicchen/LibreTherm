#!/usr/bin/env bash
# Build the two release APKs (README: "Two APKs"): the Snapdragon one, with Qualcomm's NPU
# runtime and the per-SoC models from app/qnn/ (tools/qnn_prepare.py; never in git), and the
# general one without them (-Plibretherm.snapdragon=false). Same code; the release build type,
# not debuggable. Both are signed with LibreTherm's release key, rotated from the debug key that
# signed 2.14–2.17.14 (tools/sign_release.sh), so those installs update in place; no release key,
# no release.
# usage: tools/build_release_apks.sh <out dir>
set -euo pipefail
cd "$(dirname "$0")/.."
out=${1:?usage: tools/build_release_apks.sh <out dir>}
mkdir -p "$out"
v=$(sed -n 's/^ *versionName = "\(.*\)"/\1/p' app/build.gradle.kts | head -1)
[ -f app/qnn/jniLibs/arm64-v8a/libqc_litert_dispatch.so ] ||
    { echo "app/qnn/ is missing: run tools/qnn_prepare.py first" >&2; exit 1; }
props=${LIBRETHERM_PROPS:-$HOME/.gradle/gradle.properties}
ks=$(sed -n 's/^[[:space:]]*LIBRETHERM_STORE_FILE[[:space:]]*=[[:space:]]*//p' "$props" 2>/dev/null | tail -1)
[ -n "$ks" ] && [ -f "$ks" ] ||
    { echo "no release key (LIBRETHERM_STORE_FILE in $props): see tools/sign_release.sh" >&2; exit 1; }
export JAVA_HOME=${JAVA_HOME:-/opt/android-studio/jbr}
gw() { nice -n 10 ./gradlew -q --max-workers=2 "$@"; }
gw clean :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk "$out/LibreTherm-$v-arm64-snapdragon.apk"
# packaging is incremental: on top of the last APK the removed files would stay as dead space
rm -rf app/build/outputs/apk/release
gw :app:assembleRelease -Plibretherm.snapdragon=false
cp app/build/outputs/apk/release/app-release.apk "$out/LibreTherm-$v-arm64.apk"
qc() { unzip -l "$1" | grep -cE "libQnn|qc_litert|npu/qnn/" || true; }
[ "$(qc "$out/LibreTherm-$v-arm64.apk")" = 0 ] ||
    { echo "the general APK still carries Qualcomm files" >&2; exit 1; }
[ "$(qc "$out/LibreTherm-$v-arm64-snapdragon.apk")" -gt 0 ] ||
    { echo "the Snapdragon APK has no Qualcomm files" >&2; exit 1; }
want=$(ls app/qnn/assets/npu/qnn | wc -l)
got=$(unzip -l "$out/LibreTherm-$v-arm64-snapdragon.apk" | grep -c "assets/npu/qnn/")
[ "$got" = "$want" ] || { echo "the Snapdragon APK has $got of $want model packs" >&2; exit 1; }
# Gradle signs with the debug key; the published APKs carry the release key and the rotation
for a in "$out/LibreTherm-$v-arm64.apk" "$out/LibreTherm-$v-arm64-snapdragon.apk"; do
    sh tools/sign_release.sh "$a" "$a.signed"
    mv "$a.signed" "$a"
done
sh tools/model_hashes.sh > "$out/model_sha256.md"   # paste into the release notes (LICENSE 4)
ls -l "$out/LibreTherm-$v-arm64.apk" "$out/LibreTherm-$v-arm64-snapdragon.apk"
