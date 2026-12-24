# PLAN v8 — 讓多幀超分真的用到前幾幀

## 為什麼（2026-12-18 診斷）
- 實拍（`mgt/LibreTherm_20261218_083819.mgt`，手持靜止 0.3 px/幀）：v7 吃真實三幀 vs 目前幀複製三次，
  輸出只差 0.7‰（降噪後輸入）/ 0.8‰（原始輸入），超分本身對 bicubic 是 8.3‰ → 歷史幀幾乎沒被用。
- 合成（CIDIS val 200，`eval_burst.py` 的 `burstdup`）：真實歷史 − 複本歷史只有 +0.00…+0.20 dB → 是訓練設計的問題，不是 domain gap。
- 上限（`mgt/LibreTherm_20261218_085257.mgt`，冷盒子直邊，~200 幀疊成 1/4 px ESF）：MAG160 系統 MTF
  @Nyquist 0.32–0.35、@0.75 cyc/px 0.09–0.12 → 0.5–0.75 cyc/px 有真實細節以疊頻藏在各幀裡，只有多幀撈得回（約 1.5× 解析度）。

## 推測原因 → v8 的改法
| v6/v7 | v8 |
|---|---|
| 歷史是 App 時域降噪（IIR 0.85）之後的畫面，和目前幀大多重複 | 原始幀（`iir_prob: 0`） |
| 不對齊，第一層卷積自己找 0.3–10 px 的位移 | App 的光流估全域位移：整數像素平移（不重新取樣，保留各幀自己的次像素取樣），剩下的小數（−0.5…0.5 px）當 2 個常數平面輸入 |
| 從單幀模型擴充，歷史權重從 0 開始；v5 單幀老師 0.5 | 從 v7 f64c24_fin 擴成 7 通道（新通道小亂數）；兩組：老師 0.5（t05）和不用老師（t0） |

輸入：3 幀 + 2×2 位移平面 = 7 通道，只有第一層變大，手機成本幾乎不變。

## 程式（已完成、本機 CPU 試跑通過）
- `thermal_arch/thermal_v6.py` `synth_burst`：`burst.align`（整數平移 + 位移平面，光流誤差 `flow_noise_px` 0.1；dup/cut 時位移歸零）。
- `options/08_burst_align_x4.yml`：05 + `iir_prob 0`、`align`、`speed_px [0.05, 4.0]`、`border_lr 12`。
- `scripts/expand_burst_input.py`：v7 → 7 通道起點（`~/.cache/mv_work/v8_rep_init_f64c24.pth`）。
- `scripts/eval_burst.py`：`burstdup`（位移平面為 0）、對齊時幀數 = (通道 + 2) / 3。
- `colab/v8/`：v7 流程改 v8；`launch_v8.sh` 一次開 VM（A100 → L4 → T4）、上傳、setup、排訓練、背景開 orchestrator。
  在另一台 Linux 電腦上跑（SSH，`~/.local/bin/colabpt` = Colab CLI + 純文字 keyring），輸出 `~/v8/`。

## 驗收
1. 合成（CIDIS val 200，plain 與 second_order）：v8 − v8_dup ≥ **+0.5 dB 手持**；v8 不低於 v7。
2. 假熱點：`hallucination_check.py --hr` 的 gt_peaks_6 / 10 ≤ v7。
3. 實拍：冷盒子那段，v8 輸出的邊緣 MTF @0.75 cyc/px 明顯高於 v7；走路那段（12-16）不能有殘影。

## App 端（驗收過了才做）
- 超分輸入改原始幀（不經 IIR）；用補幀已在算的 DIS 光流取全域中位數位移 → 整數平移 + 小數平面。
- 歷史在打檔、換增益、場景切換時清空（沿用 `srHistoryReset`）。
- NPU 模型重新匯出（7 通道輸入）。

## 進度
- [x] 診斷（實拍 + 合成 + 系統 MTF）
- [x] 訓練程式 + 本機試跑
- [x] Colab 訓練（t05、t0，各 20k；L4，12-18 10:43）
- [x] 驗收 1–3（12-18，見下）
- [x] 選定模型：**t0**（12-18 使用者決定）
- [x] A1（12-18，`~/.cache/mv_work/v8/export/`，verify PASS）匯出 ncnn fp16（`export_onnx.py --arch burst` → pnnx → `verify_ncnn.py`），輸入 blob 改名 `aligned` 讓 App 分得出 v8（7 通道 = 3 幀 + 4 個位移平面）
- [x] A2（12-18）`export_litert.py --pth … --aligned --model-name v8`：160×120 / 120×160 與 PyTorch 差 0 階；兩個 .json 都寫 "model": "v8"（直放的 120×160 原本沒有 json，會被當成 v7）；`qnn_prepare.py models --model …` 五種驍龍都編譯成功。測試 APK v8test2 內建 v8（v7 備份在 `sr_train/models/v7/`，git 忽略）。
  實拍 135402（電梯門反射）：v8 邊緣 +6%、平坦區閃爍 3.9‰ vs v7 3.2‰；移動時門縫（前景）被抹掉 → 整體平移對不上視差，要根治需分區對齊或重訓。
