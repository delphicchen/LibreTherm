Drop a trained thermal SR model here to ship it inside the APK:

    thermal_160x120_fp16.param   thermal_160x120_fp16.bin

The exported graph has no fixed input size: `NcnnUpscaler.assetFor` takes the file named for
the frame size in either orientation (`thermal_256x192` also serves 192×256), else the 160×120
one for every other size.

Produced by sr_train/ (see sr_train/README.md and docs/THERMAL_SR_MODEL.md). The app
works without them — the Thermal SR upscaler simply reports that no model is installed
and shows the native picture. A model in the app's external files dir overrides a bundled
one, which is how to test a new model without rebuilding: in the drawer, **Load SR model
(.zip)…** imports a package — a zip of the `thermal_<w>x<h>_fp16.param/.bin` files, as the
Colab export produces — and **Use built-in** removes it again. `adb push` into
`Android/data/io.github.delphicchen.openthermal/files/model/` still works too. The app reads from the
`.param` whether a model is 1-channel (the v2 recipe) or 3-channel (this first release).

## The bundled full models

Since LibreTherm 2.26 both are **v9**, from 2.28 its **v9r** weights (2.27: v9s) (`sr_train/PLAN_V9.md`): input blob `aligned_iir_state`, 25 planes —
v8c's 8 and 17 of the picture averaged so far, which `cpp/sr_accum.h` (`statePlanes`) fills. 160×120 has
the deeper c3 (24 convolutions), 256×192 and every other size t64 (12). What follows is their history.

    thermal_160x120_fp16   v7  — MAG160, HIK 4117 and any other size without its own file
    thermal_256x192_fp16   v6  — the InfiRay Tinys, 256×192 and 192×256

**v7** (since LibreTherm 2.17.10; on the NPU since 2.16): SRVGGBurst 64/24 — the same 3-frame
input (`frames`: the current field and the two before it, skip connection on the current one)
as v6, 24 convolutions instead of 10, about 2.4 times v6's work. It is the f64c24 checkpoint
(`sr_train/PLAN_V7.md`, `f64c24_fin` 10k) the NPU already ran, so the NPU's self-check now
compares the NPU with the same network on ncnn. On a phone too slow for it, the app's speed
guard steps down to the medium model by itself (`ViewerViewModel.checkSrSpeed`).

**v6** stays for the Tinys: at 256×192 (2.56× the MAG160's pixels) v7 would be about six times
v6's work at 160×120, and their NPU model is v6 too (2.17.3).

With the app's range guard (each output pixel within its 3×3 input neighbourhood's min / max
± 1 % of the colour bar), on the 200 CIDIS val frames (PSNR on degraded bursts; heat above
the ground truth = output peaks over the GT's ±2 px max by 6 % of full scale, per frame) and
real MAG160 frames (edge contrast at v5's strongest 5 % gradients; unguarded v5 = 1):

| model | plain still / handheld | second-order still / handheld | B@6 % | real edges |
|---|---|---|---|---|
| v5 (no guard) | 28.44 / 27.73 dB | 25.77 / 25.42 dB | 6.87 | 1.000 |
| v6 | 28.68 / 27.93 dB | 25.82 / 25.46 dB | 0.52 | 1.022 |
| **v7** | **29.12 / 28.29 dB** | **26.19 / 25.72 dB** | 0.68 | 1.003 |

v7's edge number is a little under v6's, but side by side on real frames they look alike;
its PSNR is 0.26–0.44 dB higher. v6 was bundled 2026-12-04 (MagViewer 2.13.2, `PLAN_V6.md`,
"v6b + range guard", package `thermal_ncnn_v6.zip`); v5 is saved in `sr_train/models/v5/model/`.
