# v9 — the SR network sees its own moved average (2026-12-27)

**Why.** Since 2.25 the app averages the network's ×4 pictures over time after the network ran (`sr_accum.h`:
register → warp the average → limit it to the new picture's neighbourhood → blend). That takes the noise out, but the
network never learns from what earlier frames showed: detail it could settle over many frames is only averaged.

**Idea** (as FRVSR / recurrent video SR): feed the moved average back in. Input planes: the 8 of v8c (IIR frame,
3 frames + their registration) + 16 (pixel-unshuffled *moved average − the nearest-pixel skip*) + 1 (`1 − 1/n`: how
much the average is worth). The new planes start with zero weights, so the start **is** the 2.25 picture. Output and
the averaging behind it stay as they are, so the app's checks (range guard, limits, restart after a cut) keep working.

**Cost on the phone.** The first convolution gets 17 more planes; the warp moves in front of the network instead of
behind it. No more time expected (to be measured).

**Training** (`scripts/train_v9.py`, `thermal_arch/thermal_v9.py`): clips from the public HR crops (FLIR aligned +
CIDIS train) with truth for every frame: still / hand / pan / an object that moves on its own; degradation as v8c; the
app's averaging loop is run through (`rollout`), gradients through the last `--grad` frames after `--burn` frames
without. Warm start: v8c (c3) and v8h's t64. Runs: c3 keep .8, t64 keep .8, c3 keep .6.

**Bar.** Judged on CIDIS val clips against the 2.25 picture (`app 2.25` in the log): frame 13–24 PSNR at least
+0.3 dB for a hand and a pan, no loss for still scenes and moving objects, and no invented texture on the still low-ΔT
recordings (`hd_eval.py`). Below that it is not worth new model files for every size and chip.

**Colab**: `colab/v9/` (launch_v9.sh on the NUC, watch_v9.sh). Private recordings never leave our machines.

## Results
**Run 1 (12-27) diverged**: 25.7 → 19.8 dB by 3000 iterations, edges 3.5× too hard. The range guard passed gradients straight
through, so a value beyond it was pushed further out for good. Now the guard and the limit have their own gradients, the
network's own pictures get a loss too (`--single 0.3`), lr 5e-5, and a run over 0.5 dB worse than its start stops itself.

**Run 2 (12-27, 10,000 iterations each)**, against 2.25's averaging on the same simulated bursts (frames 13–24, dB):

| run | still | hand | pan | object |
|---|---|---|---|---|
| c3 keep .8 (160×120) | +0.30 | +0.51 | +0.32 | +0.33 |
| t64 keep .8 (256×192) | +0.22 | +0.60 | +0.34 | +0.38 |
| c3 keep .6 | +0.22 | +0.39 | +0.43 | +0.28 |

All pass the bar (hand and pan ≥ +0.3); the very first frame is up to 0.1 dB worse. 