- [ ] （原 A2）匯出 LiteRT fp32（`export_litert.py --pth`，160×120 / 120×160）＋ `qnn_prepare.py models`（驍龍 AOT）；MediaTek 走 LiteRT
- [x] A3a 對齊雛形 `scripts/v8_shift.py`（12-18）：1/4 解析度整數搜尋 ±4（= ±16 px）→ 三層 Lucas–Kanade（dx, dy, 亮度偏移 c；Huber 0.03）。
  合成（120 對，已知答案）：誤差平均 0.16 px（DIS 0.23），對齊殘差 38.1‰ 比「答案」39.7‰ 還低（旋轉 / 移動物體下答案不是最佳平移）。
  實拍：靜止兩段與 DIS 差 0.05 px；走路那段殘差 LK 21.3‰ / DIS 21.7‰，22/314 對拒絕（位移 > 16 px 或畫面太平 → 該幀不用歷史）。
  t0 冷盒子：DIS 對齊 MTF@0.75 0.364、歷史影響 2.60‰；LK 0.363、2.59‰ → 等效。
- [x] A3b（12-18，分支 feat/v8-app，未 commit）`cpp/v8_align.h`（與 numpy 一致到 1e-5 px；PC 1.8 ms / 幀，兩個歷史幀）；
  ncnn_upscaler.cpp：nativeRun / nativePrepNhwc 加 `aligned`；NcnnUpscaler 認輸入 blob `aligned`（frames = (c+2)/3）；
  NPU 模型名不是 v8 就不配對（ncnn only）；ViewModel 與回放都另存原始幀歷史，v8 吃原始幀；DDE 開時 v8 單幀。
  測試用模型包：`~/.cache/mv_work/v8/ship/thermal_sr_v8_t0.zip`（抽屜「Load SR model (.zip)…」）。
- 原 A3 說明：v8 歷史改存原始幀（`raw`，不經 IIR / DDE）；C++ 全域平移估計（金字塔 Lucas–Kanade，整數 + 小數）；ncnn 與 NPU 兩條路都填 7 通道；先用 eval 驗證位移的正負號跟訓練一致
- [x] A3c 手機實測（12-18 16:14，v8test2）：SR NPU v8 net 20.3 ms、對齊（pre）3.9 ms、15.2 fps 不掉幀、3.7 W。
  實拍 161441（同場景、正常幀率）：v8 邊緣 +8%（33.6 vs 31.0‰/px），平坦區閃爍 +25%（6.6 vs 5.3‰），移動時門縫不再被抹掉，
  但平坦區有明顯紋理（v7 吃 IIR 累積多幀，比 3 幀乾淨）→ v8 是取捨，不是全面勝出。
- [x] v8b（12-18 17:20，Colab L4 ~2 CU，`colab/v8b/`，`options/09_burst5_align_x4.yml`，起點 `expand_v8_frames.py`）：f5（5 幀）、f4（4 幀），各 20k。
  合成（09 退化，同一 run 內 歷史 − 複本）：二次退化 靜止 t0 +0.82 / f4 +0.99 / f5 +1.10，手持 +0.79 / +0.93 / +0.95；一般 靜止 +0.44 / +0.54 / +0.68，手持 +0.18 / +0.19 / +0.12。
  假熱點 gt_peaks 6/10（二次退化）：t0 6.78/1.09｜6.57/0.99，f4 6.12/0.96｜4.71/0.62，f5 7.19/1.07｜5.91/0.66 — 都遠低於 v7。
  實拍 161441：閃爍 v7 5.58‰、t0 6.64、f4 6.58、f5 6.55；邊緣 32.6 / 35.3 / 36.0 / 35.6 → **多幀沒有把閃爍壓下來**，只是邊緣略好。
- [x] v8c（12-18 20:00，Colab T4 ~2.4 CU，`colab/v8c/`，`options/10_burst_iirch_x4.yml`，`expand_v8_frames.py --iir`）：輸入 [App 的 IIR 目前幀（也是 skip）, N 張對齊原始幀, 位移平面]；c3（N=3，8 通道）、c5（N=5，14 通道）。
  實拍 161441：閃爍 v7 5.58‰ / t0 6.64 / **c3 6.00** / c5 5.96；邊緣 32.6 / 35.3 / **34.7** / 34.5；走動歷史改動 t0 0.50% / c3 0.51% / c5 0.81%。
  合成（opt 10，歷史 − 複本）：二次退化 c3 +0.68 / +0.67，c5 +0.99 / +0.94；一般 c3 +0.25 / +0.05，c5 +0.41 / +0.06。gt_peaks 6/10：c3 7.28/1.04｜7.00/1.06，c5 6.13/0.94｜4.96/0.72（opt 10 的 bicubic 基準是 IIR 幀，dB 不能跟 v8/v8b 直接比）。
  → c3 = v8 系列最佳取捨：閃爍差距收回約 60 %，銳利度保留大部分；c5 沒有更好、殘影較多。App 端（8 通道、IIR 幀來源、匯出）尚未做。
