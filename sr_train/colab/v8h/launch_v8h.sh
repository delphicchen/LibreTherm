#!/usr/bin/env bash
# One-shot v8 launch on the home PC (sr_train/PLAN_V8.md): new VM (A100, else L4, else T4),
# upload sr_train + init weights, start vm_setup.py detached, queue vm_train.py as the
# orchestrator's todo, then start the orchestrator in the background. Run from sr_train/colab/v8h.
set -u
S=${S:-v8hsr}; OUT=${OUT:-$HOME/.cache/mv_work/v8h}; C=${C:-$HOME/.local/bin/colab}
HERE=$(dirname "$(readlink -f "$0")"); SR=$(readlink -f "$HERE/../..")
mkdir -p "$OUT"
q() { grep -v "update\|new version\|silence" ; }
got=""
for g in A100 L4 T4; do
  if timeout 300 "$C" new -s "$S" --gpu "$g" 2>&1 | q | tee -a "$OUT/launch.log" | grep -qi "error\|refused\|unavailable\|fail"; then
    echo "== $g refused" | tee -a "$OUT/launch.log"; continue
  fi
  got=$g; break
done
[ -z "$got" ] && { echo "no GPU VM" | tee -a "$OUT/launch.log"; exit 1; }
echo "== VM $S on $got" | tee -a "$OUT/launch.log"
tar -C "$SR" -czf "$OUT/sr_train.tgz" --exclude=__pycache__ options thermal_arch scripts   # extracted into Real-ESRGAN/
echo "import os; os.makedirs('/content/v8h/init', exist_ok=True); print('dirs ok')" > "$OUT/mkdirs.py"
"$C" exec -s "$S" --timeout 60 -f "$OUT/mkdirs.py" 2>&1 | q | tail -1
"$C" upload -s "$S" "$OUT/sr_train.tgz" /content/v8h/sr_train.tgz 2>&1 | q | tail -1
for f in v8h_init.pth v8h_teacher.pth; do
  "$C" upload -s "$S" "$OUT/init/$f" "/content/v8h/init/$f" 2>&1 | q | tail -1
done
"$C" upload -s "$S" "$HERE/vm_setup.py" /content/v8h/vm_setup.py 2>&1 | q | tail -1
# fully detached (as v7): a Popen child holding the kernel's stdin kept `colab exec` waiting
echo "import os; os.system('cd /content/v8h && setsid nohup python3 /content/v8h/vm_setup.py < /dev/null > /content/v8h/setup.out 2>&1 &'); print('started')" > "$OUT/start_setup.py"
"$C" exec -s "$S" --timeout 60 -f "$OUT/start_setup.py" 2>&1 | q | tail -1
cp "$HERE/vm_train.py" "$OUT/todo.py"          # runs once, after a poll shows SETUP DONE
nohup "$HERE/orchestrate.sh" > "$OUT/orchestrate.out" 2>&1 &
echo "== orchestrator pid $! — watch: $HERE/watch_v8h.sh" | tee -a "$OUT/launch.log"
