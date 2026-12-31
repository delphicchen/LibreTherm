# 熱像超分模型歷史（MODEL_HISTORY）

歷次訓練出來的超分（SR）模型，依世代列出：做了什麼、怎麼訓練、評估結果、有沒有上線。
權重檔在 `sr_train/models/archive/`（本機，git 忽略，太大不進版控；`SHA256SUMS` 為完整清單）。
**已上線的版本**另外都在 git tag 的 `android2/app/src/main/assets/{model*,npu}/` 裡，可用
`git show <tag>:<路徑> > 檔名` 取回。更細的過程與數據在各世代的 `PLAN_*.md`。
中間 checkpoint 與評估紀錄留在 `~/.cache/mv_work/<世代>/`。

PSNR 與假熱點（`gt_peaks` 6%/10%，越少越好）都在 CIDIS 驗證集上算；不同世代的模擬設定不同，
**只有同一行、同一次評估裡的數字可以直接比較**。

| 世代 | 日期 | 上線 | 輸入 | 一句話 |
|---|---|---|---|---|
| v4 | ≤ 2026-11 | 2.9 以前 | 1 幀 | Real-ESRGAN SRVGG 微調；`sr-models` release 的 `thermal_ncnn_256x192.zip` v1 即 v4 |
| v5 | 11-14 | android-v2.10 | 1 幀 | RRDB 老師蒸餾 + RepSRVGG，三種大小（完整/中量 48/輕量 32） |
| v6 | 12-03 | android-v2.13（v6b 2.13.1、r1 b10 2.13.2） | 3 幀（IIR+DDE 後） | 多幀輸入，訓練時模擬 App 的 IIR；Tiny 的所有大小至今仍用 v6 |
| v6c | 12-13 | 否 | 3 幀 | v7 當老師重訓三種大小：+0.01…+0.12 dB，未達 +0.1 dB 門檻 |
| v7 | 12-10 | android-v2.16（NPU）、2.17.10（160×120 GPU/CPU 完整） | 3 幀（IIR+DDE 後） | 加大到 f64c24，40k + 10k cosine 收尾；比 v6 +0.44/+0.36 dB |
| micro | 12-15 | android-v2.17.19 | 3 幀 | 16/8 超小型，給沒有 NPU 的中低階手機；v7 當老師，從頭訓練 |
| v8 | 12-18 | 否 | 3 張對齊原始幀 + 位移平面 | 真正用到歷史（v7 幾乎不用）；邊緣 +8% 但閃爍 +19% |
| v8b | 12-18 | 否 | 4/5 張對齊原始幀 + 位移平面 | 多加幀數，實拍閃爍沒有改善 |
| **v8c** | 12-18 | **c3：android-v2.17.24（160×120，GPU/CPU + NPU）** | IIR 目前幀 + 3 張對齊原始幀 + 位移平面 | IIR 壓雜訊、原始幀給細節：邊緣 +6%、閃爍只多 +7.5% |
| **v8c Tiny** | 12-19 | **t64：android-v2.17.24（256×192 完整，GPU/CPU + NPU）** | 同 v8c | v6 大小（10 層）的 v8c，給所有 256×192 相機 |
| **v9** | 12-27 | **android-v2.26（c3：160×120；t64：其他尺寸與「精簡」）** | v8c + 累積平均畫面 16 面 + 1 − 1/n | 網路看得到 App 的累積平均：手持 +0.5、平移 +0.3 dB；實拍邊緣 +5 %，直線不再畫成雙線 |
| **v9s** | 12-29 | **android-v2.27（取代 v9，同樣的檔案）** | 同 v9 | 失焦的邊緣不再出現平帶；清楚的邊緣稍柔 |
| **v9r** | 12-29 | **android-v2.28 測試版（取代 v9s，同樣的檔案）** | 同 v9 | 用接近真實鏡頭的模糊加練：平帶比 v9s 再少，細節量約少 5 % |

## v5（2026-11-14，PLAN_V5.md）
- RRDBNet 64/23 老師（`teachers/teacher_v5_rrdb_ema_fp16.pth`，之後 v6、v7、v8 t05 都用它），學生 RepSRVGG，訓練完 fold 成 SRVGG。
- PSNR v4→v5：完整 30.54→30.71、中量 30.38→30.49、輕量 30.10→30.22。每幀假熱點：完整 22.4→21.3、中量 28.35→24.0、輕量 23.3→19.0。
- 封存：`v5/thermal_sr_v5_progress.zip`（老師 30k、學生 60k）、三個 ncnn zip；已上線的 ncnn 也在 git 的 `sr_train/models/v5/`。

## v6（2026-12-03，PLAN_V6.md）
- 3 幀（目前、t−1、t−2），用 App 顯示的畫面（IIR + DDE 之後），以目前幀的範圍正規化；skip 只取目前幀；ncnn 輸入名 `frames`。
- v6b（2.13.1）比較銳利（p75）；r1 b10（2.13.2）。
- 封存：`v6/` 三個 ncnn zip（訓練用 .pth 沒有保留下來；已上線的檔案在 tag android-v2.13*）。

