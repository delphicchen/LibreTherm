#!/usr/bin/env bash
# Local loop: a status poll every 3 min (keeps the VM), the checkpoints pulled every round.
# One colab call at a time. Ends, and stops the VM, once everything is trained and pulled.
S=qat; O=${OUT:-$HOME/.cache/mv_work/quant2}; C=${C:-$HOME/.local/bin/colab}; H=$(dirname "$(readlink -f "$0")"); fails=0
q() { grep -v 'update\|new version\|silence' | grep -v '^\s*$'; }
while [ ! -f "$O/stop" ]; do
  out=$(timeout 120 "$C" exec -s $S -f "$H/vm_status.py" 2>&1 | q); { echo "== $(date +%H:%M)"; echo "$out"; } >> "$O/status.log"
  if echo "$out" | grep -q '^setup:'; then fails=0; else fails=$((fails+1)); [ $fails -ge 4 ] && { echo 'VM LOST' >> "$O/status.log"; exit 1; }; sleep 30; continue; fi
  for t in $(echo "$out" | grep -oE '^(medium|lite|micro)_a(16|8)'); do
    timeout 120 "$C" download -s $S /content/qat/$t.pth "$O/ckpt/$t.pth.new" > /dev/null 2>&1 && mv "$O/ckpt/$t.pth.new" "$O/ckpt/$t.pth"; done
  echo "$out" | grep -q '^setup: ALL DONE' && { "$C" stop -s $S >> "$O/status.log" 2>&1; echo FINISHED >> "$O/status.log"; exit 0; }
  echo "$out" | grep -q '^setup: FAILED' && exit 1
  sleep 170
done
