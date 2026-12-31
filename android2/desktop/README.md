# LibreTherm Desktop (Windows / Linux)

The desktop viewer ([PLAN_DESKTOP.md](../../PLAN_DESKTOP.md)): it plays the phone app's
temperature recordings (`.mgt`, saved next to a snapshot or recording in Download/LibreTherm)
with the phone's own pipeline code — palettes, display γ, auto range, temporal denoise, DDE —
reads temperatures anywhere in the picture, and shows and records the UVC thermal cameras
(InfiRay Tiny1C / Tiny1B / Tiny2C) through the system's own camera driver and the MAG160
through its factory SDK run in an ARM64 emulator (`native/magbridge/`,
[PLAN_MAG160_WRAPPER.md](../../PLAN_MAG160_WRAPPER.md)). Thermal SR (×4) runs on the GPU
(Vulkan: Intel, AMD, NVIDIA; Intel GPUs and NPUs also through OpenVINO) or the CPU.

## Use

- **Open…** or **Ctrl+O** opens a `.mgt`, ▾ beside it one opened recently; so does
  dropping it on the window, or naming it on the command line.
- **Space** plays / pauses (the recording's own timing, 0.25–4×), **← / →** step a frame,
  **Home / End** jump to the ends.
- The **wheel** zooms the picture about the pointer, a right- or middle-drag moves it, **Ctrl+0**
  shows all of it; **F11** is full screen, **Esc** leaves it; **Ctrl+R** records a camera.
- The picture shows max (red), min (blue) and the centre; a click on one's readout under the
  picture hides its mark (or **Marks on the picture**), in snapshots, reports and videos too. The
  pointer reads the temperature under it. **Tools**: *Spot* — a click pins a spot
  (S1, S2 … up to 8), a click on it again removes it; *Box* — a
  drag draws a box (up to 8, mean / max / min each; a click on one removes it); *Profile line*
  — a drag draws the line A → B and opens its chart; pointing at the chart marks the place on
  the line. **Charts** shows the frame's histogram and the profile under the picture. **Values table**
  lists max, min, centre, spots and boxes: in the window a small table you can drag, in
  snapshots, reports and videos a strip under the picture that also has each box's and the
  line's mean, max and min. **Text size** is for the labels and the values.
- **Save report…** (or **Ctrl+P**) writes one HTML file, and the picture as PNG beside it: the
  picture with its marks, what and where each spot, box and the line read, how they compare,
  and their trends over the recording (or since the camera was opened) with linear trend
  lines. Any browser opens it, or prints it to PDF.
- **Snapshot** (or **Ctrl+S**) saves the picture with its marks as PNG and the frame's
  temperatures as a one-frame `.mgt` (Pictures/LibreTherm unless **Snapshot folder…** picks
  another). **Export frame CSV** writes the frame's °C per pixel; **Export every frame's
  readouts** writes, per frame of a recording, max, min, centre, each spot and each box.
- **Emissivity**: off, the file's or the camera's own; on, a value (0.10–1.00) and the
  reflected (surroundings) temperature. It is converted on this computer (8–14 µm band
  radiance) — nothing is written to a camera — and applies to the picture, every readout,
  snapshots and CSVs. Recordings keep the camera's own readings and ε.
- **°C / °F** (Settings): the unit every reading, label and typed temperature uses. CSVs
  and recordings stay in °C.
- **Orientation**: ↺ / ↻ turn the picture 90°, **Mirror** flips it left–right (the phone's
  order: turn, then mirror). Remembered for recordings and for each camera; the readouts, marks,
  snapshots and CSVs use the turned picture, and a recording is saved turned as shown, as the
  phone's are — so it is locked while recording. Marks are cleared when it changes.
- **AUTO γ** (under Display γ): γ follows the scene so its median temperature gets the
  palette's middle colour (the phone's colour-bar AUTO: γ = ln m / ln ½, m held to 0.25…0.71,
  gliding over ~1 s); dragging the γ slider turns it off.
- Readouts always come from the recorded temperatures; denoise, DDE and smoothing change only
  the picture. Settings are kept between runs.
