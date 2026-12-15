The bundled **micro** thermal SR model (from LibreTherm 2.17.19, issue #58).

    thermal_160x120_fp16 (the 256×192 export; the graph has no fixed input shape)

SRVGGBurst 16/8: 16 channels, 8 convolutions, the same 3-frame input as v6 (`frames`: the
current field and the two before it, skip connection on the current one). About 22 % of the
lite model's work and 6 % of the full v6's per frame — at a Tiny's 256×192 about 1.0 GMAC a
frame instead of lite's 4.8. It is for phones too slow for lite at 256×192 (the report: a
Snapdragon 765G, Adreno 620, with a Tiny1C): the speed guard steps lite → micro → Anime4K
(`ViewerViewModel.checkSrSpeed`), and it can be picked in the size menu. An imported 16-wide
model (`files/model-micro/`) overrides this one. The same network is on the NPU as
`npu/thermal_sr_micro_<w>x<h>_fp32.tflite`. Only in the general APK: the Snapdragon APK leaves
micro out (`app/build.gradle.kts`) — an 8 Gen 2 or newer never needs it.

Bundled 2026-12-16 (`sr_train/PLAN_MICRO.md`): trained from scratch on T4 for 40k with v7
(f64c24) as the teacher on the whole burst (weight 0.5) and every burst through v5's
second-order degradation — that one smoothed clean input below bicubic (a 16-wide net cannot
both remove the noise and keep clean detail) — then fine-tuned 20k with half the bursts plain
4× down (`m16c8_p50`, 20k). Package sha256 146802a7… (.param) / e0072777… (.bin).

With the app's range guard (`b01`), on the 200 CIDIS val frames (PSNR on degraded bursts; heat
above the ground truth = output peaks over the GT's ±2 px max by 6 % of full scale, per frame)
and real MAG160 frames (edge contrast at v5's strongest 5 % gradients, fine detail; v5 lite = 1):

| model | plain still / handheld | second-order still / handheld | B@6 % | real edges | real detail |
|---|---|---|---|---|---|
| bicubic | 26.79 / 26.07 dB | 22.98 / 22.75 dB | — | — | — |
| v6 lite | 28.23 / 27.54 dB | 25.59 / 25.25 dB | 0.34 | 1.016 | 1.05 |
| **micro** | **27.58 / 26.95 dB** | **25.05 / 24.66 dB** | 0.45 | 0.964 | 0.97 |

It missed two of the plan's bars by a little: plain PSNR +0.8 / +0.9 dB over bicubic (bar
+1.0) and real edges 0.964 of v5 lite (bar 0.97); shipped anyway, as the step between lite and
Anime4K on phones that cannot run lite.