**Real recordings** (eight at 160×120, the app's own averaging around either network; c3 keep .8 against 2.25): detail that
two separate halves of a recording agree on +5 %, texture they do not agree on +14 %, edges +5 %, flicker +40 % — of very
little: 0.4–0.7 of 255 display levels instead of 0.3–0.4 at the median pixel. No raised hot spots. With keep .9: +1, +13, +4,
+3 %. Against a visible photo of one scene, v9's added texture and its flicker sit on the photo's edges (1.8× and 1.5× as
strong there as on plain ground; 1.2× and 1.1× with the photo displaced), and planks that 2.25 drew with double lines have
the single gaps of the photo. Judged better by eye. **Shipped in 2.26 with keep .8.**

**In the app**: `sraccum::recall` moves the average to the new frame before the network, `statePlanes` lays it into the 17
planes, `blend` adds the picture. ncnn file: `scripts/pth_into_ncnn.py`; NPU / GPU files: `scripts/export_v9.py`; int8
weights: `scripts/qat_v9.py` (inputs recorded from the averaging loop itself). The desktop app stays on v8c for now.

## 2026-12-28：失焦的邊緣（分支 feat/v9-defocus）

- **現象**：手靠近鏡頭時，手的外緣多一條顏色平平的帶子，看起來像一圈輪廓。原始資料沒有，也沒有比背景更冷。
- **量測**（近拍的手，邊緣 20–80 % 寬約 3.75 個感測器像素）：出現平帶的邊緣，相機 0 %、2.25 6 %、v9 12 %。
- **推測的原因**：訓練的光學模糊 sigma 最多 1.5 HR 像素，失焦的手約 9。網路沒看過這麼寬的邊緣，畫成階梯。
- **做法**：`train_v9.py --defocus p`：比例 p 的裁切先把場景本身糊掉（sigma 2–12 HR 像素），糊的場景就是目標，
  寬邊緣要保持平順；其中一半疊上像手的平滑熱形狀。從 v9 接著練 6000 步，lr 3e-5。
  三組：c3_d30、t64_d30、c3_d15。評估多一組 `soft`。
- **驗收**：私人的失焦錄影上平帶要明顯變少（至少回到 2.25 的水準），`still/hand/pan/object` 不掉超過 0.05 dB，
  對焦清楚的錄影不變糊。

### 結果（2026-12-29）
| | 平帶：手，中等模糊 | 平帶：杯子，中等模糊 | 街景清楚邊緣的寬度 |
|---|---|---|---|
| 相機 | 0 % | 0 % | 1.62 |
| v9 | 17.4 % | 14.0 % | 1.12 |
| c3_d30 | 0.1 % | 0 % | 1.38 |
| c3_d15 | 0.2 % | 0 % | 1.38 |
| **各半混合（採用）** | **0.5 %** | **1.8 %** | **1.25** |

- 微調的模型修好了失焦邊緣，但清楚的邊緣明顯變柔；d15 與 d30 幾乎一樣，所以不是比例的問題。權重各半兼顧兩邊。
- 沒有完全解決：手由近到遠那段較清楚的邊緣 57 % → 40 %；動物園的鴨子幾乎沒變。

## 2026-12-29（下午）：真實鏡頭的模糊（分支 feat/2.28）

- **現象**：新的手錄影上，v9s 較清楚的邊緣仍有 22 % 出現平帶（v9 27 %），較模糊的 12 %（v9 42 %）；只用失焦微調的 d30 也還有 12 %／6 %。
- **量測**（邊緣 20–80 % 寬，和已知 sigma 的理想邊緣對照）：MAG160 最清楚的邊緣（各錄影的第 10 百分位）約 sigma 2–2.5 HR 像素，
  這隻手的中位數約 3.5；訓練的光學模糊到 1.5 為止。中間這段，失焦微調要求「照樣保持模糊」，所以清楚的畫面也變柔。
- **做法**：`--optics p --half r`：比例 p 的裁切用 sigma 1.5–12 的鏡頭看，目標留下其中一部分模糊
  （sigma 3 以下留 r，到 8 逐漸變成全部），邊緣變窄但保持平順。從 v9s 接著練 6000 步，lr 3e-5。
  三組：c3_h45、t64_h45、c3_h60。評估多 `lens`（2–4.5）與 `far`（4.5–12）。
- **驗收**：三段手和杯子的平帶都比 v9s 少，街景清楚邊緣的寬度不大於 v9s 的 1.25，其他組不掉超過 0.05 dB。

### 結果（2026-12-29）
平帶（出現平帶的邊緣比例；「清楚／中等」= 相機資料中 20–80 % 寬 < 2.6／2.6–3.4 個感測器像素）：

| | 新的手，清楚／中等 | 手由近到遠，清楚／中等 | 杯子，清楚／中等 | 街景清楚邊緣：平帶、寬度 |
|---|---|---|---|---|
| v9 | 27.2／41.5 % | 57.1／17.3 % | 15.7／14.0 % | 20.5 %、1.12 |
| v9s（2.27） | 21.6／11.7 % | 40.2／6.7 % | 8.0／1.8 % | 15.5 %、1.25 |
| c3_h45 | 12.2／21.6 % | 37.6／10.4 % | 0.3／1.1 % | 12.3 %、1.12 |
| c3_h60 | 11.8／17.2 % | 40.9／7.3 % | 0.0／0.8 % | 10.7 %、1.25 |
| **v9r（採用）** | **14.1／11.3 %** | **33.4／4.6 %** | **0.4／0.1 %** | **10.2 %、1.25** |
| 輕量 v9s | 20.3／20.0 % | 45.6／8.9 % | 4.4／6.1 % | 15.3 %、1.25 |
| **輕量 v9r（採用）** | **17.4／16.4 %** | **28.0／5.0 %** | **2.0／0.9 %** | **10.3 %、1.25** |

- 單獨的 h45／h60 讓中等模糊的邊緣變差，和失焦微調（d30）混合後兩種邊緣都變好。
  **v9r** = d30 一半 + h45、h60 各四分之一；輕量版 = d30 65 % + h45 35 %（`scripts/mix_pth.py`）。
- `still/hand/pan/object` 比 v9s 最多低 0.04 dB，`soft` 高 0.4–0.5 dB。街景、動物園、機車的細節量約少 5 %，閃動也少 5–8 %。
- 混合比例是在同一批私人錄影上挑的，數字可能偏樂觀。肉眼看，和 v9s 的差別不大，指尖內側仍隱約有一圈。

## v9g：中量、輕量、微型的通用版（2026-12-31）

- 使用者要求架構統一：所有檔位都用 v9 的輸入（`aligned_iir_state`）與同一條程式路徑，每檔一套權重給所有相機；**Thermal Master X3 保留專用權重**（`v9x4` 的 x48／x32），因為只有它自己先銳化、輸出 8-bit 畫面。
- `colab/v9g/`：g48、g32 各 12000 步、g16 16000 步，鏡頭模糊同 v9r（`--optics 0.5 --half 0.45`），起點為 v8t t48、v6c 輕量、已上線的 micro。
- 評分：`scripts/cmp_gen.py`（一般相機的模擬畫面）。訓練前的基準，PSNR dB：

| | 手持 4–12 °C | 手持 1.5–4 | 靜止 1.5–4 | 平移 | 稍失焦 | 很失焦 |
|---|---|---|---|---|---|---|
| 完整 c3 v9r | 28.09 | 28.18 | 26.28 | 27.49 | 27.33 | 36.34 |
| 精簡 t64 v9r | 27.79 | 27.67 | 25.95 | 27.34 | 26.65 | 35.53 |
| 中量 v6 | 26.70 | 26.81 | 25.46 | 26.91 | 26.35 | 32.98 |
| 輕量 v6 | 26.58 | 26.61 | 25.28 | 26.79 | 26.09 | 32.79 |
| 微型 v6 | 26.25 | 26.27 | 24.79 | 26.41 | 24.51 | 32.30 |

- c3 比 t64 好 0.15–0.8 dB，保留為 160×120 的「完整」。
- 上線條件：每一欄都比同檔的 v6 好，微型另看速度（累積平均是新增的 CPU 工作）。

### 結果（2026-12-31）

| PSNR dB | 手持 4–12 °C | 手持 1.5–4 | 靜止 1.5–4 | 平移 | 稍失焦 | 很失焦 |
|---|---|---|---|---|---|---|
| 中量 g48 | 27.30 | 27.24 | 25.75 | 27.11 | 27.98 | 35.05 |
| 輕量 g32 | 26.79 | 26.87 | 25.49 | 26.84 | 27.62 | 34.67 |
| 微型 g16 | 26.85 | 26.70 | 25.03 | 26.73 | 26.67 | 32.96 |

三個在每一欄都比 v6 好，全部採用（2.28-test8）。真實錄影（手機流程、含累積）：邊緣斜率持平或更好，低溫差室內場景平滑處的細紋 18.6 → 21.5 mK（中量），
和「完整（省電）」v9r 的 21.6 相同；失焦手部錄影的假平台，g32、g16 不比 v9r 多，g48 略多但少於 2.25。

## Detail output (2027-01-01, trial)

Question: can the SR network draw what DDE adds, instead of a filter after it? One network, two outputs: the picture as
before, and the detail to add (switch and strength stay free; the picture fed back as input stays the plain one).

- **Target**: DDE of the true, noise-free scene (`thermal_arch/detail.py`), so nothing has to guess the noise. Two kinds:
  `guided`, the app's own filter (2.30); `laplace`, a local Laplacian filter (less halo beside a hard edge: 0.02 against 0.05).
- **Runs** (`scripts/train_detail.py`, `colab/v9dh`, 8000 steps): `dh`, v9r c3 left alone, heads of one, two and three
  layers for both targets; `dj`, the whole network learns too, to see what leaving it alone costs.
- **To beat**: the app's DDE on the same clips, and on six MAG160 recordings (flicker, detail, texture in calm parts, by eye).
  Only then the other sizes, the exports and the apps.
- **If it wins** (the user, 2027-01-01): it replaces every size's model on phone and desktop (the X3 keeps its own weights, with
  the same output), and the DDE switch becomes a slider, 0 % = off: the detail is multiplied by it, no other model is loaded.
  Native (no network) keeps the present filter, under the same slider. Show the user layouts first. Compare 50 % and 100 %.