## v6c（2026-12-13，PLAN_V6C.md）— 未上線
- 以 v7 當老師重訓完整/中量/輕量：比 v6 只多 +0.01…+0.12 dB，限制在學生的容量而不是老師。
- 封存：`v6c/v6c_{full,medium,lite}_20000.pth`。

## v7（2026-12-10，PLAN_V7.md）
- 三種寬深試驗：f64c24、f80c16、f96c12，各 40k，再 10k cosine 收尾（`_fin`）。上線 f64c24_fin 10k。
- NPU（天璣）22.1 ms；比 v6：一般 +0.44/+0.36 dB，二次退化 +0.37/+0.26 dB。
- 封存：`v7/` 三種的 40k 與 fin 10k，以及上線用的 folded（`..._SHIPPED.pth`）。

## micro（2026-12-15，PLAN_MICRO.md）
- 16 通道 / 8 層，從頭訓練、v7 當老師；試驗 m16c8、m16c10、m24c8（40k）與 m16c8 p50/p75/p75k1（20k）。上線 p50 20k。
- 封存：`micro/` 各試驗最後一個 checkpoint 與上線用的 folded。

## v8 / v8b / v8c（2026-12-18，PLAN_V8.md）
診斷：v7 的前兩幀對輸出影響只有 0.46–0.7‰（等於沒用）；原因是 IIR 後的歷史幀幾乎重複、沒對齊、又從單幀模型暖啟動。
量到 MAG160 系統 MTF@0.75 週期/像素 ≈ 0.1，代表多幀確實有真實細節可以撈。

- **v8**：輸入改成原始幀，App 用整體平移（整數 + 次像素，`v8_align.h`）先對齊，次像素餘數當成位移平面；t0 不用老師，t05 用 v5 老師 0.5。t0 勝出。
- **v8b**：4 幀（f4）、5 幀（f5），從 t0 擴充；合成增益上升，但實拍閃爍不變。
- **v8c**：通道 0 加入 App 的 IIR 降噪目前幀（同時是 skip），c3 = 3 幀、c5 = 5 幀。c5 沒有更好、殘影較多。

實拍（161441 電梯門錄影，14.4 fps）：

| 模型 | 平坦區閃爍 | 邊緣銳利度 | 走動時歷史改動的像素 |
|---|---|---|---|
| v7 | 5.58‰ | 32.6 | — |
| v8 t0 | 6.64‰ | 35.3 | 0.50% |
| v8b f4 / f5 | 6.58 / 6.55‰ | 36.0 / 35.6 | 0.65 / 0.71% |
| **v8c c3** | **6.00‰** | **34.7** | **0.51%** |
| v8c c5 | 5.96‰ | 34.5 | 0.81% |

- 假熱點：v8 系列吃真實歷史時都比吃複本少，也不高於 v7（細節見 PLAN_V8.md）。
- 封存：`v8/`、`v8b/`、`v8c/` 各自的訓練檔（含 EMA）與 folded（App 用的形式）。

## v8c Tiny（2026-12-19，PLAN_V8.md B）
- c3 的輸入方式，縮成 Tiny 目前用的 v6 大小：10 層、寬 64（t64）與 48（t48），從 v6 完整／中量暖啟動（`expand_v8_frames.py --v6 --iir`），不用老師，20k，Colab T4。上線 t64。
- **套用依據是解析度**：所有 256×192（直放 192×256）的相機都用它（Tiny1C、Tiny1B、TC001 等）；中量／輕量／微型仍是 v6。
- 合成（opt 10，起點 = v6 權重吃 IIR 幀）：二次退化 靜止 v6 +2.68 → t64 +3.13 dB，手持 +2.68 → +3.23；一般 +1.87 → +2.00、+1.84 → +2.05。
  假熱點 6/10：v6 起點 11.21/2.44｜10.28/2.28 → t64 10.59/1.97｜8.95/1.56。
- 實拍（MAG160 錄影當容量參考，非 Tiny 實機）：閃爍 t64 6.41‰（c3 6.00、v7 5.58），邊緣 34.8（c3 34.7），走動歷史改動 0.37%。
- **缺點**：沒有歷史幀時（串流開始、打檔後、對齊被拒絕的前幾幀）t64 的假熱點約是 v6 的 2 倍（t64_dup 23.70/6.29 vs v6 起點 11.21/2.44）；c3 在同樣情況與 v6 相當。只影響少數幀。
- 手機成本：對齊在 256×192 估計約 8–10 ms（160×120 實測 3.9 ms），看 Debug 的 `pre` 確認。
- 封存：`v8t/`（訓練檔、folded、完整訓練 log、loss 曲線）。

## v8c 量化 a16w8（2026-12-23）