- [x] v8c App 端（12-18，使用者：「c3效果很好 直接打包進去」）：ncnn 輸入名 `aligned_iir`（frames = (C+1)/3）、`NcnnUpscaler.iirLead`、native 模式 0/1/2（2 = IIR 幀在前、不對齊）、即時畫面餵 `p.dn`、回放餵 `field`；開 DDE 時單幀（IIR 通道 = DDE 畫面）。NPU json "model": "v8c"，和 ncnn 種類不符就只用 ncnn。匯出：ncnn verify PASS、LiteRT 與 PyTorch 差 0 階。
- [x] 模型封存（使用者：「歷次訓練的模型都留下來 並且紀錄一下」）：`models/archive/`（git 忽略，413 MB，SHA256SUMS）＋ `MODEL_HISTORY.md`。
- [x] B Tiny（12-19，`colab/v8t/`，T4 ~2 CU）：v8c 的 v6 大小 t64 / t48；t64 上線 256×192（ncnn verify PASS）。結果、缺點（無歷史幀時假熱點 ×2）見 MODEL_HISTORY.md。
- [ ] A4 換掉 160×120 的 v7（ncnn + NPU），Tiny 照舊 v6；手機實測（速度、殘影、打檔後歷史清空）
- [ ] B Tiny 版 v8：t0 太大（256×192 在天璣 NPU 約 55 ms > 40 ms），另訓 v6 大小的 v8（起點 v6 擴 7 通道）；Tiny 的模組時域降噪會讓前後幀相似，v8 開啟時可能要自動關掉模組降噪

## 驗收結果（12-18）
1. 多幀增益（真實歷史 − 複本，dB）：t0 一般 靜止 +0.44 / 手持 +0.12 ✗、二次退化 +0.82 / +0.76；t05 +0.24 / +0.17、+0.48 / +0.47（v7：+0.05 / +0.00、+0.20 / +0.12）。
   對 bicubic：v7 +3.22 / +3.27（05 退化）；t0 +4.10 / +4.34、t05 +3.80 / +4.08（08 退化，二次退化鏈）。
2. 假熱點 gt_peaks 6 / 10（越少越好，門檻 ≤ v7）：
   - 單幀（CIDIS 200）：v7 14.16 / 1.85；t0 14.09 / 1.62 ✓；t05 12.37 / 1.65 ✓
   - 三幀（二次退化，靜止｜手持）：v7 9.96 / 1.58｜11.17 / 2.08；t0 8.17 / 1.08｜8.56 / 1.26 ✓；t05 6.41 / 0.95｜6.89 / 1.09 ✓
3. 實拍：冷盒子 MTF@0.75 v7 0.290、t0 0.364、t05 0.327（單幀複本 t0_dup 0.359 → 多半是單幀變銳）；歷史影響 v7 0.46‰、t0 2.6‰、t05 1.1‰。
   走路那段（252 幀）歷史改動 > 0.05 的像素：v7 0.45%、t0 4.1%、t05 0.59%；放大最壞幀：v8 沒有重影（差異是降噪與邊緣），v7 在 t=451 反而有水平殘影條紋（IIR 歷史）。
- [ ] App 端

## v8h（2026-12-24）：t64 補練「沒有歷史」的情況

- 起因：t64 沒有歷史畫面時，假熱點是有歷史時的兩倍多；打檔後的第一格連 IIR 畫面都是原始的，訓練時從沒出現過。
- 作法：從 v8t t64 微調 12k（`colab/v8h`，NUC8 + T4，約 50 分鐘）；`dup_prob` 0.35，其中 `fresh_prob` 0.6 連 IIR 通道也用原始畫面。h 無老師，hk 以 v8c c3（吃整個 burst）當老師。
- 合成（CIDIS val 80，second_order；gt_peaks 6 %，靜止／手持）：

| | t64 | h | **hk** |
|---|---|---|---|
| 有歷史 | 9.61 / 7.99 | 8.97 / 8.26 | **8.14 / 7.09** |
| 打檔後第一格（`burstfresh`） | 24.36 / 20.81 | 16.80 / 13.38 | **15.15 / 11.70** |
| PSNR 有歷史 | 26.06 / 25.85 | 26.05 / 25.85 | 26.07 / 25.85 |

- 實拍 161441：閃爍 t64 6.41、h 6.44、hk 6.27‰；邊緣 34.8、34.4、34.2‰/px。→ 採用 **hk**，接著做 a16w8 QAT（`colab/qat/launch_qat.sh`）。
