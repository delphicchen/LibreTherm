# 🗒️ LibreTherm changelog

**English** · [繁體中文](CHANGELOG.zh-TW.md) · [简体中文](CHANGELOG.zh-CN.md) · [← README](README.md)

Full notes and the APK for each version are in
[Releases](https://github.com/delphicchen/LibreTherm/releases).

## 2.28 (test build) — 2026-12-29
- **Thermal Master X3** (testing): the picture is drawn in the palette you choose and goes through Thermal SR. Still no temperatures (#99, #104).
- **Thermal SR: edges** (Full and Full (light)): trained further with lens blur like that of the real camera. The flat band along
  edges is weaker again than in 2.27, but not gone. Very fine detail is slightly softer. Same speed.
- **AI colouring removed**, and with it about 5 MB. Fusion and AI alignment stay.
- test2: **Thermal SR on frames up to 384×288** can use the phone's NPU or the faster GPU engine; for the X3 it ran on the slower one (#104).
- test2: **Hikvision `2BDF:0102`** (JS-P20): the high / low gain button appears on older camera firmware too, and the camera's own
  range switching is turned off while you choose (#105). Untested on a camera.
- test3: **Thermal Master X3**: Thermal SR does less work on the NPU and between frames, for the same picture. It starts at the Lite
  size; pick another and it is remembered for the X3 alone. Under the picture: the coldest and hottest spot as an **estimate**, not calibrated (#104).
- test3: **Hikvision `2BDF:0102`** (JS-P20): the high / low gain button sends the codes this camera uses and waits until it has finished (#106).
- test4: **Thermal Master X3**: frame interpolation ×2 works on its picture; Full does less work outside the NPU; the temperature estimate uses
  a new formula from five readings, within 1.2 °C of the maker's app from 9 to 84 °C on one camera, too cold near freezing (#104).
- test4: **Thermal Master X3**: Medium and Lite are new models trained for this camera's kind of picture. In our simulated tests Medium comes close to Full
  for about 60 % of its work. The noise and lens blur they were trained with are estimates (#104).
- test4: **Thermal Master X3**: "Raw camera pictures" saves 10 seconds of the camera's own pictures as a .zip, to train Thermal SR for it (#104).
- test5: **Thermal Master X3**: Medium and Lite were trained further on pictures sharpened the way the camera does it, measured in a recording
  from an X3. The dark band beside hot edges is narrower and Lite shows fewer steps on slanted lines; the picture is slightly softer (#104).
- test5: **Thermal Master X3**: temperature calibration in Settings: give it one or two surfaces of known temperature and the estimate follows them (#104).
- test5: **Thermal Master X3**: high quality eases off sooner when the phone cannot keep up, and the NPU is preferred when it is about as fast as the GPU (#104).
- test6: **Hikvision `2BDF:0102`** (JS-P20): switching between high and low gain was reported as failed although the range shown had changed. The app now
  asks the camera for a few seconds which range it is in, and the report keeps the switches of earlier connections (#107). Untested on a camera.
- test7: **Hikvision `2BDF:0102`** (JS-P20): switches tapped in quick succession are spaced out, and only the last choice is sent; a refused one is tried
  again after a pause. Copy report has the time of each switch (#108).
- test8: **Thermal SR: Medium, Lite and Micro** are new models of the same kind as Full, one of each for every camera (the X3 keeps its own Medium and
  Lite). In our simulated tests all three are closer to the original than before, most of all out of focus. In scenes with
  very small temperature differences, flat surfaces can look slightly grainier. Not yet timed on a phone.
- test9: **Hikvision `2BDF:0102`** (JS-P20): switches between high and low gain are now at least 12 s apart (4 s was too short), and a refused one is
  tried again after 6 s (#109).

## 2.27 (test build) — 2026-12-29
- **Thermal SR: out-of-focus edges** (Full and Full (light)): something close to the lens, such as a hand, could get a flat
  band along its edge that looked like an outline. The model was trained further on scenes out of focus and the band is
  weaker than in 2.26 on our recordings, but can still show on some edges. In-focus edges are very slightly softer. Same network, same speed.
- **Thermal Master X3** (testing): live picture on the phone, no temperatures yet (#99).
- **Hikvision `2BDF:0102`** (JS-P20): the measuring ranges are read from the camera instead of assumed (#103).

## 2.26 — 2026-12-28
- **New Thermal SR model, v9** (the full size, all cameras): the network now also sees the picture averaged so far, so it
  adds to it instead of starting from three frames each time. On our 160×120 recordings: edges about 5 % sharper, and
  straight lines that 2.25 drew double come out single, as in a photo of the same place. Fine texture can shimmer slightly more.
- It needs "High quality" (on by default); medium, lite and micro are unchanged.

## 2.25 — 2026-12-27
- **High quality picture** (on by default): the Thermal SR pictures of the last frames are averaged, following the hand's
  movement. On our recordings about a fifth of the noise and a quarter of the flicker are left, edges as sharp as before.
- **Fusion**: drawn from the phone camera's 1280×960 frames, and the blend keeps the thermal colours. **Edge lines are
  whole now**: sensor noise used to break them into dots. Too strong? Lower the edge strength.
- 160×120 cameras: photos and videos are saved at twice the width and height (960×1280 plus the scale bar).
- A phone that cannot keep up steps down by itself; switch it off with "High quality" in the settings.
- Fixed: a rare crash at start-up; a small grey visible photo on slow phones.

## 2.24 — 2026-12-27
- **Fusion: one tap saves three photos** of the same moment: visible (colour), infrared and fused. With geo-tag on, all
  three carry the GPS position. Works on a paused picture too; switch it off in settings → storage.

## 2.23 — 2026-12-25
- **AI align is faster and wider** (wide search): it finds the match about twice as far out, and a change of distance
  is corrected at once instead of sliding there. In simulations on our recordings it no longer locked onto a wrong picture.
- AI align uses more of the NPU (the wide look too) and NEON code.
- **New cameras (beta)**: Seek Thermal Compact / Compact PRO, live, approximate °C. Thanks to CoRfr (#85).

## Desktop 0.3.11 — 2026-12-25 (preview)
- **Thermal Master P3 / P1** over USB, live (P3 tested on Windows 11 at ~25 fps; P1 untested). Thanks to Antoled (#89).
- **Seek Thermal Compact / Compact PRO**, live, approximate °C (Compact tested on Linux; PRO untested). Thanks to CoRfr (#85).
- **Dark rings around warm objects** in AI SR are fainter (#88), as in the phone's 2.22.
- **Linux .deb**: 0.3.10 asked for an NVIDIA CUDA package and did not install on most computers. Fixed.

## 2.22 — 2026-12-24
- **Blocky, slow Thermal SR on some GPUs** (Snapdragon 765G, *medium*; #93): the old Vulkan engine is now checked
  against the CPU, so one that draws wrong is no longer used, nor allowed to rule out the faster GPU engine.
- **Dark rings around warm objects** in Thermal SR are fainter (#88).
- **New camera, experimental**: Hikvision 256×192 modules with USB id `2BDF:0102` (JS-P20). Protocol from
  [ht-203u-linux](https://github.com/Krastanov/ht-203u-linux).

## Desktop 0.3.10 — 2026-12-24 (preview)
- **AMD graphics**: turning AI SR on no longer crashes the app; they use Vulkan again. Thanks to
  Antoled (#87).
- **Linux, SR on the CPU**: 256×192 cameras could get a wrong picture with 2 or 3 threads. Fixed.
- **v8c light** is the retrained model of the phone's 2.21: fewer false hot dots after an FFC.

## 2.21 — 2026-12-24
- **Faster on phones without a usable NPU**: Thermal SR on the GPU now runs on Google's LiteRT GPU engine, 1.4–2.5× faster
  than before on a Xiaomi 14T Pro. If a phone's GPU refuses it, draws differently or is not faster, the old
  engine (ncnn) stays. General APK only.
- **Full (light)**, a new Thermal SR size for 160×120 cameras (MAG160, TB-4117): 16.4 → 11.4 ms per frame on the
  same phone's NPU and about 0.1 W less draw, with no visible difference. *Full* stays the default.
- **Retrained light model**, also the *full* one of the 256×192 cameras: fewer false hot spots just after the
  shutter, slightly less flicker.
- The main screen redraws only what changes with each frame.
- Thanks to Anthropic for the holiday 2× usage and the limit reset, which made this round of optimization possible. Merry Christmas! 🎄

## 2.20.1 — 2026-12-24
- **Snapdragon APK: NPU models are unpacked once**, in the background when the app first starts, instead of when Thermal
  SR first needs one. App updates that keep the same models do not unpack them again. Not yet run on a phone.

## 2.20 — 2026-12-24
- **Universal NPU models**: a camera of any other size up to 320×240 now gets NPU Thermal SR too, on a shared
  320×240 model. 160×120 and 256×192 cameras keep their own models and speed. Not yet run on a phone.
- **Snapdragon APK 193 → 149 MB** with more models inside: they are packed with xz and unpacked at first use,
  so the first start of Thermal SR takes a little longer.

## 2.19.1 — 2026-12-24
- **Snapdragon APK: the original NPU models are back**, compressed (193 MB; 2.18 was 252 MB). A quantized model that fails
  its check falls back to the original one; *Processor panel → NPU model* switches by hand.

## 2.19 — 2026-12-24
- **Quantized NPU models for every Thermal SR size**: medium, lite and micro on MediaTek; full, medium
  and lite on Snapdragon 8 Gen 2 and later. No visible difference on recorded frames; not yet run on a
  Snapdragon phone.
- **Smaller Snapdragon APK**: 252 → 109 MB. It no longer holds the original NPU models or MediaTek's: a model
  that fails its check falls back to the GPU, and MediaTek phones need the general APK.
- Fixed: a quantized medium, lite or micro model that failed did not fall back to the original one; the
  AI speed test's NPU part works again (it now runs the medium model).

## 2.18 — 2026-12-23
- **Quantized NPU models (MediaTek)**: the full Thermal SR and AI align now run as int8/int16 on the NPU.
  On a Xiaomi 14T Pro, 23 → 19 ms per frame, with no visible difference. If a phone refuses them, the
  original model is used; *Processor panel → NPU model* switches by hand.
- Processor panel: lower, with flatter buttons; the screen refresh setting is gone (many phones ignore
  it; the app still asks for 60 Hz).

## 2.17.29 — 2026-12-22
- **New processor panel**: one row per step (time and processor), with a bar for its share of a frame:
  green, amber when tight, red when too slow. Thermal fps, shown fps and CPU load as small tiles.
- Lighter background, so the picture stays visible while you switch processors.

## Desktop 0.3.9 — 2026-12-22 (preview)
- **AI SR several times faster on Intel graphics**, through OpenVINO. On an Intel UHD 620 laptop,
  160×120: v8c light 132 → 36 ms, v8c 314 → 82 ms (against its CPU).
- **Intel NPUs** (Core Ultra) can run it too — not tested on one yet.
- **Auto** uses it only where the picture matches the CPU's. Other graphics cards run as before.

## Desktop 0.3.8 — 2026-12-22 (preview)
- **Thermal SR v8c**, the phone's current model, replaces v7 and v6 full: edges about 3–5 % sharper
  on a real MAG160 recording, with slightly more flicker. **v8c light** takes about as long as v6 did.
- Slower computers keep v6 medium / lite; **Auto** times the models again, once.
- Paused or after a jump, a recording's picture now uses the frames before it too.
- **New interface**: icon toolbar with tooltips, folding cards in the side panel, a start screen
  with cameras and recent files, drag and drop to open.
- **Zoom** with the wheel (right-drag moves), **full screen** (F11), charts of any height; readouts
  wrap and temperature labels keep clear of each other. Ctrl+R records.

## Desktop 0.3.7 — 2026-12-14 (preview)
- **AUTO picks the faster processor on the live picture**: Thermal SR's processor was chosen
  from one timing at start, which an integrated GPU can win and then lose to the CPU on the live
  view (an Intel UHD 620 laptop: 42 ms timed, 107–113 ms live, the CPU 65–76 ms). AUTO now
  checks the live time as well and moves to the other one when it is faster: on that laptop a
  frame with SR went from 136 to 54–61 ms (about 7 → 16 fps), enough for a MAG160's 15 fps.
  Discrete GPUs are left as they are.
- **Faster frame interpolation**: as on Android 2.17.11 — 4 pixels at a time with SSE, the same
  picture bit for bit; on one core a 480×640 frame takes 4.5 ms instead of 9.7.

## Desktop 0.3.6 — 2026-12-13 (preview)
- **°C or °F**: Settings → Temperature unit switches every reading, label, colour bar, chart,
  exported picture and typed temperature (range, reflected) to Fahrenheit. CSVs and recordings
  stay in °C.
- **Flat field instructions**: as on Android 2.17.9 — calibrate on something matte, flat and not
  shiny held close to the lens but not touching it, not on the lens cap.

## Desktop 0.3.5 — 2026-12-13 (preview)
- **Flat field calibrates on any lens**: as on Android 2.17.7 — refused only when the view changed
  during the capture or spans more than 25 °C, with the numbers in the message; 0.3.4 refused
  most cameras as "not uniform".

## Desktop 0.3.4 — 2026-12-13 (preview)
- **Less ghosting**: the temporal denoise fix of Android 2.17.6 — low-contrast detail no longer
  smears while panning (what stays of the previous frame in a pan: 12–22 % → 3–7 %).
- **Flat field (lens ring)**: as on Android 2.17.6 — with a camera shown, Calibrate on something
  uniform and the ring of a bigger or add-on lens is taken off every frame and the recording.
  Kept per camera; nothing is written to the camera.

## Desktop 0.3.3 — 2026-12-12 (preview)
- **Hikvision TB-4117**: the stream fixes of Android 2.17.5 — the first-connect stream search
  takes seconds instead of about a minute, keeps what it finds even when cut short, and no longer
  swaps a faster stream for a slower one.

## Desktop 0.3.2 — 2026-12-12 (preview)
- **Faster**: Thermal SR's range guard and colouring run on four threads (GPU path: 8 → 2.5 ms a
  frame at 160×120); frame interpolation takes about 40 % less (7.2 → 4.1 ms at 160×120,
  18 → 10 ms at 256×192); the picture is handed to the window in one copy. The pictures are the
  same as before.

## Desktop 0.3.1 — 2026-12-12 (preview)
- **Hikvision TB-4117**: the stream fixes of Android 2.17.1 and 2.17.2 — a single USB read failure
  no longer pauses the reader, a stream that stops for over 1 s is filled in by temperature
  snapshots, and the report counts the stream's gaps.

## Desktop 0.3.0 — 2026-12-11 (preview)
- **Simpler layout**: the common controls in a toolbar, the readouts (max / min / centre / spot /
  pointer / boxes) right under the picture, a side panel in four pages (Display / Measure /
  Quality / Settings) that folds away, a status bar with the camera's rate and the pictures
  shown. The picture follows the window, in proportion or stretched; the window size is kept.
- **Languages**: English, 繁體中文, 简体中文 or the system's, switched under Settings.
- **Smoother**: Thermal SR **Auto** times this computer once and takes the sharpest model that
  keeps up with the camera (v7 / v6 / v6 medium / v6 lite) on the faster device; frame
  interpolation ×2 runs on its own thread and now doubles the pictures shown (MAG160 on an
  i5-8250U laptop with its integrated GPU: 15 fps from the camera, 32 pictures a second).
- **Rotate / mirror** and **AUTO γ**, as on the phone; the `.mgt` code is now shared with the phone app.
- **Hikvision TB-4117**: the stream fix of Android 2.17.

## Desktop 0.2.0 — 2026-12-11 (preview)
- **MAG160 on the PC**: the phone's factory SDK (arm64) runs in an emulator (Dynarmic) in a helper
  process; point LibreTherm to `libcoresdk.so` or the phone APK once. Read-only use of the SDK —
  nothing is written to the camera. Linux tested on a unit (15 fps, FFC); Windows needs the
  WinUSB driver (Zadig).
- **Hikvision TB-4117**: the phone app's own protocol code over libusb (untested on a unit).
- **Thermal SR** v6 / v7 on the GPU (Vulkan: Intel, AMD, NVIDIA) or the CPU; **frame interpolation ×2**.
- **Analysis**: boxes, profile line, histogram, snapshot (Ctrl+S), CSV export.
- **Emissivity** and reflected temperature, converted on the PC.
- The .deb's udev rule now covers the MAG160 and the HIK 4117.

## Desktop 0.1.0 — 2026-12-11 (preview)
- First **LibreTherm Desktop** for Windows and Linux: plays `.mgt` recordings and shows / records
  Tiny1C / Tiny1B / Tiny2C live — see [Desktop app](#️-desktop-app-windows--linux--preview).

## 2.17.28 — 2026-12-22
- **New settings menu**: six folding cards, larger text, long explanations behind ⓘ; developers'
  tools show only while Debug is on.
- **Main screen**: frame interpolation has its own button (×2), Debug is now the bug icon, and the
  palette button shows its colours.
- **Marker style** (#77): default, cross, dot or ring, also in playback, photos and videos.
- **HIK 4117**: steadier stream — four USB reads queued, and the stream restarts itself after a
  stall (#80).
- **Tiny2C**: FFC interval on the FFC button's ▾ (#83).

## 2.17.27 — 2026-12-20
- **Less noise and ghosting while the camera moves**: temporal denoise now shifts its history with
  the camera, so a pan is averaged instead of smeared — less sand when you start moving, almost no
  trail.

## 2.17.26 — 2026-12-20
- **Less "sandy" noise when held still**: temporal denoise gets stronger once the picture stops
  moving (flicker 37 → 24 mK on a low-contrast scene) and drops back the moment it moves, so pans
  ghost no more than before.
- **Faster** (NEON/SIMD): palette 3.2 → 1.1 ms, v8c alignment 5.6 → 2.6 ms, optical flow −15 %;
  wide search's in-between frames are drawn on the GPU (Android 13+).

## 2.17.25 — 2026-12-19
- **Tiny1C manual FFC, diagnostics** (#74): 2.17.24's 1 s "any shutter interval" did not take on a
  tester's module (Debug still read 4 s). The value is now written again after the auto-FFC
  intervals, and the Debug FFC line shows the module's answer (`any←1 rc …`), to tell a refused
  write from one that is put back.
- Debug: the SR line says `aligned+IIR` for the v8c models.

## 2.17.24 — 2026-12-19
- **Multi-frame SR v8c** (MAG160 and every 256×192 camera): the built-in super-resolution now
  aligns the two frames before the current one to sub-pixel accuracy and reads them unfiltered,
  together with the temporal filter's denoised frame, so the small shifts of a hand-held camera add
  real detail instead of being averaged away (v7 hardly used its earlier frames). On a real MAG160
  recording edges are about 6 % sharper than v7. The 256×192 cameras (Tiny family, TC001 …) get a
  v8c of v6's size, so the NPU time stays as it was; the alignment adds a few ms per frame. Medium,
  lite and micro are unchanged. Every trained model and its evaluation: sr_train/MODEL_HISTORY.md.
- **Tiny1C manual FFC back to back**: the module refused any shutter within 4 s of the last one
  (its "any shutter interval"), so the FFC button did nothing for a few seconds; LibreTherm now sets
  it to 1 s when the stream starts — a run-time setting, not saved to the module (issue #70).

## 2.17.23 — 2026-12-17
- **Picture controls stay at the top**: gain, the REC timer, rotate and mirror sit at the top of
  the picture area for every rotation. Where the picture leaves height to spare (it fills the
  width) they go above it instead of over it; only a picture that fills the height still has them
  on its top edge (issue #68).
- **Tiny1C shutter readout**: Debug's FFC line also shows the module's "any shutter interval" and
  fall-protection switch, to find out why a manual FFC waits for the module's own (issue #68).

## 2.17.22 — 2026-12-17
- **Tiny1C low gain without trails**: with "Module temporal filter" on Default, a Tiny1C in low
  gain now has the module's own filter off (a tester confirmed it was the cause of the trails);
  back in high gain it returns to the module's default. A level you picked yourself (off, 1–3)
  is kept as it is (issue #66).
- **Smaller readouts and colour bar**: MIN / MAX / CTR / SPOT and the colour bar take less
  height (each text line had inherited a 24 sp line height), so a picture limited by height
  gets bigger; the recording player too (issue #66).

## 2.17.21 — 2026-12-16
- **Controls on the picture**: gain, the REC timer, rotate and mirror now sit on the picture's
  top edge, on a dark see-through background, instead of in a strip above it, so the picture
  gets that height too (issue #64).
- **Full screen**: double-tap the picture and it fills the screen edge to edge with only its
  colour bar under it (the icons on it stay); double-tap again (or back) for the controls. Works zoomed in too; not
  while SPOT is on, where a tap places a spot (issue #64).
- **Tiny1B timed FFC**: the Tiny1B ignores the module's auto-FFC schedule that the Tiny1C
  takes (it reads back all zero), so a chosen interval (30 s, 1 min, 5 min or your own) now
  runs as an app timer of the Tiny1B's manual shutter. "Default" leaves the module alone
  (issue #62).

## 2.17.20 — 2026-12-16
- **No Internet permission**: Android now refuses any network connection from the app, its own
  code and the vendor camera SDKs alike, so nothing in it can send data off the phone. The one
  feature that used the network, downloading a Thermal SR model for another camera, is gone:
  take the package from the `sr-models` release and use **Load SR model (.zip)…**.
- **Build checks against tampered SDKs** (for people who build the app): every vendor library
  must match the hash recorded with its source, and the app may hold only the listed
  permissions; the build stops otherwise. How it works and what to do when an SDK arrives:
  [`android2/docs/SUPPLY_CHAIN.md`](android2/docs/SUPPLY_CHAIN.md).
- **Rotate and mirror on the main screen** (issue #59): three icons at the right of the top
  row (the gain row; cameras without a gain switch now have the row too) turn the picture
  left or right by 90° and mirror it. They left the menu; the REC timer of every camera now
  sits in that row, off the picture.
- **Colour-bar numbers no longer cut in half** on tall phones or with a larger font size
  (issue #61).
- **Smaller downloads**: the native libraries and the app's code are now compressed inside the
  APK (they were stored as is): general APK 115 → 61 MB, Snapdragon APK 347 → 248 MB. The app
  works the same once installed.

## 2.17.19 — 2026-12-16
- **Micro Thermal SR size** (issue #58): a fourth, smallest model size for phones that can't keep
  Lite up with a Tiny1B / 1C / 2C (256×192) — about a fifth of Lite's work, made for the
  Snapdragon 765G class. It sits between Lite and General SR: when Thermal SR is too slow the app
  now steps Lite → Micro before falling back to General SR, and you can pick it in the size menu.
  Clearly sharper than General SR, a bit softer than Lite. General APK only: the Snapdragon APK's
  8 Gen 2+ phones never need it.
- **Every SR size on the NPU**: Medium, Lite and Micro now run on the NPU too, not just Full —
  on MediaTek Dimensity chips LiteRT supports, and on Snapdragon 8 Gen 2 and newer in the
  Snapdragon APK. On a Xiaomi 14T Pro (Dimensity 9300+) with a MAG160: Full 23.7 ms, Medium
  8.9 ms, Lite 6.0 ms a frame. Each size is still checked against the GPU result on first use.
  The Snapdragon APK grows by about 78 MB (precompiled models for each chip); the general APK by
  about 6 MB.
- **FFC button keeps its width** (issue #57): while calibrating it dims instead of adding "…",
  which pushed the buttons on its right off the screen. In Simplified Chinese it now reads 「打档」.
- **Recording timer** (issue #57): on cameras with a gain switch (the Tinys) the ● mm:ss timer
  sits at the right end of the gain row instead of over the picture.
- **Readouts no longer squeezed with frame interpolation on** (issue #57): the fps column shows
  the camera rate and the shown rate on two short lines (24.8 fps / → 49.6) instead of
  "IR … fps / MEMC … fps".

## 2.17.18 — 2026-12-15
- **Large system font sizes no longer break the layout**: the app's text now grows with the
  system font size only up to 1.2×. Past that, buttons, the colour bar's temperature labels and
  the readouts row were cut off, and the fps / ε column was pushed off the screen.

## 2.17.17 — 2026-12-15
- **Auto FFC interval on the FFC button** (Tiny1C / Tiny1B, issue #53): the FFC button is now a
  split button — the left part still calibrates at once, the right part shows the module's auto-FFC
  interval and opens its menu: Default, 30 s, 1 min, 5 min, **Custom…** (any 5 s – 10 min 55 s,
  typed in seconds or minutes) or Off. The setting moved here from the drawer; nothing is written
  to the module.
- **Recording timer over the picture**: the ● mm:ss timer is now at the picture's top right
  (above the measuring tools when they're on) instead of crowding the bottom row. It's only on
  screen, not in the video.
- **Thermal Master P3 confirmed** on a real P3 by [@user-42](https://github.com/user-42) (#54):
  25 fps, no dropped frames, plausible temperatures.

## 2.17.16 — 2026-12-15
- **Thermal Master P3 / P1 (beta)**: plug one in and LibreTherm recognises it — no vendor SDK,
  the camera's own USB protocol. The P3's 256×192 at 25 fps goes through the same pipeline as the
  other modules (Thermal SR, palettes, measurements, recording, fusion). High gain only
  (−20…150 °C): low gain read about 50 °C too cold on a tested P3. Emissivity is applied on the
  phone; nothing is stored in the camera. The P1 (160×120) should work the same but is untested.
  Ported by [@user-42](https://github.com/user-42) from ferrolho's thermal-master-viewer and
  jvdillon's p3-ir-camera (Apache-2.0).

## 2.17.15 — 2026-12-14
- **Signed with LibreTherm's own release key.** 2.14–2.17.14 were signed with a development
  (debug) key; from this version the APKs carry LibreTherm's release key, certificate SHA-256
  `A8:73:90:73:E2:5D:E6:46:8F:22:49:9E:2B:10:14:38:96:D2:23:1B:D7:CC:F1:72:92:81:16:8B:DF:C0:D1:41`,
  with a key-rotation record (APK Signature Scheme v3) signed by both keys. It **installs over
  2.17.14 and older as usual**, keeping settings and calibration. An APK signed only with the
  old key (`8B:00:48:C5:…:A0:C8`) can no longer be installed over it.

## 2.17.14 — 2026-12-14
- **Frame interpolation in wide-search fusion**, for a camera slower than 18 frames a second
  (the MAG160's 15). Only the thermal picture is moved half way to the next frame, on the CPU;
  it goes into the visible frame taken half way between the two, at the two frames' average
  place in it (no new search or AI align), so the visible camera's own motion shows at twice
  the rate too. AI colouring still runs once per thermal frame. Cameras at 25 frames a second
  (Tiny, HIK) are smooth already and stay as they were: twice the pictures would cost about
  twice the work. Debug's interpolation line says why a frame was not interpolated.

## 2.17.13 — 2026-12-14
- **Processor panel.** Tap the processor tag (*Accel NPU*) for a panel of the steps that can
  run on another processor: Thermal SR (*Auto*, NPU, GPU or CPU — the old menu), AI colouring
  in wide-search fusion (GPU or CPU), the interpolation blend (GPU or CPU) and the screen's
  refresh rate (60 Hz or the system's). Each shows its time per frame and the processor at
  work; above them, flat one-minute charts of the whole phone's battery draw and the battery's
  temperature, the thermal and on-screen frame rates, and the app's CPU, GPU and NPU load.
  Pick one and watch the figures.
- **One redraw per picture.** The screen was drawn about twice for every new picture: the
  range bar and the Debug text changed at other moments than the picture, and the camera
  permission request registered itself again on every frame. Now the picture, its readouts and
  the Debug text change together. On a Xiaomi 14T Pro with a MAG160 (Debug on, a minute each):
  battery draw 3.44 → 3.11 W, app CPU 0.93 → 0.79 cores.
- **60 Hz asked for.** With at most 30 new pictures a second, the app asks the display for
  60 Hz while it is shown (the panel can leave it to the system). Some phones keep their own
  rate whatever an app asks — a Xiaomi 14T Pro stays at 120 Hz; the panel shows the rate the
  display really runs at.
- **Tiny1C family: the module's own identity** — part number (decoded), serial number,
  firmware and chip id — read once at stream start, in the log and the Debug overlay. Thanks
  to @NilsSei (PR #47).

## 2.17.12 — 2026-12-14
- **Frame interpolation on the GPU** (Android 13 and newer). The CPU no longer builds the
  in-between frame in memory and hands it to the screen: a small GPU program draws it straight
  from the two real frames, each moved half-way along the motion. On a Xiaomi 14T Pro with a
  MAG160 (Thermal SR on the NPU) the app uses a third of a core less (1.11 → 0.77 cores, the
  interpolation thread 0.37 → 0.12) at the same frame rate, with no measurable change in
  battery draw. The CPU still finds the motion.
- Before its first use, the GPU's in-between frame is checked against the CPU's on a moving
  test pattern; if they differ, the CPU builds it as before. Where the picture itself is made
  on the GPU (Thermal SR on the GPU, Anime4K, AI colouring on the GPU) the CPU keeps building
  it, so the two don't queue for the GPU; so do Android 12 and older, the wide-search fusion
  view and the PC version.
- The Debug overlay shows what the whole phone draws from the battery (*draw 1.2 A 4.7 W*,
  where the phone lets apps read it) and whether the GPU draws the in-between frames.

## 2.17.11 — 2026-12-14
- **Two APKs**: a general one (about 110 MB) and one for Snapdragon 8 Gen 2 and newer with
  their NPU (about 270 MB) — see Get started.
- **Several points, boxes and lines at once** (issue #5). With SPOT on, tap for a point or drag
  for a box or a line, up to 6; each is labelled on the picture (P1, B1, L1), boxes and lines
  with their own max / min spots, and the labels go into snapshots, recordings and playback.
- **No more jumping back to the front.** With a MAG160 plugged in, leaving the app could bring
  it back by itself seconds later: the phone freezes background apps to save power, a MAG160
  whose stream nobody reads then drops off USB and comes back, and Android treats that as a
  camera being plugged in. The MAG160 now stops streaming when the app goes to the background
  and starts again as soon as you return (the picture is back in about a second); in the
  background the app no longer asks for USB permission either (that left a permission dialog
  behind it). A recording still goes on in the background, as before, until the phone freezes
  the app.
- **Faster.** Releases are built in release mode now, not debug mode: on a Xiaomi 14T Pro with
  a MAG160 the UI thread does 30 % less work, the per-frame pre-processing takes 1 ms instead
  of 4 and the whole app uses 12 % less CPU. Same signing key: it installs over 2.17.10 as usual.
- **Which processor makes the picture.** A tag at the right end of the button row, under the
  fps, reads *Accel NPU*, *GPU* or *CPU*:
  Thermal SR's backend, Anime4K, AI colouring or the plain path. FFC is only as wide as its
  label now. This replaces the "SR NPU" readout under the fps (2.17.2), which never showed
  because of a bug.
- **Pick where Thermal SR runs.** Tap the processor tag for a menu: *Auto*, as before (the NPU
  when it passes its check and is faster, else the GPU, else the CPU), or the NPU, the GPU or
  the CPU by hand — to compare them, or to get round a phone whose NPU or GPU driver
  misbehaves. What the phone lacks is greyed out, and the tag reads *Manual* while one is
  picked by hand; picking one turns Thermal SR on if another upscaler was in use. The NPU
  picked by hand runs even where it is not the faster one, as long as it draws the same;
  where it can't run, a message says what runs instead.
- **Faster frame interpolation.** The in-between frame is built 4 pixels at a time with the
  vector unit (NEON on a phone, SSE on a PC) wherever their source pixels lie side by side —
  about 90 % of a frame in tests — and comes out the same, bit for bit. A frame's warp takes
  5.6 ms instead of 9.3 on a Xiaomi 14T Pro (4.5 instead of 9.7 on one PC core).
- **The side menu no longer redraws on every frame shown.** Two of its readouts looked at the
  newest frame, so the whole menu, closed or not, was rebuilt 30 times a second. On the
  14T Pro with a MAG160, UI frames that miss their deadline dropped from 12 % to 3 %, and
  the app's CPU use from 1.18 to 1.00 cores (with the faster interpolation).
- Thermal SR that can't keep up swaps v7 for v6 first, then steps down one size at a time.
- The Debug overlay shows the UI's frame times and memory clean-ups.

## 2.17.10 — 2026-12-13
- **v7 Thermal SR on every phone.** The sharper v7 model, until now only on phones whose NPU
  runs it (2.16), is now the full model on the GPU and the CPU too: about 0.4 dB closer to the
  ground truth than v6 on held-out thermal frames. It is about 2.4 times v6's work; a phone that
  can't keep up steps down to the medium model by itself, as before. The NPU's self-check now
  compares the NPU with the same network. The Tiny cameras (256×192) keep v6, on the GPU and the
  NPU: v7 would not keep up at their size.
- The APK is about 1.8 MB larger.

## 2.17.9 — 2026-12-13
- **°C or °F.** A Temperature unit setting in the menu (above emissivity) shows every
  temperature in Fahrenheit: the readouts, the markers on the picture, the colour bar and range
  bar, snapshots, playback and messages. Display only — `.mgt` recordings stay in °C, so files
  open the same on every phone and PC.
- **Flat field: calibrate the way the module's SDK says.** The hint suggested paper or the lens
  cap; a cap touching the lens takes the lens's (and your hand's) temperature, and a shiny one
  reflects the camera back at itself, so the map it records is not what the lens adds to a
  scene and part of the ring stays. Now: something matte, flat and not shiny (cardboard, a book
  cover, a wall) close in front of the lens, filling the view, near but not touching — after the
  camera has run 5–10 minutes. A tester saw some ring left after calibrating on 2.17.8:
  calibrate again this way. The correction is taken at one temperature, so a scene far warmer
  or colder than the target can still show a little.

## 2.17.8 — 2026-12-13
- **Fusion without a calibration starts at the right size.** Until the zoom has been set (by the
  calibration wizard or the align sliders), the overlay now takes it from the optics — the phone
  camera's field of view as Camera2 reports it and the thermal camera's focal length — instead
  of a fixed 1.6×, which was about 25 % off for a MAG160 or 4117 (≈ 2.2×) and a Tiny1C (≈ 1.3×)
  on a typical main camera. AI 對齊 (wide search) moves the overlay but does not scale it, so
  this is what lets it line up without a calibration. A calibration, or sliders already moved,
  keep their own zoom; Reset in the align panel goes back to the optics' value.

## 2.17.7 — 2026-12-13
- **Flat field calibrates on any lens.** 2.17.6 refused most calibrations with "the view was not
  uniform": it wanted the pattern to be round, and a stock lens's leftover pattern (fixed-pattern
  noise, a tilt from the camera's warm side) never is. Now it is refused only when the view
  changed during the few seconds (something moved — the message says by how much) or spans more
  than 25 °C (a lamp, a hand); anything else is saved, with the largest correction shown, and
  "no ring to speak of" when it is under 0.3 °C. Pointing it at something that is not uniform is
  up to you: Clear undoes it.
- **Zoom readout.** While two fingers pinch, the zoom (e.g. 2.3×) shows at the top of the
  picture, and for a second after.
- **Pinch in wide-search fusion.** Wide search zooms with two fingers as well as with +/−; the
  picture follows the fingers between frames.

## 2.17.6 — 2026-12-13
- **Less ghosting.** Testers saw trails in the plain thermal view, and switching Temporal denoise
  off cured them: low-contrast detail that moves a little each frame was partly taken for noise
  and smeared, worst while panning. The filter now counts smaller changes as motion and no
  longer lets a pan inflate its noise estimate. On a real MAG160 indoor frame, what stays of the
  previous frame during a pan drops from 12–22 % to 3–7 %, for slightly less noise reduction on
  still scenes. Also in the recording player.
- **Smooth zoom.** Pinch the thermal picture to zoom in on any spot, up to 8×, and drag to look
  around (one finger while SPOT is off); a see-through 1× button glides back. It follows your
  fingers at the screen's refresh rate, whatever the camera's frame rate. Display only:
  readouts, the colour range, snapshots and recordings keep the whole frame. Works in the fusion
  overlay modes too; wide search keeps its +/−.
- **Tiny1C / Tiny1B: the module's temporal filter (TNR).** A tester's Tiny1C still left trails
  in low gain with the app's filter off, which points at the module's own filter. The menu now
  sets it: Default, Off, 1–3. It is not saved in the module, so a replug without the app brings
  its default back; the diagnostics show the level the module started with and after each gain
  switch.
- **Flat field for a bigger lens.** A bigger or add-on lens can leave a ring: the edge reads
  colder than the centre (about 3 °C on a tester's Tiny1C). Fill the view with something uniform
  (a sheet of paper, the lens cap), tap Calibrate in the menu and hold still for a few seconds:
  the ring is taken off every frame, readings and recordings included, relative to the centre.
  Kept per camera and gain, it can be switched off or cleared, and nothing is written to the
  camera (the module's own lid calibration lives in its flash, so it is left alone). Exact at the
  temperature it was made at, approximate further away; a view that is not uniform (a step, a
  tilt, a warm object) is refused.
- **Tiny1C / Tiny1B: auto FFC interval.** The menu sets how often the module recalibrates on its
  shutter: Default, every 30 s / 60 s / 2 min / 5 min, or Off (only when you tap FFC). It sets
  the module's own schedule, so the app never shutters on top of it; not saved in the module.
- **Back no longer leaves the app by accident.** Back (or the edge swipe) closes the menu or the
  palette grid first, as testers expected; on the picture it asks for a second back within 2 s
  before leaving.

## 2.17.5 — 2026-12-12
- **Hikvision TB-4117: smoother, found faster.** The stream search on first connect tries the
  module's temperature streams first (coding 2 and 4, H.264 format first — 25 temperature
  frames/s on a tester's unit) and stops at the first one that runs at full speed: a few seconds
  instead of about a minute of ~2 fps snapshots. It waits for the camera to send again after
  each switch (it can go quiet for seconds), so a working stream is no longer missed and a
  slower one picked. The best stream is kept the moment it is found, so unplugging or closing
  the app mid-search no longer starts it all over on the next connect, and a new search never
  replaces a faster stream with a slower one.

## 2.17.4 — 2026-12-12
- **Faster**: Thermal SR's range guard and colouring take about half the time; frame
  interpolation's motion estimate runs on four threads (about 40 % less time); DDE no longer
  allocates 18 large arrays a frame (fewer garbage collections). The pictures are the same as before.

## 2.17.3 — 2026-12-12
- **Thermal SR on the NPU for the InfiRay Tiny cameras** — the 256×192 Tiny1C / Tiny1B / Tiny2C
  now get Thermal SR on the phone's NPU too (MediaTek Dimensity, Snapdragon 8 Gen 2 and later;
  Android 12+), as the MAG160 already did. It runs v6, the model the GPU runs: v7 does about
  2.5× the work, and at 2.56× the MAG160's pixels it would not keep up with the Tiny's 25 fps.
  On a tester's phone the GPU managed about 10 fps at this size. The Debug overlay shows
  `SR NPU v6` (Tiny) or `SR NPU v7` (MAG160). Untested on hardware so far.
- The APK is about 36 MB larger (the Tiny models for each NPU).

## 2.17.2 — 2026-12-12
- **Thermal SR shows where it runs**: under the fps readout, `SR NPU`, `SR GPU` or `SR CPU` says
  which processor upscaled the frame; it is hidden while SR is off.
- **Hikvision TB-4117: fewer freezes in the 25 fps stream** — on some phones the USB read fails
  about ten times a second. After each failure the app paused 20 ms, which lost data: the stream
  ran at about 21 instead of 25 fps and froze for seconds at a time. A single failure is now read
  past at once; when the stream still stops for over 1 s, temperature snapshots fill in until it
  is back. The diagnostic report counts the stream's gaps (issue #4).

## 2.17.1 — 2026-12-11
- **Hikvision TB-4117: "Run stream test" no longer drops a working stream** — after its stream
  mode changes, the camera can send nothing for a while (about 40 s on a realme GT5). A test that
  found nothing usable because of that fell back to temperature snapshots at about 3 fps; it now
  goes back to the stream that ran before the test (issue #4).

## 2.17 — 2026-12-11
- **Now called LibreTherm** (formerly MagViewer / MAG160 ThermalCam), with a new icon. Same app id
  and signing key: installs over 2.16.1, settings and calibration stay.
- **Hikvision TB-4117: the 25 fps temperature stream comes back by itself** — for a few seconds
  after it is plugged in, 2.0 firmware answers no commands. The app read nothing then, forgot the
  temperature stream its test had found and ran the one-minute test again, or stayed on
  temperature snapshots at about 2 fps. It now waits up to 10 s for the camera to answer, keeps
  the stream's original setting with it, and gives the stream 6 s to start (issue #4).
- **Shared with LibreTherm Desktop**: the `.mgt` reader and writer, the auto-range glide, AUTO γ
  and rotation are now one code base for phone and PC, so recordings stay interchangeable.
- **MAG160**: *Save fusion debug data* also saves the camera's raw frame in the factory `.ddt`
  format, for checking the desktop app's MAG160 bridge.

## 2.16.1 — 2026-12-11
- **AI align: no more wrong distances close up** — the alignment net's answers now have to be confident before they move the overlay (a lock from 0.4, held down to 0.2; 2.16 took anything above 0.05). Close up, weak false matches used to drive the distance to the 0.4 m limit; now, when nothing matches, the overlay stays at the lens-focus distance (no `AI` after the reading). The correction across the parallax line now grows with nearness instead of stopping at a fixed limit, and fades away while nothing matches. Close-range accuracy still depends on the calibration: calibrate at 0.5 m and 2 m as well as far away.
- **AI align on the NPU** — the alignment net's convolutions run on the NPU (MediaTek, and Snapdragon 8 Gen 2 and later — untested on hardware), the matching after them on the CPU; the first use checks it against the CPU net and falls back by itself if it is off or slower. The two CPU cores it used are free again.
- **Debug overlay**: where the align net runs and its time (`align NPU … ms`), the app's NPU share, the battery temperature and Android's thermal headroom — to see whether a long session heats the phone up. The AI speed test reports the align net on the NPU too.

## 2.16 — 2026-12-10
- **Thermal SR on the phone's NPU** — on Android 12+ phones with a MediaTek Dimensity or Snapdragon 8 Gen 2 / 8 Gen 3 / 8 Elite / 8 Elite Gen 5 NPU, the built-in full Thermal SR runs on the NPU, which is otherwise mostly idle. On a Dimensity 9300 the network takes about 10 ms a frame instead of 33–42 ms on the GPU. The NPU runs **v7**, a larger model (about 2.5× the work of v6, +0.3–0.4 dB on the test set) that only an NPU can afford; phones without one keep v6 on the GPU / CPU. The first use checks the NPU's picture and speed against the GPU (about a second, once per orientation) and falls back by itself if either is off; the Debug overlay shows `SR NPU v7` when it is in use. Snapdragon support is untested on hardware so far.
- **Wide view: AI colouring (test)** — a network that takes the thermal frame and the visible frame of the same moment and draws the thermal image lined up with the camera view at 4×, in place of Thermal SR. A *Thermal delay* slider pairs the frames; *AI on the GPU (Vulkan)* picks the faster of GPU and CPU (see the AI speed test).
- **Wide view: AI align + SR** — an alignment network measures how far the thermal overlay is off the visible picture and corrects it while Thermal SR keeps running; it also reads the distance from the picture (shown as e.g. `≈0.62 m AI`), so a wrong lens-focus reading no longer misplaces the overlay. It runs on its own thread, so the picture does not wait for it.
- **AI speed test** in the drawer times the AI models on this phone (GPU, CPU, NPU); fusion debug bursts can now be shared as one zip or deleted from the drawer.
- The APK is larger (about 230 MB) because it carries the NPU runtimes and the Snapdragon models; native libraries are now unpacked at install.

## 2.15.8 — 2026-12-07
- **MobIR 2S: no picture after 2.15.7 fixed** — 2.15.7 sent the 2S range 0, but the 2S has a single range, range 1; range 0 is an empty slot (its settings read blank), so the module streamed one flat value (16380) and the picture never came back, in Guide's own app either, because the module remembers the range. 2.15.8 sends range 1 again (only when the module reports another one), so plugging a 2S in brings its picture back. The 2T is still sent no range.
- **MobIR 2S: no focus commands and no gain chip for now** — the AF button, auto AF and volume-key focus are off for the 2S / 2T. Focus worked, but the 2S they were used on measures one temperature everywhere since a later plug-in (Guide's own app too); until the cause is known, MagViewer sends the module only its range and FFC. The 2.15.6 frozen-picture watchdog is off for it as well.
- The Debug overlay shows the module's own data for the MobIR (sensor temperatures, AD offset, range, firmware); the readout rate field has an **OK** button for keyboards without Done.

## 2.15.7 — 2026-12-05
- **MobIR 2S flat picture fixed** — high gain (−20…150 °C) sent the wrong range number and put the module in its 100…600 °C range, where a room-temperature scene reads as one flat value; that is why the picture went flat while Guide's own app still worked. High gain now sends range 0, low gain range 1 (the 2S never switched to 100…600 °C before — the SDK refused the number sent). Plugging the camera in sets the right range again. The 2T is no longer sent a range at all.
- **Slower readout refresh** — the MIN / MAX / CTR / ROI numbers now refresh at 2, 1 (default) or 0.5 Hz; live and 4 Hz were too fast to read. The MAX / MIN markers now move at the same pace.
- **Labels upright however you hold the phone** — the temperature labels on the picture turn with the phone (the app itself stays portrait), so they read upright in landscape or upside down too.
- **Screen stays on while a camera is connected.**

## 2.15.6 — 2026-12-05
- **MobIR 2S frozen-picture watchdog** — after a while of use a 2S kept sending the same flat frame (unplugging did not bring it back; the cause is still open). Now the viewer notices (every frame identical, or one value everywhere): it runs an FFC after 4 s, and if the picture is still frozen it reconnects the camera after 10 s. Commands to the module (AF, focus, FFC, range) now go out one at a time, and the Debug overlay shows the module's raw Y16 range and how many frames in a row were identical.

## 2.15.5 — 2026-12-05
- **MobIR 2S manual focus that you can stop on** — a volume key press now moves the lens one step (the 2S ignored the finer step 2.15.4 used for a press), and holding a key steps every 0.3 s instead of racing past the focus. The notice no longer shows a lens position (the module does not report one).

## 2.15.4 — 2026-12-05
- **SPOT only when you ask for it** — tap the SPOT readout to switch it on, then tap the picture for a spot or drag for an area; touching the picture otherwise does nothing. Tap SPOT again to switch it off.
- **Playback looks like the live view** — `.mgt` captures are drawn with the same temporal denoise and upscaling (Thermal SR with the frames before, Anime4K, bicubic or native) as the live view; the numbers are still the recorded ones.
- **Manual focus with the volume keys (MobIR 2S / 2T)** — up focuses farther, down nearer; a press is a fine step, holding moves in big steps, and the lens position is shown. Elsewhere the volume keys work as usual.

## 2.15.3 — 2026-12-05
- **MobIR 2S ranges as in Guide's own app** — high gain −20…150 °C, low gain 100…600 °C (it showed −20…400 °C), or auto. The MobIR 2T has a single range, so its gain chip is gone.

## 2.15.2 — 2026-12-05
- **Autofocus for the Guide MobIR 2S / 2T** — the 2S has a motorised lens, which MagViewer never drove, so its picture stayed blurry. Now it focuses after connecting and whenever the camera holds still on a new scene (menu: Autofocus), and the **AF** button next to FFC focuses at once.
- **Pause, snapshot and record are icons**, making room for AF.
- MobIR 2S: low gain uses the range the SDK lists for the 2S, and visible fusion uses the 2S's 25° lens (it had the 2T's 56°).

## 2.15.1 — 2026-12-05
- **Two frame rates while frame interpolation is on** — beside the readouts, `IR` is the thermal camera's frame rate and `MEMC` the rate on screen, in-between frames included.
- Simplified Chinese: frame interpolation is now called 补帧 (was 插帧).

## 2.15 — 2026-12-05
- **Gain switch for the InfiRay Tiny1C / Tiny1B / Tiny2C** — a chip above the picture picks high gain (finer, up to ~150 °C), low gain (up to ~550 °C) or auto, which switches like InfiRay's own app: low gain when 10 % of the picture stays above 130 °C for 5 s, back to high when 95 % stays below 110 °C. Remembered per camera; the manual range slider follows the gain's span.
- **Guide Sensmart MobIR 2S / 2T (experimental)** — supported through the vendor's SDK, but not yet tried on a real camera. Reports welcome.
- **Upscaling button at the bottom right** — Thermal SR (now the default), Anime4K, bicubic or the sensor's own resolution, each with its output size; the Thermal SR model sizes are in the same menu. The frame rate moved next to ε, beside the readouts.
- **Readout refresh rate** (menu) — typed in Hz, 0.1 – 10 (default 1), then **OK** (closes the keyboard), for the MIN / MAX / CTR / ROI numbers and the MAX / MIN markers, so they stay readable.
- **Lighter on the phone** — recording no longer holds up the live picture; nothing is processed in the background unless recording; frame interpolation reuses its buffers and threads; the multi-frame Thermal SR history resets after a shutter (FFC) or a scene change, so it no longer blends in the old picture. A duplicate model and unused libraries are gone from the APK.
- Simplified Chinese: FFC is now 打档刷新.

## 2.14 — 2026-12-04
- **New app id** — the app now installs as `io.github.delphicchen.openthermal`; the old `com.magnity.viewer` used the module vendor's domain. Android treats it as a different app: it installs next to MagViewer 2.13.3 and earlier instead of over it, with fresh settings. Before switching, export the fusion calibration in the old app (menu → calibration → Export…) and import it in the new one; imported Thermal SR models need importing again (their folder is now `Android/data/io.github.delphicchen.openthermal/files/model/`). Then uninstall the old app.

## 2.13.3 — 2026-12-04
- **Zoom in wide search** — see-through +/− buttons over the picture zoom in around the thermal image, up to where it fills the screen (the phone camera sees a much wider field than the thermal lens). The zoom crops the composition instead of enlarging the picture, so the thermal image is drawn with more pixels; tap readouts, markers and snapshots follow the zoomed view.

## 2.13.2 — 2026-12-04
- **Range guard for Thermal SR** — every upscaled pixel is now kept within the temperatures the
  sensor read in its 3×3 neighbourhood (±1 % of the colour bar). The network can still sharpen
  an edge, but it can no longer draw a spot hotter or colder than anything around it: ~95 % fewer
  invented hot spots on held-out thermal frames, at no cost in accuracy or sharpness (<1 ms per frame).
- **Sharper multi-frame Thermal SR** — with fake heat handled by the guard, all three sizes switch to
  the sharper v6b checkpoint (v5's heavier blur and noise on every training burst) that 2.13.1 had
  to pass over: edges ~2 % and fine detail 5–7 % above v5 on real MAG160 frames, still ~0.2 dB
  closer to the ground truth than v5.

## 2.13.1 — 2026-12-04
- **Sharper multi-frame Thermal SR** — 2.13's v6 was ~6 % softer than v5 at edges on real
  MAG160 frames, with some blotchy mottling. All three sizes are retrained on bursts that also
  include v5's heavier blur and noise chain. Edges and fine detail are now within ~1–2 % of v5,
  with fewer invented hot spots than v5 and still 0.3–0.6 dB closer to the ground truth.

## 2.13 — 2026-12-03
- **Multi-frame Thermal SR (v6)** — the built-in super-resolution (all three sizes) now reads the
  current frame and the two before it: consecutive frames add detail a single frame lacks and
  average out noise. On held-out thermal frames it is about 1–1.4 dB closer to the ground truth
  than v5, with fewer invented hot spots, for 0.3–1.2 % more work. A v5 package loaded with
  **Load SR model (.zip)…** still works; the v5 models are kept in `sr_train/models/v5/`.
- **Thermal SR on its own thread** — the super-resolution runs alongside the rest of the frame
  processing instead of after it, so the frame rate is set by the slower of the two, not their
  sum. Debug shows dropped frames.
- **Frame interpolation ×2** (menu, off by default) — an in-between frame from optical flow on
  the thermal field doubles the picture rate. Display only: readouts, snapshots and recordings
  use real frames; the picture shows about half a frame later. On Android 13 and newer the GPU
  draws the in-between frame; the CPU still finds the motion.

## 2.12.1 — 2026-11-27
- **New palette: black hot** — gray reversed, hot is black (after gray in the list). The
  palette grid is now full 3×3; tap the palette button again to close it.

## 2.12 — 2026-11-27
- **AUTO contrast (γ)** — an AUTO button at the end of the colour bar: γ follows the scene so its
  median temperature gets the palette's middle colour (γ ½…2, glides smoothly). Dragging the
  handle or double-tapping goes back to manual.
- **Palette picker with previews** — the palette button shows the live picture in all eight
  palettes as a 3×3 grid over the image; tap one to pick it (✕ closes). Without a temperature
  picture the list shows a colour strip beside each name.

## 2.11.4 — 2026-11-21
- **HIK 4117 (newer firmware): MIN no longer stuck at 0.0 °C in the top-left corner** — pixels
  the module sends as exactly 0 are filled from their neighbours.
- **Recording no longer drags the live frame rate down** — the video is composed and encoded on
  its own thread; frames that arrive while it is busy are left out of the video only.

## 2.11.3 — 2026-11-15
- **The bottom line shows the displayed resolution too** — e.g. `120×160 → 480×640`, so it is
  clear that upscaling is running; it used to show the sensor size alone.

## 2.11.2 — 2026-11-14
- **Fusion button on the main screen** — next to the palette, highlighted while fusion is on; its
  settings stay in the menu.
- **Colour bar labels no longer clipped**; the action buttons are a little lower to make room.
- **New app icon.**

## 2.11.1 — 2026-11-14
- **Fixed a crash in the calibration wizard** — opening the keyboard for the lens spacing squeezed
  the image so narrow that drawing the colour bar's contrast knob threw.

## 2.11 — 2026-11-14
- **Simpler fusion calibration** — the calibration wizard no longer needs measured distances:
  enter the spacing between the phone's lens and the thermal lens (one ruler measurement), align
  once far away and once or twice up close, and the app works the near distances out from the
  parallax. The measured four-distance run is still there under **Advanced**, and existing
  calibrations are untouched.

## 2.10 — 2026-11-14
- **Sharper built-in Thermal SR, fewer invented hot spots** — all three sizes (full / medium /
  lite) get new v5 weights: same network and speed, trained re-parameterised and distilled from a
  40× larger teacher (`sr_train/PLAN_V5.md`). On held-out thermal frames: +0.1–0.2 dB PSNR and
  5–18 % fewer invented peaks than 2.9's models.

## 2.9 — 2026-11-14
- **InfiRay Tiny1C and Tiny1B** (256×192, USB) through InfiRay's IRUVC Android SDK 1.4.2:
  temperatures, FFC and emissivity.
- **Hikvision TB-4117-3/S: full support.** On newer firmware MagViewer finds the module's
  temperature stream by itself on first connect (a few seconds) and shows it live at up to 25 fps,
  then starts in it straight away; FFC and emissivity are sent to the module. Older firmware
  (V5.x) speaks an older protocol, now decoded for reading: temperatures at ~3 fps (FFC and
  emissivity not yet). Before the first temperature frame the
  module's own video is shown.
- **ROI: drag a box** on the image for its mean temperature (tap = SPOT, now with its value on
  the picture); in the live view, captures and `.mgt` playback.
- **Contrast (γ) handle on the colour bar** — drag it, double-tap for 1.00 (the slider in ☰ is
  gone). Mirror is remembered per camera.
- **Auto range keeps hot spots**: the hot end follows the 99.9th percentile plus 4 % headroom;
  a warm object filling the frame is no longer a flat white patch.
- The image keeps its size: one status line under the buttons (details moved to Debug), and the
  readout row never wraps.

## 2.8 — 2026-10-27
- **Runs on Android 10 and later** (2.7 needed Android 13). HarmonyOS 2–4 may work (not
  tested); HarmonyOS NEXT / 5 does not install APKs. Before Android 13 the app follows the
  system language.
- **Thermal SR model size: Full / Medium / Lite** in the menu — Medium and Lite are built in
  and do a little over half / about a quarter of the network work per frame: a cooler phone
  and longer battery for a slightly softer picture. When Thermal SR cannot keep up, the app
  swaps v7 for v6 first (2.17.11), then steps down one size at a time, then to Anime4K. **Load SR model (.zip)** files a model under
  its size by itself.
- **Minimum span (auto range)**, 1.0 °C by default, adjustable 0.2–3 °C in the menu with an
  explanation: a nearly uniform scene no longer stretches sensor noise into blotches and false
  texture. Recorded `.mgt` captures play back with the same range.
- **Hikvision TB-4117-3/S (USB) — diagnostic support**: a temperature image from the module's
  radiometric snapshot (a few frames per second) and a **Run stream test** report to send back.
- MAG160 USB permission on Android 10–12 fixed; geo-tag on Android 10 no longer crashes when
  location is toggled. The Debug overlay shows the app's CPU load and, where the phone exposes
  it, the GPU load.

## 2.7 — 2026-10-23
- **InfiRay Tiny2C support** (AC020 UVC, 256×192) next to the MAG160 in the same app, through
  the vendor's AC020 Android SDK 1.1.5: temperature, FFC and emissivity. For a UVC camera
  Android needs the **Camera** permission before USB access — allow both. Not done yet: the
  vendor's 30 s warm-up compensation and high/low gain switching (fixed high gain, −15…150 °C).
- **Thermal SR at any frame size** — the built-in model also runs on the Tiny2C. When it cannot
  keep up with the camera (under ~⅔ of its frame rate), MagViewer switches to Anime4K once and
  says why; pick Thermal SR again to keep it.
- **Detail enhancement (DDE)** in the drawer — local contrast and edges brought out, flat areas
  quieter. Display only; while it is on, colours no longer scale linearly with °C.
- **CTR** — a centre crosshair with its temperature (mean of the centre pixels), as a readout and
  in snapshots and videos. Tap CTR under the image to hide it.
- **Steadier auto range** — the colour range glides (~0.4 s) instead of jumping every frame, so
  the picture no longer pulses when something warm enters or leaves.
- **MAG-Mx calibration download retries** — when the first-connection download breaks off
  (error −2: the USB transfer failed, typical of thin 4-pin cables or weak OTG power), MagViewer
  relinks and tries twice more, and the error says how far it got. Once a download succeeds it
  is cached for good.
- Debug overlay shows what drew each frame (path, size, change per frame, Tiny2C SDK counters);
  the Simplified Chinese UI uses Chinese palette and upscaler names.

## 2.6 — 2026-10-12
- **Calibration wizard** — a guided fusion calibration: one far point, then 1 m, 0.5 m and
  0.3 m. Enter the measured distance first and X/Y start where the fitted line predicts, so
  only a nudge is left; ZOOM is worked out from the phone's lens data. The summary marks any
  point more than 3 px off the line for a redo, and the old calibration is replaced only when
  you finish.
- **Steadier close-range fusion** — with three or more calibrated distances the overlay follows
  the best-fit line in 1/Z instead of passing through every saved point, so one badly aligned
  point no longer bends the whole curve. Existing calibrations get this too.
- A lens focus reading that contradicts the other points (some lenses misread very close or
  plain targets) is left out of the autofocus distance map.
- Focus diagnostics in the drawer: AF state, the AF regions the camera actually uses (drawn on
  the image) and the active physical lens; a debug button saves 10-frame fusion bursts.

## 2.5.2 — 2026-10-10
- **First connection fixed** — on a phone that had never linked that camera, connecting
  failed with `startProcessImage failed`: the app started streaming while the camera's
  calibration file (~1.8 MB) was still downloading. It now waits for the download and
  shows its progress in the status line.

## 2.5.1 — 2026-09-29
- **Crash fixes** — no more crash when unplugging the camera mid-stream (the SDK and the app
  could release the same USB link twice), on launch with the camera already attached, or
  from a quick unplug/replug starting a new connection before the old one was closed.
- Picture no longer smears for ~2 s after a shutter (FFC) or a fast pan.

## 2.5 — 2026-09-27
- **Interface language** — English, 繁體中文 or 简体中文, picked in the drawer or under
  Android's per-app language settings; *System* follows the phone. Switching is instant and
  keeps the camera connected. Measurement and product terms (MIN / MAX / CTR / SPOT, FFC, ε,
  Thermal SR, Anime4K, MSX…) stay in English in every language.

## 2.4 — 2026-09-26
- **New built-in Thermal SR model (v4)** — trained on a °C sensor view with L1 + spectrum +
  gradient loss and no GAN (2.3 shipped a GAN-trained model). On 38 real MAG160 frames it
  invents fewer hot spots than the previous v3 training run (5.0 vs 5.9 per frame), and the
  worst one is far weaker (52 vs 129 levels).
- **Load SR model (.zip)…** in the drawer imports a trained model package without
  rebuilding the app; *Use built-in* goes back. The status line says which one is running.
- Runs both 1-channel and 3-channel SR models; faster native glue, frame timing moved to a
  Debug overlay.
- Faster visible-light fusion: table-driven, parallel, one frame copy.

## 2.3 — 2026-09-24
- **Temperature captures** — snapshots and recordings can also write a `.mgt` file holding
  every pixel's °C; *Open temperature capture…* replays it: scrub the frames, tap any
  position to read it ([format](android2/docs/THERMAL_CAPTURE.md)).
- **Fusion crosshair** over the visible camera's AF window — the patch the Auto object
  distance is measured on.
- Leaving the calibrated distances now **offers an Align button** instead of opening the
  alignment panel by itself, and the range test allows ±0.5 m instead of a fixed step in 1/Z.
- Alignment is **interpolated between the saved distances**; centre-weighted AF, focus-driven
  auto distance, calibration export/import, and a thermal-aware gate for the edge overlay.

## 2.2 — 2026-09-18
- **Visible-light fusion (beta)** — MSX edges, Blend and Wide search, with the alignment
  calibrated at several distances and object distance from auto focus / manual / ∞.
- Bilateral denoise 4.7× faster; spatial denoise switches off while Thermal SR is on.

## 2.1 — 2026-09-17
- **4× AI super-resolution** — a thermal-tuned Real-ESRGAN model bundled in the APK, run on
  the GPU with ncnn + Vulkan.
- Adjustable emissivity, optional geo-tag, and settings that survive restarts.

## 2.0 — 2026-09-16
- First release: live 15 fps absolute temperature, MIN / MAX / SPOT, colour bar with auto or
  manual range, snapshots and HEVC recording, Anime4K GPU upscaling, 8 palettes, rotation /
  mirror, temporal + spatial denoise and on-demand FFC.