- int16 運算＋int8 權重，由 v8c c3／t64 在 Colab 微調 8000 步（`colab/qat/`、`scripts/export_qat.py`）；前兩層各拆成兩個卷積。android-v2.18 起聯發科 NPU 預設使用。
- 與 fp32 相比（真實 MAG160 畫面，滿階 255）：平均 0.18 階，最大 5.7（160×120）／13.7（256×192，補邊畫面）；未微調為 0.48／18.7。閃爍不變。14T Pro：23 → 19 ms。
- 全 8 位元（a8w8）平均 1.5–1.7 階，淘汰。AI 對齊直接轉換，不需微調。

## 中量／輕量／微型量化 a16w8（2026-12-24）

- 由已上線的 v6 中量、輕量與 micro 在 Colab T4 微調 8000 步（同 v8c 的做法，輸入為 v6 的 3 幀）。
- 與 fp32 相比（真實 MAG160 畫面，6 格，直放橫放與兩種解析度）：平均 中量 0.08、輕量 0.10、微型 0.14 階；最大 4.0／8.5／6.2。256×192 為補邊畫面。
- Snapdragon：完整、中量、輕量的 a16w8 可對 5 款晶片 AOT 編譯，整張圖都在 NPU；AI 對齊有兩層會留在 CPU，維持 fp32。
- **CPU 用的全 int8（a8，頭尾兩層浮點）不採用**：真實畫面平均差 0.9–1.0 階、最大 23–42，粗糙度 +28–33%；x86 上 LiteRT 的 int8 比 fp32 慢約 2 倍（輕量 35 → 82 ms，4 執行緒）。ARM 未量。

## 320×240 通用 NPU 檔（2026-12-24）

- 不是新模型：完整（t64）、中量、輕量、微型換成 320×240／240×320 匯出（`scripts/export_canvas.py`），fp32 與 a16w8 都有。
- 沒有專用尺寸、又不超過 320×240 的畫面放在左上角，右邊和下邊鏡射 16 px，算完裁回（`NpuCanvas.kt`、`LiteRtSr.run`）。
- 206×154（MAG160 錄影縮放）與直接算相比：畫面內部 fp32 完全相同；a16w8 平均 0.11–0.20 階、內部最大 4.7；差異集中在補邊的兩條邊，全畫面平均約 0.05 階。鏡射後的邊緣比原尺寸直接算略準（以更大的完整畫面為準，邊緣誤差 0.95 vs 1.11 階）；整塊補零則很差（14.3 階）。
- Snapdragon：60 個檔都編成單一 NPU 運算。改以 xz 打包（同一模型的各尺寸放一起，`qnn_prepare.py pack`）：185 個檔 430 → 82 MB。

### 384×288 畫布（2026-12-29，2.28-test2）

- Thermal Master X3（384×288）放不進 320×240，NPU 和 LiteRT GPU 引擎都用不到，只剩 ncnn。完整（v9r 的 t64）、中量、輕量、微型再匯出 384×288／288×384，權重不變；介於兩者之間的畫面也用它。
- a16w8 對 fp32（真實 MAG160 畫面補邊）平均：完整 0.27、中量 0.07、輕量 0.09、微型 0.13 階，最大 5.5。Snapdragon 5 款晶片都編得過（微型除外，不放）。手機上的速度未量。

### 384×288 只留網路本體（2026-12-29，2.28-test3）

- 權重不變，`scripts/export_core.py`：最後的像素重排和「加回原圖」移到 App 的 CPU（`npu_io.cpp`），PReLU 由 4 個運算改成 2 個。NPU 不必再處理 1536×1152 的 int16 圖。
- 改寫前後差 1e-6 以內；a16w8 對 fp32 平均：完整 0.018、輕量 0.016 階。Snapdragon 檔小到原本的 1/3～1/2，60 個都是單一 NPU 運算。手機上的速度未量。

### X3 專用版（2026-12-29，2.28-test4：X3 的中量與輕量）

- `colab/v9x3/`、`train_v9.py --x3`：48 寬與 32 寬，輸入同 v9（含累積畫面）；訓練畫面改成 X3 那種相機處理過的 8-bit 灰階、低雜訊。起點是 v8t t48 與 v6c 輕量。各 12000 步。
- 大於 320×240、384×288 以內的畫面才用，檔名 `thermal_384x288_fp16`（`model-medium/`、`model-lite/`）；其他相機的中量、輕量不變。
- 模擬的 X3 畫面（`scripts/cmp_x3.py`），PSNR dB／平滑區的假紋理（階）：

