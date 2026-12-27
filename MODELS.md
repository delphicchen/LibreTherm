# LibreTherm's trained models

The neural networks below were trained for this project (`sr_train/`, `fusion_train/`). They are
part of the Software under [`LICENSE`](LICENSE) — **noncommercial use only**, in any format
(PyTorch, ONNX, ncnn, TFLite, compiled NPU binaries), and so are models fine-tuned, pruned,
quantised, converted or distilled from them. Commercial use needs a separate written licence.
Pictures and recordings you make with the app are yours.

Every release lists the SHA-256 of the model files it ships (`android2/tools/model_hashes.sh`).

| Files (`android2/app/src/main/assets/`) | What it is |
|---|---|
| `model/thermal_160x120_fp16`, `npu/thermal_sr_160x120*` / `_120x160*` | Thermal SR ×4, full size (v9: 3 frames + the averaged picture) |
| `model/thermal_256x192_fp16`, `npu/thermal_sr_256x192*` / `_192x256*` / `_light_*` / `_320x240*` / `_240x320*` | Thermal SR ×4, full size for 256×192 and every other size, and "Full (light)" (v9) |
| `model-medium/`, `model-lite/`, `model-micro/`, `npu/thermal_sr_{medium,lite,micro}_*` | Thermal SR ×4, smaller sizes |
| `align/align_30x40`, `npu/align_30x40_fp32`, `npu/align_30x40_a16w8` | Thermal–visible alignment (wide search, fusion) |
| `guided/guided_*`, `guided_bench/` | Visible-guided thermal colouring (wide search) |

Not ours: `anime4k/` (MIT, see [`android2/THIRD_PARTY_NOTICES.md`](android2/THIRD_PARTY_NOTICES.md)).

## Training data

The models learned from public thermal and RGB-thermal datasets, each under its own terms:
FLIR ADAS (via `jsonhash/FLIR_aligned`, FLIR ADAS dataset terms), CIDIS (Rivadeneira, Velesaca,
Sappa, *Cross-Spectral Image Registration: a Comparative Study and a New Benchmark Dataset*,
2024), and for the fusion models also LLVIP, M3FD and MSRS. Details: `sr_train/README.md`,
`fusion_train/README.md`.
