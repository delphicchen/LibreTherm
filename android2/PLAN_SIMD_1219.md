# SIMD / 指令集優化 2026-12-19（branch perf/guard-palette-neon）

手機實測（14T Pro、MAG160、NPU v8c，19:12 截圖）：pre 4.4–5.6 ms、flow 4.2–5.8 ms、
fuse 2.5 ms（廣角）、廣角 warp 3.8 ms（CPU）。已完成：post 3.2 → 0.9–1.3 ms（33e59f9）。

| # | 項目 | 檔案 | 做法 | 驗證 |
|---|---|---|---|---|
| 1 | v8c 多幀對齊（pre） | cpp/v8_align.h, ncnn_upscaler.cpp | 每張歷史幀各自的緩衝 → 平行；lk 內圈 4 路向量 | 向量版 vs V8_ALIGN_SCALAR，位移差 < 1e-3 px |
| 2 | 光流 patch fit（flow） | cpp/frame_interp.cpp | Hessian / 誤差累加 8 寬一列兩個 f32x4 | 位移差容許誤差；warp 仍位元一致 |
| 3 | 廣角合成 composeWide（fuse） | pipeline/Fusion.kt → cpp/fusion_core | C++，關掉 FMA 融合以跟 Kotlin 一致；首幀自檢不一致就退回 Kotlin；桌面版沒有原生函式時用 Kotlin | 首幀自檢 + 手機實測 |
| 4 | 廣角插幀 warp 走 GPU | ViewerViewModel.wideMid, GpuWarp, ThermalImage | 獨立 commit，可單獨 revert | 手機實測畫質 |

每項：PC 測試（desktop/native/tests/run.sh）→ 編 APK → 最後一次 release 重簽給手機測。
