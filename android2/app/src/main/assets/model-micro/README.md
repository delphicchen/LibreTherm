The bundled **micro** thermal SR model, **v9** since 2.28-test8 (`sr_train/PLAN_V9.md`, "v9g").

    thermal_160x120_fp16   16/8, for every camera; the graph has no fixed input shape

SRVGGNetCompact 16/8 with 25 input planes (input blob `aligned_iir_state`): the denoised frame, three raw ones aligned to
it, what is left of their shifts, and the picture averaged so far. An imported model (`files/model-micro/`) overrides it.

`g16`, 16000 iterations, an optical blur like the camera's half the time. PSNR (dB) on simulated clips, v6 → v9
(hand 4–12 °C / hand 1.5–4 / still 1.5–4 / pan / slightly out of focus / far out of focus):
26.25 / 26.27 / 24.79 / 26.41 / 24.51 / 32.30 → 26.85 / 26.70 / 25.03 / 26.73 / 26.67 / 32.96.
