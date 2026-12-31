The bundled **medium** thermal SR model, **v9** since 2.28-test8 (`sr_train/PLAN_V9.md`, "v9g").

    thermal_160x120_fp16   48/10, for every camera but the X3; the graph has no fixed input shape

SRVGGNetCompact 48/10 with 25 input planes (input blob `aligned_iir_state`): the denoised frame, three raw ones aligned to
it, what is left of their shifts, and the picture averaged so far. An imported model (`files/model-medium/`) overrides it.

`g48`, 12000 iterations, an optical blur like the camera's half the time. PSNR (dB) on simulated clips, v6 → v9
(hand 4–12 °C / hand 1.5–4 / still 1.5–4 / pan / slightly out of focus / far out of focus):
26.70 / 26.81 / 25.46 / 26.91 / 26.35 / 32.98 → 27.30 / 27.24 / 25.75 / 27.11 / 27.98 / 35.05.

`thermal_384x288_fp16` (48/10, weights of 2.28-test5) is the Thermal Master X3's own: the same graph and input,
trained on its kind of picture (`sr_train/MODEL_HISTORY.md`, "X3 專用版").
