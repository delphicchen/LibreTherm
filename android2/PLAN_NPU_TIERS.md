# PLAN：NPU 全量級＋微型超分（2.17.19，2026-12-15）

使用者決定（12-15）：訓練一個比輕量更小的「微型」直接發（issue #58）；聯發科 NPU、驍龍 NPU 的所有量級都要支持。
訓練見 `../sr_train/PLAN_MICRO.md`。分支 `feat/micro-npu-tiers`。

## 1. NPU 全量級（App）
之前只有「完整」上 NPU（`NcnnUpscaler.open` 限定 `tier == FULL`），中量／輕量一律 ncnn。
- `LiteRtSr`：編譯快取、拒用、「不比 ncnn 快」、判定，全部改成「量級＋畫面形狀」一組（key `160x120`、`160x120 lite`…）。
  模型檔：完整維持 `npu/thermal_sr_<w>x<h>_fp32.tflite`；其他 `npu/thermal_sr_<tier>_<w>x<h>_fp32.tflite`
  （＋同名 `.json`）；驍龍 `npu/qnn/thermal_sr_<tier>_<w>x<h>_fp32_<SOC>.tflite`。
- `NcnnUpscaler.open`：拿掉 FULL 限制；第一次用時的自我檢查本來就是和同量級的 ncnn 比（同一份權重），不用改。
- 速度保護（`checkSrSpeed`）降一級時重開 upscaler，新量級會自動再試 NPU。
- `SrTier.MICRO(16, "model-micro")`，抽屜多一個「微型」；三種語言字串。
- 匯出：中量、輕量（v6 的 ncnn 權重）、微型（新訓練）× 160×120／120×160／256×192／192×256，
  `sr_train/scripts/export_litert.py --prefix thermal_sr_<tier> --quant --resize-real --model-name v6|micro`。
- 驍龍：`tools/qnn_prepare.py` 的 `MODELS` 加上 12 個（3 量級 × 4 形狀），5 個 SoC 各編一份。
  Snapdragon APK 會變大（量完再寫進 release notes）。
- 只限 LiteRT 支援的晶片：天璣 7300／8300／9000／9200／9300／9400／9500、驍龍 8 Gen 2 起；其他照舊 ncnn。

## 2. 微型模型（App）
- `assets/model-micro/thermal_160x120_fp16.{param,bin}`（圖不限尺寸，MAG160 也能選）。
- `assets/model-micro/README.md`、`assets/model/README.md` 的表、`docs/THERMAL_SR_MODEL.md`。
- 電腦版不放。

## 3. issue #57（使用者 12-15 決定：做 1、3、5，2 回覆，4 延後）
1. 打檔按鈕：忙碌時只變暗（拿掉「…」，寬度不變）；簡中「打档刷新」→「打档」（狀態訊息一併）。
2. 「原廠」顯示未生效：已回覆、請附 Debug 截圖（`FFC start … · set -1 → …`）；原廠模式間隔不固定是模組依溫度決定。
3. 錄影時間：有增益列（Tiny 等）時放在增益列右端；沒有增益列的相機仍疊在畫面右上（只在錄影時多一列會讓畫面跳動）。
4. 錄影暫停／繼續／完成：延後（下排按鈕已滿，要重排）。
5. 開補幀：fps 改成「24.8 fps / → 49.6」，不比平時寬；讀數間距 14 → 10 dp。

## 4. 發布
- versionCode / versionName 2.17.19；CHANGELOG ×3；`tools/build_release_apks.sh` 兩個 APK；PR → merge → gh release。
- 實機：14T Pro（MT6989）測 MAG160 各量級 NPU；Tiny 與驍龍無實機，請 #58 回報者測。

## 進度
- 12-15：`LiteRtSr` / `NcnnUpscaler` / `SrTier.MICRO` / 字串改好，編譯通過。
- 12-15：中量／輕量 NPU 匯出（vs PyTorch 0 差）、驍龍 AOT 40 個（共 70 MB → Snapdragon APK 約 +70 MB）。
- 12-15：#57 的 1、3、5 改好、編譯通過；#57 已回覆（2、4）。
- 12-15：微型在 Colab T4 訓練（A100／L4／G4 503）。
- 12-15 23:20 實機（14T Pro MT6989、MAG160 160×120，測試 APK 正式金鑰）：完整 `SR NPU v7` 23.7 ms、
  中量 `SR NPU v6 · medium` 8.9 ms、輕量 `SR NPU v6 · lite` 6.0 ms，全部上 NPU。
- 量級按鈕改成平分寬度（四顆在 260 dp 內放不下自身寬度）。
- 12-16 03:00：微型第一輪不過（單純縮小低於 bicubic）；05:00 第二輪 m16c8_p50 20k 選定
  （`sr_train/PLAN_MICRO.md`），ncnn `assets/model-micro/`、NPU 四形狀、驍龍 AOT 20 個（約 17 MB）。
- 12-16：文件（model-micro/README、docs/THERMAL_SR_MODEL.md、CHANGELOG ×3）、2.17.19（versionCode 103）、
  `build_release_apks.sh` 打包中。
- 12-16 06:00 android-v2.17.19 發布（PR #60）。使用者 12-16：Snapdragon 版不放微型 → `build.gradle.kts`
  在有 app/qnn/ 的 Snapdragon 建置略過 `model-micro`、`thermal_sr_micro_*`；`qnn_prepare.py` 不再編微型；
  刪掉 20 個微型 AOT（17 MB）。
