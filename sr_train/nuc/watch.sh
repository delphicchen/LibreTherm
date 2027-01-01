#!/usr/bin/env bash
# How a run on this computer is doing: nuc/watch.sh [tag]
T=${T:-$HOME/thermal_train}; cd "$T/runs" || exit 1
for t in ${1:-*}; do [ -d "$t" ] || continue; kill -0 "$(cat "$t/pid" 2>/dev/null)" 2>/dev/null && s=running || s=stopped; echo "== $t: $s"; grep '^iter' "$t/log.txt" 2>/dev/null | tail -1; [ $s = stopped ] && tail -2 "$t/out.log" 2>/dev/null; done
nvidia-smi --query-gpu=utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw --format=csv,noheader 2>&1 | head -1
