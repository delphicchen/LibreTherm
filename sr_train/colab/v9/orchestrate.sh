#!/usr/bin/env bash
# The loop beside the v9 Colab VM, on the NUC: a status poll every 4 min (keeps the VM), the new checkpoints every
# second round, resume state included. One colab call at a time. $OUT/status.log — watch_v9.sh. Stop: touch $OUT/stop;
# when every run is done it pulls the last files, ends the VM and stops by itself.
S=${S:-v9sr}; OUT=${OUT:-$HOME/v9}; C=${C:-$HOME/.local/bin/colabpt}; HERE=$(dirname "$(readlink -f "$0")")
TAGS=${TAGS:-"c3_d30 t64_d30 c3_d15"}; q() { grep -v "update\|new version\|silence"; }
mkdir -p "$OUT/ckpt"; rm -f "$OUT/stop"; n=0; fails=0
pull() { for t in $TAGS; do mkdir -p "$OUT/ckpt/$t"
  for f in $(timeout 120 "$C" ls -s "$S" "/content/v9/runs/$t" 2>&1 | grep -o "net_[0-9]*\.pth" | sort -u); do
    [ -s "$OUT/ckpt/$t/$f" ] && continue
    timeout 300 "$C" download -s "$S" "/content/v9/runs/$t/$f" "$OUT/ckpt/$t/$f" > /dev/null 2>&1 && echo "   pulled $t/$f" >> "$OUT/status.log"
    for x in last.pt log.txt; do timeout 300 "$C" download -s "$S" "/content/v9/runs/$t/$x" "$OUT/ckpt/$t/$x" > /dev/null 2>&1; done
  done; done; }
while [ ! -f "$OUT/stop" ]; do
  o=$(timeout 180 "$C" exec -s "$S" -f "$HERE/vm_status.py" 2>&1 | q)
  if echo "$o" | grep -q "^setup:"; then fails=0; { echo "== $(date +%H:%M)"; echo "$o" | grep -v '^\s*$'; } >> "$OUT/status.log"
  else fails=$((fails+1)); echo "== $(date +%H:%M) poll FAILED ($fails): $(echo "$o" | tail -1)" >> "$OUT/status.log"; fi
  if [ -f "$OUT/todo.py" ] && echo "$o" | grep -q "^setup: SETUP DONE"; then
    r=$(timeout 180 "$C" exec -s "$S" --timeout 120 -f "$OUT/todo.py" 2>&1 | q); echo "   started: $(echo "$r" | tail -4 | tr '\n' ' ')" >> "$OUT/status.log"; mv "$OUT/todo.py" "$OUT/todo.done.py"
  fi
  n=$((n+1)); [ $((n % 2)) -eq 0 ] && [ $fails -eq 0 ] && pull
  if [ "$(echo "$o" | grep -c '| DONE')" -ge "$(echo $TAGS | wc -w)" ]; then pull; timeout 120 "$C" stop -s "$S" >> "$OUT/status.log" 2>&1; echo "== $(date +%H:%M) ALL DONE, VM stopped" >> "$OUT/status.log"; break; fi
  for i in $(seq 24); do [ -f "$OUT/stop" ] && break; sleep $([ -f "$OUT/todo.py" ] && echo 4 || echo 10); done
done
