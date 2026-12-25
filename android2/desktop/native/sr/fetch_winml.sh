#!/bin/sh
# Windows ML's run time (WinMl.kt) from Microsoft's own NuGet package, checked by SHA-256, into
# third_party/winml: the EP catalogue and ONNX Runtime for the Windows package, their C headers
# for the build, the licences. Not DirectML.dll (ncnn's Vulkan does that part). AMD's and
# NVIDIA's engines are not here: Windows downloads them when the user asks.
#   WINML_NUPKG=<file>: the package already downloaded
set -e
cd "$(dirname "$0")"
v=2.1.74
sha=691165fa3c07a04b752cbf4a07e93ed13a418e9dea1ee89eb163d2225e2ba3af
out=third_party/winml
f=${WINML_NUPKG:-$out/ml.nupkg}
mkdir -p "$out/bin" "$out/include" "$out/licenses"
[ -f "$f" ] || curl -sSfL -o "$f" "https://api.nuget.org/v3-flatcontainer/microsoft.windows.ai.machinelearning/$v/microsoft.windows.ai.machinelearning.$v.nupkg"
echo "$sha  $f" | sha256sum -c - > /dev/null || { echo "$f: wrong checksum" >&2; exit 1; }
unzip -qoj "$f" runtimes/win-x64/native/onnxruntime.dll runtimes/win-x64/native/Microsoft.Windows.AI.MachineLearning.dll -d "$out/bin"
unzip -qoj "$f" 'include/winml/onnxruntime_c_api.h' 'include/winml/onnxruntime_ep_c_api.h' include/winml/onnxruntime_ep_device_ep_metadata_keys.h -d "$out/include" || true
unzip -qoj "$f" license.txt ThirdPartyNotices.txt -d "$out/licenses"
