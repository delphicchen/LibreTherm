#!/usr/bin/env bash
# A place to train on one's own computer instead of Colab: a conda environment (conda-forge only) and the training pictures
# of colab/v9dh/vm_setup.py. Safe to run again: what is there is kept. Needs about 15 GB. Log: $T/setup.log
T=${T:-$HOME/thermal_train}; CONDA=${CONDA:-$HOME/miniconda3/bin/conda}; SR=$(dirname "$(dirname "$(readlink -f "$0")")")
mkdir -p "$T/data/raw" "$T/runs"; exec >> "$T/setup.log" 2>&1; echo "== $(date '+%F %T') start"
env_() { [ -x "$T/env/bin/python" ] || "$CONDA" create -y -q -p "$T/env" --override-channels -c conda-forge python=3.13 pip || return 1
  "$T/env/bin/python" -m pip install -q --disable-pip-version-check torch==2.12.0 torchvision==0.27.0 --index-url https://download.pytorch.org/whl/cu130 &&
  "$T/env/bin/python" -m pip install -q --disable-pip-version-check numpy opencv-python-headless pyyaml scipy huggingface_hub onnx onnxruntime && echo "== env ok"; }
flir() { d="$T/data/raw/flir_aligned"; [ "$(ls "$d" 2>/dev/null | wc -l)" -gt 5000 ] && { echo "== flir there"; return; }; z="$T/data/aligned.zip"
  curl -sSfL -C - --retry 5 -o "$z" https://huggingface.co/datasets/jsonhash/FLIR_aligned/resolve/main/aligned.zip &&
  echo "1771794405fcbbb90a7d898845bfe551e3f3f52b5ffae7185a88cb8c356e74ff  $z" | sha256sum -c && mkdir -p "$d" && unzip -qojn "$z" '*_PreviewData.jpeg' -d "$d" && echo "== flir ok $(ls "$d" | wc -l)"; }
cidis() { c="$T/data/cidis"; [ -d "$c/.git" ] || git clone -q --depth 1 --filter=blob:none --sparse https://github.com/vision-cidis/CIDIS-dataset.git "$c" || return 1
  git -C "$c" sparse-checkout set dataset/thermal/train dataset/thermal/val && ln -sfn "$c/dataset/thermal/train" "$T/data/raw/cidis" && echo "== cidis ok $(ls "$c/dataset/thermal/train" | wc -l) + $(ls "$c/dataset/thermal/val" | wc -l)"; }
env_ & a=$!; flir & b=$!; cidis & c=$!; ok=1; for p in $a $b $c; do wait $p || ok=0; done
[ $ok = 1 ] || { echo "== FAILED"; exit 1; }
if [ "$(ls "$T/data/hr" 2>/dev/null | wc -l)" -lt 1000 ]; then
  "$T/env/bin/python" "$SR/scripts/prepare_thermal_dataset.py" --raw "$T/data/raw" --out "$T/data/hr" --meta "$T/data/hr.txt" --crop 480 --min-side 448 --stride 160 | tail -4 || { echo "== FAILED"; exit 1; }
fi
echo "== $(date '+%F %T') ALL OK: $(wc -l < "$T/data/hr.txt") crops"; du -sh "$T/env" "$T/data"
