# one X3 network into the app's files: pipe.sh tier tag ckpt   (medium x48 … | lite x32 …)
T=$1 G=$2 K=$3; cd ~/x3net; L=$HOME/x3net/$G.pipe; say(){ echo "$(date +%T) $*" >> $L; }; [ -f $L ] || : > $L
export SR_SCRIPTS=$HOME/v9mix2/sr/scripts; V=~/.local/share/venvs/litert/bin/python; A=~/lt_build/apk/android2/app/src/main/assets
grep -q "^exit 0" $G.q.log 2>/dev/null || { bash qat.sh $G $K; }; say "int8: $(tail -2 $G.q.log | tr '\n' ' ')"; grep -q "^exit 0" $G.q.log || exit 1
F=$(case $T in medium) echo 48;; lite) echo 32;; esac)
sed -e "s/0=64/0=$F/g" -e "s/6=14400/6=$((25*F*9))/" -e "s/6=9216/6=$((F*16*9))/" -e "s/6=36864/6=$((F*F*9))/" $A/model/thermal_256x192_fp16.param > npu/$G.param
~/miniconda3/bin/python sr/scripts/pth_into_ncnn.py $K npu/$G.param npu/$G.bin >> $L 2>&1 || { say "ncnn FAILED"; exit 1; }
one(){ for s in 384x288 288x384; do nice timeout 900 $V ~/x3core/core.py $1 $s npu/thermal_sr_${T}_$s ~/v9mix2/real25_t64.npz > $G.$s.$2.log 2>&1 || say "$s $2 FAILED"; done; }
one ck/${G}_a16.pth q & one npu/$G f & wait; grep -h "vs PyTorch\|rewritten" $G.*.log >> $L
for f in npu/thermal_sr_${T}_*.tflite; do mv $f ${f%.tflite}.npu; done; say "npu files: $(ls npu/thermal_sr_${T}_*.npu | wc -l) of 4"
mkdir -p aot/app; cd aot; [ -d tools ] || cp -r ~/v9mix2/aot/tools .; export PATH=$HOME/.local/share/venvs/litert/bin:$PATH T
aot(){ m=""; for f in ~/x3net/npu/thermal_sr_${T}_*_$2.npu; do m="$m --model $f"; done
  nice python tools/qnn_nopack.py models --libcxx ~/v9app/libcxx --work ~/x3net/aot/x_${T}_$1_$2 --soc $1 $m > x_${T}_$1_$2.log 2>&1; echo "$(date +%T) $1 $2 exit $?" >> $L; }
export -f aot; export L; for q in a16w8 fp32; do for s in SM8650 SM8550 SM8750 SM8845 SM8850; do echo $s $q; done; done | xargs -P 2 -L1 bash -c 'aot $0 $1'
say "ALL $(find app -name "thermal_sr_${T}_*.qnn" | wc -l) of 20 qnn"