| | 手持，60–250 階 | 手持，20–60 階 | 靜止，20–60 階 | 稍失焦 | 很失焦 |
|---|---|---|---|---|---|
| 完整（v9r t64） | 27.31／1.41 | 27.54／1.48 | 27.18／1.65 | 32.47／0.96 | 36.88／0.83 |
| 中量（v6） | 26.49／1.50 | 26.53／1.58 | 26.41／1.73 | 31.34／1.23 | 34.59／1.10 |
| **X3 中量 x48** | **27.04／1.45** | **27.32／1.51** | **26.92／1.73** | **32.64／0.98** | **37.30／0.83** |
| 輕量（v6） | 26.39／1.54 | 26.38／1.62 | 26.29／1.80 | 31.18／1.27 | 34.49／1.13 |
| **X3 輕量 x32** | **26.68／1.52** | **26.89／1.59** | **26.61／1.77** | **32.13／1.05** | **36.92／0.89** |

- 雜訊與鏡頭模糊是估計值，沒有 X3 實拍可量；平滑區的假刮痕只略減。量化、匯出與 Snapdragon 編譯：`colab/v9x3/app_files.sh`。封存 `v9x3/`、`v9x3_qat/`。

### X3 專用版第二輪（2026-12-30，2.28-test5）

- #104 的 X3 原始錄影（300 張）量到：相機自己先銳化，邊緣寬 1～1.75 px、旁邊凹陷中位數 5 %，平坦處雜訊 0.38 階、邊緣旁 1.6 階。訓練畫面加上這種銳化（`thermal_v9.camera_sharpen`、`train_v9.py --x3sharp`，數值用 `scripts/x3_like.py` 對照；邊緣旁的雜訊與凹陷仍比實拍強），接著 test4 的權重再練 8000 步（`colab/v9x4/`）。錄影本身不進訓練。
- 全新權重在銳化過的模擬畫面好 0.5～2.6 dB，但實拍上邊緣旁的顆粒較明顯、細節對比低約 15 %，所以上線用**新舊各半**（`mix`，`scripts/mix_pth.py` 的做法）。
- 沒銳化的模擬畫面（PSNR dB，欄位同上表）：中量 27.05／27.31／26.97／32.93／37.19，輕量 26.77／26.94／26.74／32.39／36.78；和 test4 比 −0.14～+0.32。實拍：電線旁黑邊變窄、輕量的階梯變少，平滑區假紋理一樣少（0.2 階）；細節對比低約 8 %。
- 封存 `v9x4/`（`*_50.pth` 上線、`*_8000.pth` 全新）、`v9x4_qat/`。

## v8h：t64 重訓（2026-12-24，PLAN_V8.md）

- t64 接著訓練 12k 步，60 % 的「沒有歷史」樣本（`fresh_prob`）、c3 當老師（`colab/v8h/`，上線 `hk`）。打檔後第一格的假熱點少約四成；實拍閃爍 6.41 → 6.27‰，邊緣 34.8 → 34.2。
- 量化（`v8h_qat/t64h_a16.pth`，8000 步）：與 fp32 相比，真實 MAG160 畫面平均 0.18–0.19 階，最大 18.1（192×256，補邊畫面）。
- 電腦版 AMD NPU 用的 ONNX（`scripts/export_onnx_a16w8.py`，同一份權重，PReLU 改寫成 Max）：與 fp32 相比平均 0.33 階、最大 6.3；每層只用一個權重刻度的備用版平均 0.66、最大 21。還沒在 NPU 上跑過。
- 取代所有 t64 檔；另有 160×120／120×160 的 `thermal_sr_light_*`，給 160×120 相機的「完整（省電）」（c3 仍是預設）。
- ncnn 的 .bin 由 `scripts/pth_into_ncnn.py` 直接寫入（同一張圖；fp16 四捨五入，pnnx 是捨去）。

## v9（2026-12-27，PLAN_V9.md）
- 輸入 25 面：v8c 的 8 面 + App 累積平均的畫面（對齊到目前這幀、減去放大的目前幀，4×4 重排成 16 面）+ `1 − 1/n`。新的 17 面從 0 權重開始訓練，
  所以起點就是 2.25 的畫面；累積迴圈照 App 跑（`thermal_arch/thermal_v9.py`）。ncnn 輸入名 `aligned_iir_state`。
- Colab A100 三個模型各 10k 步（`colab/v9/`）；上線 c3 k80 與 t64 k80（平均保留 0.8），c3 k60 只封存。數字與實拍結果在 PLAN_V9.md。
- 量化（`scripts/qat_v9.py`，NUC8 上 1200 步；`v9_qat/`）：真實輸入上與 fp32 相比平均 0.21–0.27 階；放進累積迴圈連跑 60 幀，誤差不累積（約 0.15 階）。
- 電腦版仍用 v8c（`android2/desktop/models/v8c/`）。

## v9s（2026-12-29，PLAN_V9.md「失焦的邊緣」）
- 架構、輸入與 v9 相同，速度不變。`v9s` = v9 與失焦微調（`--defocus 0.3`，Colab T4，6000 步）的權重各半（`scripts/mix_pth.py`）。
- 出現平帶的邊緣（近拍的手，中等模糊）：v9 17.4 % → 0.5 %；輕量版 13.6 % → 0.6 %。清楚的邊緣只變寬一點（街景 1.12 → 1.25 感測器像素，
  相機原始 1.62；只用微調的模型是 1.38）。合成測試 still/hand/pan/object 與 v9 相差 0.04 dB 以內，失焦那組 +0.7 到 +1.3 dB。