- **Find cameras** lists the cameras; a click on one shows it live. **Record** writes every
  frame to a `.mgt` (the phone's format) and the picture with its marks and colour bar to an
  `.mp4` of the same name — or only one of the two (**Record as**) — in Videos/LibreTherm unless
  **Folder…** picks another; **Stop** closes them. With frame interpolation on, the video has the in-between pictures too. Nothing to install: V4L2 on Linux, Media Foundation on Windows.
  A camera that is not a thermal one is listed too, its brightness shown as °C — a test of the
  path only.
- **Export as MP4…** (Measure card, or **Ctrl+E**) turns an opened `.mgt` into a video, each
  picture as shown now: palette, Thermal SR, denoise, DDE, frame interpolation, marks and colour
  bar. Every frame is drawn however long that takes; the video runs at the recording's own speed.
- **Flat field** (processing panel, with a camera shown): a bigger or add-on lens's ring — the
  edge colder than the centre — learnt from a few seconds of something uniform and taken off
  every frame before the display and the recording (`FlatField.kt`, shared with the phone).
  Kept per camera in `%APPDATA%\LibreTherm\flat` or `~/.config/LibreTherm/flat`; nothing is
  written to the camera.
- **MAG160**: the first time, LibreTherm asks for the Magnity SDK — `libcoresdk.so` (arm64) or
  the phone app's APK, which it is taken from; it is not shipped. Linux: the .deb's udev rule
  gives the logged-in user the camera. Windows: the camera needs the WinUSB driver (Zadig:
  pick the MAG160, WinUSB, Replace Driver) — the factory MAG-Mx software then no longer sees
  it until its driver is put back. **FFC** runs a shutter calibration.
- **HIK 4117**: the phone app's own `Hik4117Source.kt` on Android USB stand-ins over libusb
  (`src/main/kotlin/android/hardware/usb/`, `native/usb/`). As on the phone, the stream test
  that looks for a live temperature stream runs by itself the first time (about a minute,
  ~1 frame/s meanwhile). Linux: the kernel's UVC driver is set aside while it runs; the .deb's
  udev rule gives the user the camera. Windows: it needs the WinUSB driver (Zadig), like the
  MAG160 — the vendor's software then no longer sees it until its driver is put back.
- **Thermal Master P3 / P1**: the phone app's own `ThermalMasterSource.kt` on the same stand-ins
  (`ThermalMaster.kt`). High gain only (−20…150 °C), as on the phone; it takes about 3 s to
  start. Tested with a P3 on Windows 11; the P1 and Linux are untested. Windows: it needs the
  WinUSB driver, which the vendor's PC software already installs (else Zadig); one program at a
  time can use the camera. Linux: the .deb's udev rule gives the user the camera.
- **Thermal Master X3** (`3474:0020`, in testing, issue #99): an ordinary UVC camera, so no
  driver to install. Read at 384×290, 60 fps, which OBS shows as a moving picture; whether its
  rows are the picture or temperatures is not known yet, so each frame is looked at, and a
  picture is shown with a warning that its °C are not real. Its 384×578 (by its size the
  Tiny2C's layout) sends nothing on Windows and blocks the camera until it is plugged in again:
  never opened, by *Save raw frames* neither.
- **A UVC camera that shows nothing says why**: no picture for 8 s, frames of the wrong size,
  temperature rows that are all one value, or the system's error with its code (`0x…` on
  Windows) and the frames received before it. The camera list keeps a camera that does not
  answer, with the reason, and does not reopen the one in use. The Windows reader is tested
  against a stand-in camera under Wine: `sh native/tests/uvc_mf_test.sh`.
- **No thermal camera in the list** (a webcam alone counts as none): the start screen and the
  camera menu say so and list what is on USB — ids, name, kind, from the descriptors alone
  (`UsbSeen.kt`); ids we know are named.
- **Save raw frames** (the camera menu, under each camera on the system's driver; or
  `--raw-frames <#> <folder>`): a few undecoded frames of each uncompressed format and an
  `info.txt`, in one .zip in the snapshot folder — to add a camera or check a layout. The frames
  are pictures from the camera, and their info rows may hold its serial number.
- **Seek Compact / Compact PRO**: the phone app's own `SeekSource.kt` on the same libusb
  stand-ins (no vendor SDK; Compact `289d:0010` tested on Linux, PRO `289d:0011` untested).
  Linux: the .deb's udev rule gives the user access. Windows: needs WinUSB (Zadig).
  Temperatures are approximate (relative to an assumed 42 °C housing shutter, not factory
  calibrated).
- **Layout**: a toolbar (open, camera menu, FFC, spot / box / line, palette, AI SR,
  interpolation, snapshot, record, the side panel's switch); the readouts in a bar right under
  the picture; the side panel's cards **Display / Measure / Quality / Settings** (each folds, and the panel
  away); a status bar with the camera's rate, the pictures shown per second and the SR at work.
  The picture follows the window, in proportion or stretched (**Display**). The language is
  the system's or picked under **Settings** (English, 繁體中文, 简体中文), switched at once.
- **Thermal SR**: the phone's v9 networks (ncnn, `native/sr/`; `models/v9`, sr_train/PLAN_V9.md), each for
  every camera — **Lite** (32 channels), **Medium** (48), **Full** (64) and **Max** (64, 24
  layers: the sharpest, about 2.4 times Full's work; up to 0.3.24 these two were called Full (light) and Full,
  and the options and logs below still say `light` and `full`). They take the denoised frame, three
  raw ones aligned by the phone's own code (`v8_align.h`) and the picture averaged over the frames so far
  (`sr_accum.h`, `sr_finish.h`): that average starts again after a jump in a recording, a turned picture
  or a changed setting. **Auto** (model and
  device) times this computer once and remembers it: each model on a discrete GPU, or — with
  only an integrated one — on it and the CPU, keeping the faster; the CPU's thread count is
  timed too (a 4-core / 8-thread i5-8250U: 2 threads beat 7). That idle timing is checked
  again on live frames: there an integrated GPU shares the chip's power with the busy CPU and
  can fall well behind it (that laptop's UHD 620, 0.3.23's lite: 42 ms timed, 107–113 ms live, the CPU
  65–76), so when a model runs 30 % past its timing the other device gets a turn and the faster
  one live is kept and remembered. The model is the sharpest that runs within 75 % of the
  source's frame time. Without SR, or if it fails, the picture is smoothed ×4 instead and the panel
  says why.
- **MP4** (`Video.kt`, `native/video/`): H.264 by minih264, written by minimp4, the same code on
  both systems, so no codec has to be installed. Encoded on its own thread from the pictures the
  display got to (the `.mgt` has every frame), each with its own time; the size is the first
  picture's, a picture without upscaling enlarged to 480 lines or so.
- **OpenVINO** (`OpenVino.kt`, `native/sr/ov_net.h`): Intel's GPUs and NPUs run the same models
  several times faster than through Vulkan (UHD 620, 160×120, whole call, 0.3.23's models: lite 52 → 10 ms,
  medium 94 → 18, light 275 → 36, full 623 → 82). The graph is written from the ncnn files
  when a session opens, for the picture's size. Its libraries (`native/sr/fetch_openvino.sh`,
  ~60–75 MB) are an `openvino` folder in the packages, opened at run time; without it, or without
  an Intel device, nothing changes. Auto takes such a device only if its picture is the CPU's
  (within 16 of 255). `--sr-check` prints that comparison, `--sr-bench` the times;
  `LIBRETHERM_OPENVINO=<folder>` points at the libraries, `=off` does without. Linux needs Intel's
  OpenCL driver (`intel-opencl-icd`; after installing Intel's own .debs run `sudo ldconfig`); an NPU needs its driver (Windows 11). No NPU has been tried.
- **Windows ML** (`WinMl.kt`, `native/sr/wml_net.h`): AMD's Ryzen AI 300+ NPUs (VitisAI) and
  NVIDIA's RTX 30+ GPUs (TensorRT), Windows 11 24H2 and later. ONNX Runtime and the engine
  catalogue (`native/sr/fetch_winml.sh`, 22 MB) are a `winml` folder in the Windows package; the
  maker's engine is a download of Windows' own, made only when the user presses *Set up*. That
  runs in a process of its own (`--accel-setup <w> <h> [model,…]`, by hand too; its lines are kept
  in `%LOCALAPPDATA%\LibreTherm\winml\setup.log`, the runs before in `setup.1.log` … `setup.4.log`):
  each model is written as ONNX (`SrOnnx.kt`), compiled, compared with the CPU's picture and timed,
  and only what passed is used in the app. Each one is kept as soon as it passed, and serves the
  picture upright and turned. AMD's compiler is slow (HX 370, the float models: 23–29 minutes
  each), so there the user picks the models first.
- **int8 for AMD's NPU**: it turns a float model into bfloat16 (HX 370, 256×192, 0.3.23: light 39 ms,
  full 76 ms). `light` also comes quantised as on the phones, int16 activations and int8 weights
  (`src/main/resources/sr`, made by `sr_train/scripts/export_onnx_a16w8.py` from the same
  checkpoint), and is tried first; the float one, its PReLU written as Mul + Max, follows if the
  engine refuses it. On ONNX Runtime's CPU: at most 8 of 255 from the float picture, 0.4 on
  average. The v9 one has not run on an NPU yet. Intel's NPUs compute in FP16 or 8 bits, not int16: there
  OpenVINO keeps the float models.
  `LIBRETHERM_ORT=<libonnxruntime.so / onnxruntime.dll>` tests all of it on ONNX Runtime's CPU.
  `LIBRETHERM_FORMS=<0…6>` picks the graph's form, `LIBRETHERM_ACCEL_SLOW=1` shows the choice of
  models anywhere. AMD's NPU is confirmed on an HX 370, NVIDIA's engine not yet on any card.
  Ryzen 7040 / 8040 NPUs need int8 models of another kind and are refused.