- **Stopped at 2000 of 8000 steps (2027-01-01)**: the user saw that DDE makes edges look thicker. Measured on eight recordings: the
  edge itself gets steeper, but a lighter and darker band of 5-19 % of the step lies along it, 38-75 px wide in all (the ×4 picture);
  most of its width comes from the coarse layer. Both targets here have it too, so the target must change before training goes on.
  Less lift where the variance around is large (k²/(k² + var), k .1 fine / .04 coarse): 0-44 px, detail ×1.09-1.44 instead of ×1.10-1.50.
  At 1000 steps the heads were about level with the app's DDE; the one-layer head flickered least.
- **Target chosen by the user's eye (2027-01-01): one-sided smoothing** (side window filter), bands 0-33 px, detail ×1.07-1.46, calm parts
  ×1.04-1.48, flicker ×1.00-1.18 on eight recordings; near black and white less is added, so dark parts are not crushed. Also the app's
  DDE now (`sr_detail.h`, `DetailEnhance.kt`): 3.3 instead of 2.1 ms a frame on the NUC8. Tried and dropped: a limit to the values
  nearby (bands stay), one curve for the whole picture (flicker up to ×2.1), one-sided with less beside edges (too little detail left).
  Run again with it as the only target: `dh` (three heads, network left alone), `dj` (both learn).
