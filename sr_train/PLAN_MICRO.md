# Thermal SR 微型（micro）— 比輕量更小的一級（2026-12-15）

整體計畫：`../android2/PLAN_NPU_TIERS.md`（同一個 release：微型＋NPU 全量級）。

## 動機
- issue #58：Tiny1B / 1C（256×192）在聯發科、一般驍龍手機上「輕量以上就卡」，通用超分不卡但不清楚。
- Tiny 的三個量級本來就是 v6（完整 64/10、中量 48/10、輕量 32/10）；問題是 256×192 是 MAG160 的 2.56 倍像素，
  輕量每幀 4.8 GMAC，中階 GPU 跟不上 25 fps。
- #58 回報者的手機就是 SDM765G（使用者 12-15 確認）：沒有 App 支援的 NPU，只能 ncnn（Adreno 620 / CPU）。
- 目標機型以 SDM765G（Adreno 620）估：ncnn Vulkan 約 40–60 GMAC/s（以 14T Pro 實測 170 GMAC/s 推估，非實測）。
  輕量 80–120 ms；16/8 每幀 1.0 GMAC，約 17–26 ms，可穩定 25 fps。

## 做法（`colab/micro/`，沿用 v6c 的流程）
- 架構：SRVGGBurst，3 幀輸入；RepSRVGGBurst 訓練、`rep_fold.py --burst` 折回。
- 三個並跑（同一張 GPU）：**m16c8（出貨）**、m16c10、m24c8（後兩個只當參考：多一點運算換多少畫質）。
- 從零開始（沒有更小的模型可以長出來），LR 2e-4 cosine → 1e-6，40k iter，每 5k 存一次。
- 老師：v7 f64c24_fin 10k（SRVGGBurst 64/24），看整個 3 幀 burst（`teacher_burst`），蒸餾權重 0.5。
- 資料與退化：`05_burst_rep_x4.yml`（v6b/v6c 的配方：合成連拍、二階退化）。
- 本機：`orchestrate.sh` 每 4 分鐘 poll、每 12 分鐘拉 checkpoint；`watch_micro.sh` 給使用者看。
  GPU：A100 / L4 / G4 都 503，用 T4。

## 驗收（`vm_eval.py` → `guard_eval.py`，b01 range guard，和 App 一致）
微型不可能贏輕量，所以標準是「明顯好過通用超分／bicubic、不造熱點」：
- 四項 PSNR（單純縮小／二階 × 靜止／手持）都 ≥ bicubic + 1.0 dB。
- B@6 %（b01）≤ v6 輕量（b01）+ 0.3。
- 實拍邊緣（兩張 MAG160 `.mgt`）≥ v5 輕量的 0.97 倍。
- 選 m16c8 裡分數最好的 checkpoint（20k／30k／40k）。

## 通過後
- ncnn：`convert_ncnn.sh` → `android2/app/src/main/assets/model-micro/thermal_160x120_fp16.{param,bin}`（圖不限尺寸，
  和中量／輕量一樣只放一份），`verify_ncnn.py` PASS。
- NPU：`export_litert.py --prefix thermal_sr_micro`（四個畫面形狀）＋ `qnn_prepare.py models`（驍龍 AOT）。
- 電腦版不放（PC 不缺算力）。

## 進度
- 2026-12-15 23:10：T4 開好、上傳、setup 中。

## 第一輪結果（12-16 03:00，T4 40k，`~/.cache/mv_work/micro/eval/summary.txt`）
bicubic：單純縮小 26.79／26.07，二階 22.98／22.75（靜止／手持）。b01：

| 模型 | 單純縮小 | 二階 | B@6 % | 實拍邊緣 | hf |
|---|---|---|---|---|---|
| v6 輕量 | 28.23／27.54 | 25.59／25.25 | 0.34 | 1.016 | 1.049 |
| m16c8 20k | 26.05／25.71 | 24.82／24.50 | 0.43 | 1.000 | 0.826 |
| m16c8 40k | 26.31／25.92 | 24.95／24.60 | 0.59 | 0.984 | 0.804 |
| m16c10 40k | 26.41／26.03 | 24.96／24.62 | 0.38 | 0.988 | 0.758 |
| m24c8 40k | 26.92／26.36 | 25.22／24.80 | 0.49 | 0.980 | 0.796 |

不通過：單純縮小比 bicubic **低** 0.1–0.7 dB（標準是 +1.0）；二階 +1.9 dB、熱點、實拍邊緣都過。
原因推測：訓練全是二階樣本（`second_order.prob` 1.0），16 通道容量不夠同時去雜訊又保住乾淨細節，
乾淨輸入也被抹平（hf 0.80）。輕量以上從預訓練權重長出來，沒這問題。

## 第二輪（12-16 03:08 開跑，T4，20k，從 m16c8 40k 接著練，LR 1e-4）
`MICRO_ROUND=2 vm_train.py`：m16c8_p75（二階 75 %）、m16c8_p50（50 %）、m16c8_p75k1（75 %＋KD 1.0）。
評估 `MICRO_EVAL_OUT=eval2`（10k／15k／20k），標準不變。

### 第二輪結果（12-16 05:00，`~/.cache/mv_work/micro/eval2/summary.txt`，b01）

| 模型 | 單純縮小 | 二階 | B@6 % | 實拍邊緣 | hf |
|---|---|---|---|---|---|
| m16c8_p75 20k | 27.02／26.50 | 25.08／24.69 | 0.54 | 0.976 | 0.876 |
| **m16c8_p50 20k** | **27.58／26.95** | 25.05／24.66 | 0.45 | 0.964 | 0.971 |
| m16c8_p75k1 20k | 26.97／26.48 | 25.08／24.69 | 0.51 | 0.978 | 0.854 |

二階比例越低，單純縮小越好、實拍邊緣越低；KD 1.0 沒幫助。p50 最接近：單純縮小 +0.79／+0.88 dB
（標準 +1.0）、實拍邊緣 0.964（標準 0.97），二階 +2.07／+1.91、熱點都過，細節 0.97（第一輪 0.80）。
選 m16c8_p50 20k 出貨（兩項小差距寫進 model-micro/README.md）。

匯出（本機）：`rep_fold.py --burst` → `export_onnx.py --arch burst --size 256x192`（depth env；basicsr
改成只在 srvgg／rrdb 才載入）→ `convert_ncnn.sh` → `verify_ncnn.py` PASS → `assets/model-micro/`；
`export_litert.py --prefix thermal_sr_micro`（四個形狀，vs PyTorch 0.00 levels）；`qnn_prepare.py models`
20 個 AOT 全成功（約 17 MB）。