- **CUDA, Linux** (`Cuda.kt`, the same engine code): GTX 16 / RTX 20 and later, driver 580+. Not in
  the packages: the button downloads ONNX Runtime and NVIDIA's libraries from PyPI (1.2 GB, each
  file checked by SHA-256) into `~/.cache/LibreTherm/cuda` (1.7 GB; delete the folder to remove
  it), then runs the same trial. The session lives in a process of its own (`SrWorker.kt`,
  `--accel-worker`), as ONNX Runtime can hang beside the window's drawing library. RTX A1000
  with a MAG160 at 15 fps, 0.3.23's full: 11 ms, Vulkan 24 ms (the card stays at a low clock there).
- **Frame interpolation ×2**: the phone's (`app/src/main/cpp/frame_interp.cpp`, in the SR
  library) on its own thread, so the next frame's SR runs meanwhile: an in-between picture of
  the last two frames rendered (frames SR had to skip don't matter), the real one half the time
  between them later — display only; readouts stay the real frame's. Rendering and
  interpolation run off the UI thread, which on XWayland can wait up to a second in the GPU
  driver while the window is not on screen.
- `LibreTherm --snapshot in.mgt out.png [frame]` renders one frame without a window and prints
  its readouts; `--live-snapshot <camera # | mag160 | tm | file.mgt> out.png [frames] [rec.mgt | rec.mp4 | -] [SDK]`
  does the same from a camera (listing them) or a recording replayed as one; `--camera <# |
  mag160 | file.mgt>` starts the window on one. `LIBRETHERM_SR=off | cpu | <GPU #>`,
  `LIBRETHERM_SR_MODEL=auto | full | light | medium | lite` (or a model file's path without `.param`), `LIBRETHERM_SR_THREADS=<n>` and
  `LIBRETHERM_EMIS=<ε>` override those settings for a run; `--sr-bench [runs]` times every
  model on the CPU and each GPU; `--pipeline-bench in.mgt [frames]` times each step of a frame
  (denoise, auto range, DDE, palette, interpolation, SR fill / net / palette) at the recording's
  size and at 256 × 192; `--sr-compare in.mgt full,light,lite <first> <frames> [dir]` runs the same
  frames through several models (flicker, edge sharpness, time, a PNG each); `LIBRETHERM_PROFILE=1` prints the render / interpolation
  times each second; `LIBRETHERM_LANG=en | zh-TW | zh-CN` and `LIBRETHERM_TAB=<0…3>` are for
  screenshots.
  `--export-video in.mgt out.mp4` is **Export as MP4…** with the saved settings,
  `--export-test in.mgt dir` runs a box, a line, a snapshot, both CSVs and one interpolated
  frame without a window; `--usb-test` lists the USB devices with the descriptors libusb
  gives (checked byte for byte against the kernel's copy in /sys).

## Run the builds

- **Windows**: `LibreTherm-desktop-<ver>-windows-x64.exe` is the whole app in one file: the first
  start unpacks it to `%LOCALAPPDATA%\LibreTherm\app\<ver>-<hash>\` (about 85 MB, a few
  seconds, with a small progress window), later starts run from there, and a new version removes
  the old folder. Or unzip `LibreTherm-desktop-<ver>-windows-x64.zip` and run
  `LibreTherm\LibreTherm.exe` in place. Both bring their own Java runtime; nothing to install.
  Not code-signed yet: SmartScreen may ask (More info → Run anyway).
- **Linux**: untar `LibreTherm-desktop-<ver>-linux-x64.tar.gz`, run `LibreTherm/bin/LibreTherm`.

## Build (on Linux, for both)

Its own Gradle build (not part of the phone app's): it compiles the phone's platform-free
pipeline files in place (`build.gradle.kts`, `include(...)`), so a fix there reaches both.
`src/main/kotlin/android/` stands in for the Android classes they name (Rect; Context,
SharedPreferences, Log, Bitmap and the USB host classes for `Hik4117Source.kt` and `ThermalMasterSource.kt`).

Needs a JDK 21 to run Gradle (Android Studio's JBR will do) and two full JDK 21 of the same
version with `jmods` — Linux for jpackage / jlink, Windows for the Windows runtime's modules
(e.g. Eclipse Temurin):

```
cd android2/desktop
JAVA_HOME=/opt/android-studio/jbr ./gradlew run --args="path/to/file.mgt"       # try it
JAVA_HOME=/opt/android-studio/jbr ./gradlew linuxTarGz windowsExe windowsDist \
    -PjdkLinux=/path/to/jdk-21-linux -PjdkWindows=/path/to/jdk-21-windows       # → build/dist/
```

The native parts are built by `native/build.sh` and all ride in the jar (`/native/<os>-x64/`),
unpacked at run time to a per-user cache folder:

| | Linux | Windows (MinGW-w64, Docker) |
|---|---|---|
| camera library (`uvcraw_*.cpp`) | host g++ | `uvcraw.dll` |
| Thermal SR (`native/sr/`, ncnn from source) | `libltsr.so`, Docker (Ubuntu 22.04) | `ltsr.dll` |
| MAG160 helper (`native/magbridge/`, Dynarmic) | `magbridge`, Docker (Ubuntu 22.04) | `magbridge.exe`, libusb static |
| MP4 writer (`native/video/`, minih264, minimp4) | `libltvideo.so`, Docker (Ubuntu 22.04) | `ltvideo.dll` |
| USB for the JVM (`native/usb/`, HIK 4117, Thermal Master) | `libltusb.so` (system libusb), Docker | `ltusb.dll`, libusb static |

Docker is needed. The sources they need are fetched on first use into `*/third_party/`
(git-ignored): `sr/fetch_ncnn.sh`, `magbridge/fetch_dynarmic.sh`,
`magbridge/fetch_win_deps.sh` (libusb's Windows build, zlib); `MAGBRIDGE_NCNN`,
`MAGBRIDGE_DYNARMIC` and `MAGBRIDGE_WINDEPS` point at copies elsewhere. The Linux parts are
built on Ubuntu 22.04 so that they run on glibc 2.35 and later. The first build of ncnn takes
some minutes per OS.

`LibreTherm.exe` is a small C launcher (`packaging/windows/launcher/`, MinGW-w64 in Docker, no
console window): it starts `runtime\bin\javaw.exe` on `lib\*` and passes its arguments on. Next to
`runtime\` and `lib\` it runs them in place (the zip); `windowsExe` appends the app folder to it as
a zip with a 48-byte trailer (offset, size, `<ver>-<hash>`, `MVPACK01`), which it unpacks once.

The Windows runtime is made by the Linux `jlink` from the Windows JDK's `jmods` (their
versions must match); the jars are the same, with Skiko's Windows natives. Checked under Wine
(snapshot and window); a real Windows PC is the test that counts.

`tools/make_test_mgt.py out.mgt [seconds]` (numpy) writes a synthetic recording to try it with.

## Tests

- `./gradlew test` (no camera, no native build): the shared pipeline — temporal denoise (still
  noise, ghosting on a pan), flat field, °C/°F, image ops, fusion calibration — the `.mgt` format
  phone ↔ desktop, and the HIK 4117 FRMI parser on synthetic frames. `PipelineGoldenTest` pins
  the display stages' exact output: a refactor must keep its hashes; a deliberate change updates
  them, with the reason in the commit.
- `sh native/tests/run.sh` (host g++): the SR range guard of `app/src/main/cpp/sr_core.h` —
  no output pixel beyond its 3×3 neighbourhood's range in the real frame.

## Third-party

Compose Multiplatform, Skiko, Kotlin and kotlinx.coroutines (Apache 2.0); ncnn, Dynarmic and
its parts, libusb, zlib and miniz — listed in [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md),
their licences in `packaging/legal/`, shipped as `legal/` (Windows) / `lib/app/resources/legal`
(Linux); the bundled Java
runtime (Eclipse Temurin, GPLv2 with the Classpath Exception) carries its notices in
`runtime/legal` (Windows) / `lib/runtime/legal` (Linux).