- 封存 `v9s/`（兩個混合模型、三個微調模型）與 `v9s_qat/`。
- **v9r**（12-29，2.28）：失焦微調 d30 與真實鏡頭模糊微調（`--optics`，h45、h60）的混合，比例與分數見 `PLAN_V9.md`。封存 `v9r/`、`v9r_qat/`。

## v9g：中量、輕量、微型的通用版（2026-12-31，2.28-test8，PLAN_V9.md「v9g」）

- 所有檔位統一成 v9 的輸入（25 面，含累積畫面）與同一條程式路徑；每檔一套權重給所有相機。Thermal Master X3 保留自己的中量／輕量權重（`v9x4`），輸入與圖相同。
- 起點：v8t t48、v6c 輕量、2.17.19 的 micro（第一層補成 25 面）。Colab T4：g48、g32 各 12000 步，g16 16000 步，鏡頭模糊佔一半（`colab/v9g/`）。
- 模擬畫面對 v6：中量 +0.20～+2.07 dB、輕量 +0.05～+1.88 dB、微型 +0.24～+2.16 dB，失焦進步最多，平移最少；表在 PLAN_V9.md。
- 量化 a16w8 各 1200 步，與 fp32 平均差 0.15～0.21 階。NPU 檔：160×120、256×192、320×240 直橫共 6 種 ×3，微型另有 384×288（只留網路本體）；中量、輕量各編 5 款 Snapdragon。
- 桌面版 0.3.24 起用同一套（`android2/desktop/models/v9`），AMD NPU 的 int8 由 `v9r_qat/t64_v9_a16.pth` 匯出。
- c3 與 t64 在同一組畫面上差 0.15～0.8 dB，160×120 的「完整」保留 c3。
- 封存 `v9g/`、`v9g_qat/`。

## 評估圖與紀錄
每個世代的 `eval/` 子資料夾：實拍對照圖（`cmp_*.jpg`）、合成評估與假熱點 log、Colab 狀態紀錄（`colab_status.log`）、
v8 系列的 loss 曲線（`loss.png`）。`v8/diagnostic/` 是多幀診斷（歷史影響、MTF、殘影）的圖與數據，`v8/scripts/` 是產生它們的腳本。

## 技術名稱（v8 系列）
**因果式、顯式運動補償的多幀超解析**（causal, motion-compensated multi-frame super-resolution），
學術上屬於 **burst super-resolution**（連拍超解析），也可歸在 video super-resolution 底下。

> LibreTherm v8c 使用因果式多幀超解析（causal burst super-resolution）：以金字塔 Lucas–Kanade 做整體平移配準，
> 保留原始次像素取樣並以位移量作為網路條件輸入，另結合時域遞迴降噪幀作為參考。

| 做法 | 標準名詞 |
|---|---|
| 多張低解析幀合成一張高解析 | Multi-Frame Super-Resolution（MFSR） |
| 靠手持的自然微晃取得次像素錯位 | Handheld burst SR（Wronski et al., SIGGRAPH 2019；Pixel「Super Res Zoom」同原理） |
| 只用目前與過去的幀，不增加延遲 | Causal / online video SR |
| 先估位移再對齊 | Explicit motion compensation（顯式運動補償） |
| 整張畫面一個平移量，金字塔 LK 估計 | Global translational registration（pyramidal Lucas–Kanade） |
| 只做整數像素搬移、不重取樣，小數位移當輸入通道 | 接近傳統 shift-and-add；sub-pixel offset conditioning |
| 固定看最近 3 幀 | Sliding-window 架構（EDVR、TDAN 一類） |
| v8c 加入 IIR 長時間累積的降噪幀 | Recurrent 元素（BasicVSR、FRVSR 一類）→ sliding-window + recurrent 參考的混合式 |

限制：只估整體平移、不是逐像素光流，畫面中物體各自移動或有視差時（例：電梯門縫與門上的反射），那一區的多幀效果會變弱。

## 封存檔案（SHA-256 前 16 碼；完整值與評估檔見 `models/archive/SHA256SUMS`）