- **Corrected the same evening**: on out-of-focus edges the nearest window changes sides from pixel to pixel, and the jumps were drawn
  as jagged lines (in 2.31 too). Part of the detail counted for the one-sided smoothing on hands was these lines (hand ×1.29 → ×1.02;
  nothing else to find there, as the heads had it). Now a pixel lighter than some windows and darker than others stays as it is: jagged
  lines 55-100 % weaker on eleven recordings, the other clips' detail the same within ×0.02, flicker ×1.00-1.08, a little faster.
- **Training on the NUC8 (2027-01-01)**: `nuc/setup.sh` (own conda environment, FLIR aligned + CIDIS), `nuc/train.sh`, `nuc/watch.sh`.
  Found on the way: CIDIS's 700 training pictures are 640×448, so `prepare_thermal_dataset.py --crop 480` skips all of them, on Colab
  too; the networks trained with that line, this trial included, saw FLIR only. Fixed for the next training: `--min-side 448`.
- Step 2000 of 8000, real recordings, against the new DDE: less detail (wheel ×1.19-1.33 against ×1.46), bands as wide, flicker for
  the detail added about even (better on lake, worse on peacock and room). Not ahead yet.
- **Result (8000 steps each, eight recordings, against no DDE; new DDE / `dh` three layers / `dj`)**: detail ×1.07-1.46 / 1.00-1.43 /
  1.03-1.47, bands 0-33 / 0-37 / 0-39 px, calm parts ×1.05-1.48 / 1.08-1.40 / 1.02-1.70, flicker ×1.00-1.18 / 1.00-1.14 / 1.01-1.16.
  `dh` stood still after step 2000 and adds nothing to the out-of-focus hand, nor does `dj`. Neither beats the filter, whose cost is
  1.2 ms more than 2.30's on the NUC8. Not adopted unless the user's eye says otherwise. 2.3 Colab units with the 8000-step runs.
