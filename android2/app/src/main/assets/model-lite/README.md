The bundled **lite** thermal SR model, **v9** since 2.28-test8 (`sr_train/PLAN_V9.md`, "v9g").

    thermal_160x120_fp16   32/10, for every camera but the X3; the graph has no fixed input shape

SRVGGNetCompact 32/10 with 25 input planes (input blob `aligned_iir_state`): the denoised frame, three raw ones aligned to
it, what is left of their shifts, and the picture averaged so far. An imported model (`files/model-lite/`) overrides it.

`g32`, 12000 iterations, an optical blur like the camera's half the time. PSNR (dB) on simulated clips, v6 → v9
(hand 4–12 °C / hand 1.5–4 / still 1.5–4 / pan / slightly out of focus / far out of focus):
26.58 / 26.61 / 25.28 / 26.79 / 26.09 / 32.79 → 26.79 / 26.87 / 25.49 / 26.84 / 27.62 / 34.67.

`thermal_384x288_fp16` (32/10, weights of 2.28-test5) is the Thermal Master X3's own: the same graph and input,
trained on its kind of picture (`sr_train/MODEL_HISTORY.md`, "X3 專用版").