| 檔案 | SHA-256 |
|---|---|
| `micro/micro_m16c10_40000.pth` | `22819430d2e291a4` |
| `micro/micro_m16c8_40000.pth` | `73d85e8c7584f89b` |
| `micro/micro_m16c8_p50_20000.pth` | `a2b46a8025633db7` |
| `micro/micro_m16c8_p75_20000.pth` | `f806839dfbbca3f9` |
| `micro/micro_m16c8_p75k1_20000.pth` | `425e35a9caf5a435` |
| `micro/micro_m24c8_40000.pth` | `65777f686c61cce4` |
| `micro/micro_p50_20k_folded_SHIPPED.pth` | `ff312deb4819f905` |
| `teachers/teacher_v5_rrdb_ema_fp16.pth` | `8eb97698da62d9bb` |
| `v5/thermal_ncnn_v5_lite32.zip` | `5651d0a4ada587ff` |
| `v5/thermal_ncnn_v5_medium48.zip` | `6bb5217f28e5813f` |
| `v5/thermal_ncnn_v5.zip` | `206ffecc1d9d8add` |
| `v5/thermal_sr_v5_progress.zip` | `99fab53370efb755` |
| `v6c/v6c_full_20000.pth` | `c1ed60c407dae4f2` |
| `v6c/v6c_lite_20000.pth` | `d50d410efaa09964` |
| `v6c/v6c_medium_20000.pth` | `6ef1bf281e65f2a5` |
| `v6/thermal_ncnn_v6_lite32.zip` | `eed66f15e3bc9cee` |
| `v6/thermal_ncnn_v6_medium48.zip` | `279ca5dca361f745` |
| `v6/thermal_ncnn_v6.zip` | `18118018ae36219f` |
| `v7/v7_f64c24_40000.pth` | `96c569e46e2ce237` |
| `v7/v7_f64c24_fin_10000_folded_SHIPPED.pth` | `b47603ee488a6e68` |
| `v7/v7_f64c24_fin_10000.pth` | `b0586bdc8ba35638` |
| `v7/v7_f80c16_40000.pth` | `de3dd3cff2b0b632` |
| `v7/v7_f80c16_fin_10000.pth` | `ca0fa95dc126cace` |
| `v7/v7_f96c12_40000.pth` | `5414568de65ff3be` |
| `v7/v7_f96c12_fin_10000.pth` | `b803389615093b9b` |
| `v8b/v8b_f4_20000_folded.pth` | `9361b7b9fc1d34dc` |
| `v8b/v8b_f4_20000.pth` | `bf2934c0796f2e3b` |
| `v8b/v8b_f5_20000_folded.pth` | `fd61cc6d8dac99ca` |
| `v8b/v8b_f5_20000.pth` | `df9c09db91839cbd` |
| `v8c/v8c_c3_20000_folded.pth` | `99ee9ce2158b181f` |
| `v8c/v8c_c3_20000.pth` | `024d333ee5ebea0a` |
| `v8c/v8c_c5_20000_folded.pth` | `3fd687b03d322094` |
| `v8c/v8c_c5_20000.pth` | `f81862c92f597227` |
| `v8t/v8t_t48_20000_folded.pth` | `a3b70e715a5ef5ad` |
| `v8t/v8t_t48_20000.pth` | `e4fed94f07d72109` |
| `v8t/v8t_t64_20000_folded.pth` | `40b8d983502d8cbf` |
| `v8t/v8t_t64_20000.pth` | `bd2b5f97a80c146b` |
| `v8/v8_t0_20000_folded.pth` | `48b05f6237d45ee3` |
| `v8/v8_t0_20000.pth` | `a9ba78acb7fb0ecb` |
| `v8/v8_t05_20000_folded.pth` | `96a44b3f9740a03f` |
| `v8/v8_t05_20000.pth` | `79faee0b0b92621c` |
| `v8c_qat/c3_qat_a16w8.tflite` | `b3f650703f3b0e62` |
| `v8c_qat/c3_qat_land_a16w8.tflite` | `460bfe9b320c1f89` |
| `v8c_qat/t64_qat_a16w8.tflite` | `d2bd96161336c8c7` |
| `v8c_qat/t64_qat_land_a16w8.tflite` | `8085f58edfed7f9f` |
| `v8c_qat/c3_a16.pth` | `cb0f9095744804c2` |
| `v8c_qat/t64_a16.pth` | `5db06679346753fe` |
| `v6_qat/lite_a16.pth` | `37dadd18da61c5e8` |
| `v6_qat/lite_a8.pth` | `d2cc8a33074e243c` |
| `v6_qat/medium_a16.pth` | `f97e648f1a303f03` |
| `v6_qat/medium_a8.pth` | `3ee63010e2451b34` |
| `v6_qat/micro_a16.pth` | `bd1cadae3ad2546d` |
| `v6_qat/micro_a8.pth` | `e2c7d06e0024d957` |
| `v6_qat/thermal_sr_lite_120x160_a16w8.tflite` | `18ad62e195b68e97` |
| `v6_qat/thermal_sr_lite_160x120_a16w8.tflite` | `07ce55c3b4a74584` |
| `v6_qat/thermal_sr_lite_192x256_a16w8.tflite` | `1bfc2853d502a044` |
| `v6_qat/thermal_sr_lite_256x192_a16w8.tflite` | `ec72d9cf1aa842a2` |
| `v6_qat/thermal_sr_medium_120x160_a16w8.tflite` | `120b28a1480f1d75` |
| `v6_qat/thermal_sr_medium_160x120_a16w8.tflite` | `5553c34329440b98` |
| `v6_qat/thermal_sr_medium_192x256_a16w8.tflite` | `3fde549d5a0919a4` |
| `v6_qat/thermal_sr_medium_256x192_a16w8.tflite` | `88a63fca096c1bb6` |
| `v6_qat/thermal_sr_micro_120x160_a16w8.tflite` | `6a48b3ec94c51497` |
| `v6_qat/thermal_sr_micro_160x120_a16w8.tflite` | `e4761feac1330d97` |
| `v6_qat/thermal_sr_micro_192x256_a16w8.tflite` | `c9ecf842f06e78dc` |
| `v6_qat/thermal_sr_micro_256x192_a16w8.tflite` | `cecede183e67d027` |
| `v9/v9_c3_k60_10000.pth` | `322795b6c77805db` |
| `v9/v9_c3_k80_10000.pth` | `4b3f1b3bbd41f158` |
| `v9/v9_t64_k80_10000.pth` | `fbfa8c263e8b1dcb` |
| `v9_qat/c3_v9_a16.pth` | `1cfa2f27511001cc` |
| `v9_qat/t64_v9_a16.pth` | `8d14470b11295ef0` |
| `v9_qat/thermal_sr_120x160_a16w8.tflite` | `8fcf37e3aa2acb32` |
| `v9_qat/thermal_sr_160x120_a16w8.tflite` | `a4137ebf39922eb4` |
| `v9_qat/thermal_sr_192x256_a16w8.tflite` | `2ff5e4346ab75fae` |
| `v9_qat/thermal_sr_240x320_a16w8.npu` | `7b58258eebaf52b9` |
| `v9_qat/thermal_sr_256x192_a16w8.tflite` | `7806c7f5c73e75f4` |
| `v9_qat/thermal_sr_320x240_a16w8.npu` | `adb28cdc88dcda31` |
| `v9_qat/thermal_sr_light_120x160_a16w8.tflite` | `48fe1f577ab80638` |
| `v9_qat/thermal_sr_light_160x120_a16w8.tflite` | `75c350532985b4ea` |
| `v9s/c3_mix50.pth` | `ef646345245262f1` |
| `v9s/t64_mix50.pth` | `8f60f661a197f33f` |
| `v9s/v9d_c3_d15_6000.pth` | `3cd4ed1313dee8ca` |
| `v9s/v9d_c3_d30_6000.pth` | `36fe959f61e0262e` |
| `v9s/v9d_t64_d30_6000.pth` | `303d3b94df916a55` |
| `v9s_qat/c3_v9_a16.pth` | `b4c41a74afde7e87` |
| `v9s_qat/t64_v9_a16.pth` | `57d756d07ae73f85` |
| `v9s_qat/thermal_sr_120x160_a16w8.tflite` | `b6d0db0b2980fd44` |
| `v9s_qat/thermal_sr_160x120_a16w8.tflite` | `0f7333b48e72b995` |
| `v9s_qat/thermal_sr_192x256_a16w8.tflite` | `e0f03dbe8fa5a67a` |
| `v9s_qat/thermal_sr_240x320_a16w8.npu` | `dbbbb58df2a52b6d` |
| `v9s_qat/thermal_sr_256x192_a16w8.tflite` | `3cb61290c70f44f2` |
| `v9s_qat/thermal_sr_320x240_a16w8.npu` | `f8e429cec2d69520` |
| `v9s_qat/thermal_sr_light_120x160_a16w8.tflite` | `35dc96c062f5fa36` |
| `v9s_qat/thermal_sr_light_160x120_a16w8.tflite` | `d1f021c6513a4df4` |
| `v9r/c3_v9r.pth` | `80e5ffc6c42a74d7` |
| `v9r/t64_v9r.pth` | `2bf45d093bd50fc1` |
| `v9r/v9h_c3_h45_6000.pth` | `360535bdd723da0f` |
| `v9r/v9h_c3_h60_6000.pth` | `0a6e842f59f41079` |
| `v9r/v9h_t64_h45_6000.pth` | `4f8d7edd06828ecf` |
| `v9r_qat/c3_v9_a16.pth` | `5884bfc3c455a1b1` |
| `v9r_qat/t64_v9_a16.pth` | `bb9c268a591b2986` |
| `v9r_qat/thermal_sr_120x160_a16w8.tflite` | `1a30c393ec3c397a` |
| `v9r_qat/thermal_sr_160x120_a16w8.tflite` | `38e75f82b1d405b8` |
| `v9r_qat/thermal_sr_192x256_a16w8.tflite` | `e5aaaed369c8281f` |
| `v9r_qat/thermal_sr_240x320_a16w8.npu` | `c1244730b6c2660c` |
| `v9r_qat/thermal_sr_256x192_a16w8.tflite` | `d88e95a81036bcc5` |
| `v9r_qat/thermal_sr_320x240_a16w8.npu` | `d96e26473bad2d76` |
| `v9r_qat/thermal_sr_light_120x160_a16w8.tflite` | `610c586c07553dcf` |
| `v9r_qat/thermal_sr_light_160x120_a16w8.tflite` | `31af6482294b4a41` |
| `v9x3/x32_12000.pth` | `25c8990abd03d99c` |
| `v9x3/x48_12000.pth` | `3a90f31b9fe2b67f` |
| `v9x3_qat/thermal_sr_lite_288x384_a16w8.npu` | `3403738ef7334770` |
| `v9x3_qat/thermal_sr_lite_384x288_a16w8.npu` | `8ac0b9afbdcd69f7` |
| `v9x3_qat/thermal_sr_medium_288x384_a16w8.npu` | `d9604643d6709aae` |
| `v9x3_qat/thermal_sr_medium_384x288_a16w8.npu` | `f263731559d12946` |
| `v9x3_qat/x32_a16.pth` | `12c4db1eb754ceb7` |
| `v9x3_qat/x48_a16.pth` | `5300529a8710ede8` |
| `v9x4/x32_50.pth` | `1996e565561c5865` |
| `v9x4/x32_8000.pth` | `76d21849f7caef03` |
| `v9x4/x48_50.pth` | `5054224b3c7461d1` |
| `v9x4/x48_8000.pth` | `a0d473012ed3a341` |
| `v9x4_qat/thermal_sr_lite_288x384_a16w8.npu` | `56d4c191d510d30f` |
| `v9x4_qat/thermal_sr_lite_384x288_a16w8.npu` | `99bdd4c3ac0cf755` |
| `v9x4_qat/thermal_sr_medium_288x384_a16w8.npu` | `060b44d3463b638d` |
| `v9x4_qat/thermal_sr_medium_384x288_a16w8.npu` | `17360feba1a67d76` |
| `v9x4_qat/x32_a16.pth` | `c7fe0fcdef7eaf25` |
| `v9x4_qat/x48_a16.pth` | `ee2cf31766278e2d` |
| `v9g/g16_16000.pth` | `1135da8971e3c437` |
| `v9g/g32_12000.pth` | `6c6d011dfb239d95` |
| `v9g/g48_12000.pth` | `0ca67a70e9d55c13` |
| `v9g_qat/g16_a16.pth` | `d38df4bca92ddbdf` |
| `v9g_qat/g32_a16.pth` | `eb442f5b6329d3eb` |
| `v9g_qat/g48_a16.pth` | `50733ce11d9b1396` |
| `v9g_qat/thermal_sr_lite_120x160_a16w8.tflite` | `2168080bf13ae61f` |
| `v9g_qat/thermal_sr_lite_160x120_a16w8.tflite` | `0691e7372b31e322` |
| `v9g_qat/thermal_sr_lite_192x256_a16w8.tflite` | `5e488c25c2e8f397` |
| `v9g_qat/thermal_sr_lite_240x320_a16w8.npu` | `bf2fd5bc24fdd761` |
| `v9g_qat/thermal_sr_lite_256x192_a16w8.tflite` | `ee772d74b56af853` |
| `v9g_qat/thermal_sr_lite_320x240_a16w8.npu` | `221eef031968870b` |
| `v9g_qat/thermal_sr_medium_120x160_a16w8.tflite` | `991dc32e87ad2c51` |
| `v9g_qat/thermal_sr_medium_160x120_a16w8.tflite` | `842c155099632594` |
| `v9g_qat/thermal_sr_medium_192x256_a16w8.tflite` | `08d5b365b1e77fbc` |
| `v9g_qat/thermal_sr_medium_240x320_a16w8.npu` | `ba41cc0d9b115732` |
| `v9g_qat/thermal_sr_medium_256x192_a16w8.tflite` | `62b69f64831b8eed` |
| `v9g_qat/thermal_sr_medium_320x240_a16w8.npu` | `9aa9ef3bf141f249` |
| `v9g_qat/thermal_sr_micro_120x160_a16w8.tflite` | `ccec2e7dd9ff672a` |
| `v9g_qat/thermal_sr_micro_160x120_a16w8.tflite` | `b0b159758cee7a1b` |
| `v9g_qat/thermal_sr_micro_192x256_a16w8.tflite` | `e5e67236aca30870` |
| `v9g_qat/thermal_sr_micro_240x320_a16w8.npu` | `b6fe294c9207a073` |
| `v9g_qat/thermal_sr_micro_256x192_a16w8.tflite` | `96b8aa08ff596add` |
| `v9g_qat/thermal_sr_micro_288x384_a16w8.npu` | `0c36dd224c7b0e91` |
| `v9g_qat/thermal_sr_micro_320x240_a16w8.npu` | `3a321d75510a4ba8` |
| `v9g_qat/thermal_sr_micro_384x288_a16w8.npu` | `c24e3bcc8d7f7aa6` |
