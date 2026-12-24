#!/usr/bin/env bash
# launch_qat.sh name=checkpoint.pth[:act] … — QAT of folded checkpoints on a new VM (L4, else T4),
# then orchestrate.sh in the background. OUT = run dir, C = the colab command (NUC: colabpt).
set -u
export OUT=${OUT:-$HOME/.cache/mv_work/qat} C=${C:-$HOME/.local/bin/colab}; S=qat
H=$(dirname "$(readlink -f "$0")"); SR=$(readlink -f "$H/../.."); mkdir -p "$OUT/ckpt" "$OUT/pack"; P=$OUT/pack
cp "$H/train_qat.py" "$P/"; cp -r "$SR/thermal_arch" "$P/"
# as trained: a third of the bursts without a history (v8h)
sed -E 's/^( *)dup_prob: [0-9.]+/\1fresh_prob: 0.6\n\1dup_prob: 0.35/' "$SR/options/10_burst_iirch_x4.yml" > "$P/burst.yml"
r=""; for a in "$@"; do n=${a%%=*}; f=${a#*=}; b=16; case $f in *:8|*:16) b=${f##*:}; f=${f%:*};; esac
  cp "$f" "$P/$n.pth" || exit 1; r="$r,[\"$n\",$b]"; done
echo "[${r#,}]" > "$P/runs.json"; tar -C "$P" --exclude=__pycache__ -czf "$OUT/qat.tgz" .
got=${REUSE:+the running VM}; [ -z "$got" ] && for g in L4 T4; do out=$(timeout 240 "$C" new -s $S --gpu $g 2>&1); echo "$out" | grep -qi 'error\|refused\|unavailable\|fail' || { got=$g; break; }; done
[ -z "$got" ] && { echo "no GPU VM"; exit 1; }; echo "VM on $got"
x() { echo "$1" > "$OUT/x.py"; timeout 100 "$C" exec -s $S --timeout 60 -f "$OUT/x.py" 2>&1 | tail -1; }
# a fresh VM can drop the first calls (12-24: folder never made, uploads 500, an hour lost): retry until the files are there
ok=""; for try in 1 2 3 4 5; do
  x "import os; os.makedirs('/content/qat', exist_ok=True); print('ok')"
  timeout 300 "$C" upload -s $S "$OUT/qat.tgz" /content/qat/qat.tgz 2>&1 | tail -1 | cut -c1-90
  timeout 300 "$C" upload -s $S "$H/vm_run.py" /content/qat/vm_run.py 2>&1 | tail -1 | cut -c1-90
  x "import os; s=lambda f: os.path.getsize('/content/qat/'+f) if os.path.exists('/content/qat/'+f) else -1; print('SIZES', s('qat.tgz'), s('vm_run.py'))" | grep -q "SIZES $(stat -c %s "$OUT/qat.tgz") $(stat -c %s "$H/vm_run.py")" && { ok=1; break; }
  echo "upload try $try failed"; sleep 15; done
[ -z "$ok" ] && { echo "upload FAILED"; "$C" stop -s $S; exit 1; }
for try in 1 2 3; do
  x "import os,time; os.path.exists('/content/qat/setup.log') or os.system('cd /content/qat && setsid nohup python3 vm_run.py < /dev/null > run.out 2>&1 &'); time.sleep(5); print('RUNNING' if os.path.exists('/content/qat/setup.log') else 'NOT RUNNING')" | tee /dev/stderr | grep -q '^RUNNING' && break; sleep 10; done
rm -f "$OUT/stop"; nohup "$H/orchestrate.sh" > "$OUT/orch.out" 2>&1 &
echo "loop pid $! — watch: OUT=$OUT $H/watch_qat.sh"
