#!/usr/bin/env bash
# One run on this computer's graphics card, in the background; after a stop the same line goes on from the last checkpoint.
#   nuc/train.sh <tag> <script> --init … [more of its arguments]      e.g. nuc/train.sh dh train_detail.py --init ~/x.pth --batch 4
T=${T:-$HOME/thermal_train}; SR=$(dirname "$(dirname "$(readlink -f "$0")")"); tag=$1; script=$2; shift 2 || { sed -n 2,4p "$0"; exit 1; }
nvidia-smi --query-gpu=name,memory.free,temperature.gpu --format=csv,noheader 2>/dev/null | grep -q MiB || { echo "No graphics card: is its power on?"; exit 1; }
out="$T/runs/$tag"; mkdir -p "$out"
[ -f "$out/pid" ] && kill -0 "$(cat "$out/pid")" 2>/dev/null && { echo "$tag is already running"; exit 1; }
cd "$SR" && PYTORCH_ALLOC_CONF=expandable_segments:True setsid nohup nice -n 5 "$T/env/bin/python" "scripts/$script" --hr "$T/data/hr" --val "$T/data/cidis/dataset/thermal/val" \
  --out "$out" --resume "$@" >> "$out/out.log" 2>&1 < /dev/null &
echo $! > "$out/pid"; echo "started $tag, log: $out/log.txt; watch: nuc/watch.sh $tag; stop: kill $(cat "$out/pid")"
