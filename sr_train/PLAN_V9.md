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

All pass the bar (hand and pan ≥ +0.3); the very first frame is up to 0.1 dB worse. Not yet tried on real recordings.
