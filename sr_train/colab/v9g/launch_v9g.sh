#!/usr/bin/env bash
# One-shot launch of the runs for every camera (medium, lite, micro) on the NUC (sr_train/PLAN_V9.md): a VM (A100, else L4, else T4), upload, setup, then orchestrate.sh.
S=${S:-v9g}; OUT=${OUT:-$HOME/v9g}; C=${C:-$HOME/.local/bin/colabpt}; HERE=$(dirname "$(readlink -f "$0")"); SR=$(readlink -f "$HERE/../..")
q() { grep -v "update\|new version\|silence"; }; got=""
for g in ${GPUS:-A100 L4 G4 T4}; do      # a request that hangs counts as refused: the session must be listed
  timeout ${WAIT:-150} "$C" new -s "$S" --gpu "$g" 2>&1 | q | tee -a "$OUT/launch.log"
  if timeout 60 "$C" sessions 2>&1 | grep -q "$S"; then got=$g; break; fi
  echo "== $g refused" | tee -a "$OUT/launch.log"
done
[ -z "$got" ] && { echo "no GPU VM" | tee -a "$OUT/launch.log"; exit 1; }; echo "== VM $S on $got" | tee -a "$OUT/launch.log"
tar -C "$SR" -czf "$OUT/sr_train.tgz" --exclude=__pycache__ options thermal_arch scripts
echo "import os; os.makedirs('/content/v9/init', exist_ok=True); print('dirs ok')" > "$OUT/mkdirs.py"; "$C" exec -s "$S" --timeout 60 -f "$OUT/mkdirs.py" 2>&1 | q | tail -1
"$C" upload -s "$S" "$OUT/sr_train.tgz" /content/v9/sr_train.tgz 2>&1 | q | tail -1
for f in "$OUT"/init/*.pth; do "$C" upload -s "$S" "$f" "/content/v9/init/$(basename "$f")" 2>&1 | q | tail -1; done
"$C" upload -s "$S" "$HERE/vm_setup.py" /content/v9/vm_setup.py 2>&1 | q | tail -1
echo "import os; os.system('cd /content/v9 && setsid nohup python3 vm_setup.py < /dev/null > setup.out 2>&1 &'); print('started')" > "$OUT/start_setup.py"
"$C" exec -s "$S" --timeout 60 -f "$OUT/start_setup.py" 2>&1 | q | tail -1
cp "$HERE/vm_train.py" "$OUT/todo.py"; nohup "$HERE/orchestrate.sh" > "$OUT/orchestrate.out" 2>&1 < /dev/null &
echo "== orchestrator started; watch: $HERE/watch_v9g.sh" | tee -a "$OUT/launch.log"
