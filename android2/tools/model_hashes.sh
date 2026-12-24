#!/bin/sh
# SHA-256 of the project's own trained models (MODELS.md) as a Markdown block for the release
# notes: proof of which weights a release shipped. Third-party assets (anime4k) are left out.
# usage: tools/model_hashes.sh [assets dir]   (run from android2/)
set -eu
a=${1:-app/src/main/assets}
echo '<details><summary>Model SHA-256</summary>'
echo
echo '```'
( cd "$a" && find . -type f \( -name '*.bin' -o -name '*.param' -o -name '*.tflite' -o -name '*.npu' \) \
      ! -path './anime4k/*' | sed 's|^\./||' | LC_ALL=C sort | xargs sha256sum )
echo '```'
echo
echo '</details>'
