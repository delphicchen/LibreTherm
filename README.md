<div align="center">

# 🔥 LibreTherm

### An open-source thermal camera app for USB thermal modules — on Android, Windows and Linux.

**English** · [繁體中文](README.zh-TW.md) · [简体中文](README.zh-CN.md)

*Formerly **MAG160 ThermalCam** / **MagViewer**. Old links still lead here.*

[![Android](https://img.shields.io/github/v/release/delphicchen/LibreTherm?filter=android-*&label=Android&logo=android&logoColor=white&color=3DDC84)](https://github.com/delphicchen/LibreTherm/releases)
[![Desktop](https://img.shields.io/github/v/release/delphicchen/LibreTherm?filter=desktop-*&include_prereleases&label=Windows%20%7C%20Linux&color=0078D6)](https://github.com/delphicchen/LibreTherm/releases)
[![Stars](https://img.shields.io/github/stars/delphicchen/LibreTherm?logo=github)](https://github.com/delphicchen/LibreTherm/stargazers)
![License](https://img.shields.io/badge/license-noncommercial-blue)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-support-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/delphicchen)

</div>

https://github.com/user-attachments/assets/5f7328e9-671a-42f1-88f8-34181e6ef837

Plug a USB thermal camera into the phone you already own, open one app and measure — with the
same palettes, measurements, AI super-resolution, recording and visible-light fusion whichever module
it is. No account, no ads, no watermark; free for non-commercial use.

## 📥 Download

| | |
|---|---|
| 📱 **Android 10+** (arm64) | From [Releases](https://github.com/delphicchen/LibreTherm/releases), the newest `android-v…`:<br>• **`LibreTherm-<version>-arm64.apk`** (about 77 MB) — for most phones. **Not sure? Take this one.**<br>• **`LibreTherm-<version>-arm64-snapdragon.apk`** (about 158 MB) — only for **Snapdragon 8 Gen 2, 8 Gen 3, 8 Elite, 8 Gen 5 and 8 Elite Gen 5** phones: it adds their NPU for Thermal SR and AI align. |
| 🖥️ **Windows 10 / 11, Linux** (x64, preview) | From the newest `desktop-v…`: a one-file `.exe` or a portable `.zip` for Windows, a `.deb` or a `.tar.gz` for Linux — details [below](#️-desktop-app-windows--linux--preview). |

Connect the camera (to a phone with a **USB-C OTG adapter**), open LibreTherm and allow the USB
permission — you're streaming.

> [!NOTE]
> Both APKs work with every camera and install over each other and over older versions, keeping
> settings and calibration. From 2.17.15 they are signed with LibreTherm's own release key
> (certificate SHA-256 `A8:73:90:73:…:DF:C0:D1:41`, rotated from the key of earlier versions), and
> the app is registered for Android developer verification. From 2.17.20 the app has **no Internet
> permission**: nothing in it, the vendor camera SDKs included, can send data off the phone.

## 📷 Supported modules

| Module | Resolution | Android | PC (preview) |
|---|---|---|---|
| Magnity **MAG160 / MAG-Mx / MAG-Cx** | 160×120 | ✅ Supported (factory SDK) | 🧪 The phone's factory SDK run in an emulator — streams on Linux (15 fps, FFC); you point it to `libcoresdk.so` or the APK; Windows needs WinUSB (Zadig) |
| InfiRay **Tiny2C** (AC020) | 256×192 | ✅ Supported (vendor AC020 SDK) | 🧪 Live view, untested on a unit |
| InfiRay **Tiny1C** / **Tiny1B** (USB) | 256×192 | ✅ Supported (2.9, vendor IRUVC SDK) | 🧪 Live view, untested on a unit |
| Topdon **TC001** (USB) | 256×192 | ✅ Works as a Tiny1C (user report, issue #45) — turn **Mirror** (the icon at the picture's top right) off once; it is remembered | 🧪 Live view, untested on a unit |
| Hikvision **TB-4117-3/S** (USB) | 160×120 | ✅ Supported (2.9) — ~23 fps on newer firmware, ~3 fps on older V5.x | 🧪 The phone's own code over libusb, untested on a unit; Windows needs WinUSB (Zadig) |
| Hikvision **`2BDF:0102`** modules (USB): JS-P20, **HIKMICRO Mini2 V2**; HTI HT-203U and Topdon TC001 Mini share the id | 256×192 | 🧪 25 fps on a JS-P20 (high / low gain switch from 2.28) and on a Mini2 V2 (from 2.33, temperatures checked up to 45 °C); the others untested. The camera keeps its own ε | — |
| Guide Sensmart **MobIR 2S** / **2T** (USB) | 256×192 | 🧪 Experimental — picture works on a 2S; no focus control (vendor ZM11A SDK) | — Not planned |
| Thermal Master **P3** / **P1** (USB) | 256×192 / 160×120 | 🧪 Beta (2.17.16, no vendor SDK) — P3 tested by a user; high gain only (−20…150 °C); P1 untested | 🧪 The phone's own code over libusb — P3 tested on Windows 11 (~25 fps); P1 untested; Windows needs WinUSB (the vendor's PC software installs it) |
| Thermal Master **X3** (AC020, USB) | 384×288 | 🧪 In testing: from 2.28: live picture with palettes and Thermal SR, coldest and hottest spot as an estimate (#104) | 🧪 In testing: from 0.3.21 the 384×290, 60 fps stream; only a picture so far, no temperatures (#99); no driver to install |
| Seek Thermal **Compact** / **Compact PRO** (USB) | 206×154 / 320×240 | 🧪 Beta, from 2.23 (no vendor SDK) — Compact tested on a unit; approximate °C (raw counts relative to an assumed 42 °C shutter); PRO untested | 🧪 The phone's own code over libusb — Compact tested on Linux; Windows needs WinUSB (Zadig); PRO untested |

## ✨ Highlights

| 🧠 Thermal SR | 🔀 Visible-light fusion | 🎞️ Smooth at 30 fps |
|:---:|:---:|:---:|
| <img src="docs/live_view.jpg" width="240" alt="Live view with Thermal SR"> | <img src="docs/fusion_building.jpg" width="240" alt="Visible-light fusion on a building"> | <img src="docs/fusion_night.jpg" width="240" alt="Wide-search fusion at night"> |
| AI super-resolution, 160×120 → 640×480 live, from the current frame and the two before it, aligned to sub-pixel accuracy; a range guard keeps it from inventing hot or cold spots | Phone-camera edges, blend, or a wide view with the thermal picture inside — calibrate once and AI aligns the two cameras | Frame interpolation doubles a 15 fps sensor to 30 fps, in fusion too; readouts always come from real frames |
| **🎨 Palettes & measuring** | **⚙️ Processors** | **📦 And more** |
| <img src="docs/palettes.jpg" width="240" alt="Nine palettes"> | <img src="docs/processor_panel.jpg" width="240" alt="The processor panel"> | Snapshots and HEVC video · `.mgt` temperature recordings · emissivity · °C / °F · pinch zoom · flat field for add-on lenses · detail enhancement · English, 繁體中文, 简体中文 |
| 9 palettes; MIN / MAX / CTR markers; up to 6 points, boxes and lines | Pick NPU, GPU or CPU for each step, with its time per frame and the phone's power draw, live | |

> [!IMPORTANT]
> **Visible-light fusion: calibrate first, then AI align is accurate.** AI align only corrects
> what the calibration leaves over. Once per camera on each phone: turn fusion on, then open the
> menu (☰) → *Visible fusion* → *Distance and calibration* → **Calibration wizard**. *Simple* needs only the lens spacing from a ruler and two
> alignments by hand, one far (3 m or more) and one near, with no distances to measure. With
> alignments saved at two or more distances, AI align also reads the object's distance from what
> it matches and keeps the two pictures on top of each other near and far; without them it can
> only shift the thermal picture, and its size stays the estimate from the lenses.

<details>
<summary><b>All Android features</b></summary>

| | |
|---|---|
| 📱 **Works on Android 15+** | Runs where the factory MAG-Cx / MAG-Mx apps no longer do. |
| 🌡️ **Real absolute temperature** | Straight from the factory SDK — fully corrected, no manual calibration. |
| 📷 **Several modules, one app** | Magnity MAG160 / MAG-Mx, InfiRay **Tiny2C**, **Tiny1C** / **Tiny1B**, Topdon **TC001**, Guide **MobIR 2S**, Thermal Master **P3** (256×192), Seek Thermal **Compact** / **PRO** and Hikvision **TB-4117** — plug one in and LibreTherm recognises it. |
| 🎯 **MIN / MAX / CTR markers, points, boxes and lines** | Find the hottest and coldest point instantly and read the centre crosshair; switch SPOT on to place up to 6 measurements at once — tap for a point, drag for a box or a line — each labelled on the picture (a box with its mean, boxes and lines with their own hottest and coldest pixel), in photos and recordings too; plus a live colour bar and a smoothly tracking auto range. |
| 🤏 **Smooth zoom** | Pinch the thermal picture to zoom in on any spot, up to 8×, and drag to look around (one finger while SPOT is off); a see-through 1× button glides back; the zoom shows while pinching, and wide-search fusion pinches too — display only, readouts and recordings keep the whole frame. |
| 🔄 **Rotate, mirror, full screen** | Icons on the picture's top right turn it 90° left or right or mirror it (remembered per camera; recordings are saved as shown); gain and the REC timer sit on the picture too. Double-tap the picture for full screen: the picture and its colour bar edge to edge. |
| ⭕ **Flat field for bigger lenses** | A bigger or add-on lens leaves a colder ring at the edge: calibrate once on something uniform and it is taken off every frame — per camera (and gain), on the phone and the desktop, nothing written to the camera. |
| 🔍 **Detail enhancement (DDE)** | A slider in the *Thermal SR* panel, 0 % = off: brings out faint texture beside something hot, on the finished Thermal SR picture, without thick edges. Colours no longer match °C exactly; readouts untouched. |
| ⚙️ **Processor panel** | Tap the *Accel* tag: pick NPU, GPU or CPU for Thermal SR and the interpolation blend, see each step's time per frame, the frame rates and the processors' load, and charts of the phone's power draw and battery temperature. |
| 🎞️ **Frame interpolation ×2** | Optional: an in-between frame from optical flow on the thermal field doubles the picture rate (drawn by the GPU on Android 13+) — in wide-search fusion too, for 15 fps cameras — display only; readouts, snapshots and recordings use real frames. |
| 🧠 **Multi-frame Thermal SR (v9)** | Causal burst super-resolution: a hand-held camera's natural tremor shifts each frame by a fraction of a pixel, so the current frame and the two before it, aligned to sub-pixel accuracy, hold real detail a single frame lacks. The network also gets the temporal filter's denoised frame, which keeps the picture clean, and, new in v9, the picture averaged over the frames so far, which it goes on adding detail to: edges about 5 % sharper than v8c's on real 160×120 recordings. A range guard keeps it from drawing any spot hotter or colder than what the sensor read around it. Every 256×192 camera (the Tiny family, TC001 …) gets its own smaller v9, any other size up to 320×240 shares one NPU model, and a phone too slow for the full model steps down to the medium one by itself. Every trained model and its evaluation: [`sr_train/MODEL_HISTORY.md`](sr_train/MODEL_HISTORY.md). |
| ✨ **High quality picture** | On by default: the SR pictures of the last frames are averaged, each moved along with the hand first, for much less noise and flicker with edges as sharp; whatever moves by itself starts afresh. Fusion is drawn from the phone camera's 1280×960 frames, and with 160×120 cameras photos and videos are saved at 960×1280. A phone that cannot keep up steps down by itself. |
| 🎚️ **Adjustable emissivity** | Set ε from 0.10 to 1.00, with one-tap presets for skin, matte paint and wood. |
| 🌡️ **°C or °F** | Show every temperature in Celsius or Fahrenheit; recordings stay in °C. |
| 🚀 **4× AI super-resolution** | A thermal-tuned Real-ESRGAN model on the GPU via **LiteRT** or **ncnn + Vulkan** turns 160×120 into a crisp 640×480. |
| 🎚️ **Thermal SR panel** | Tap *Thermal SR*: pick Max (160×120 cameras), Full, Medium, Lite, Micro or the native picture, with the phone's power draw and the time per frame as curves beside it, to see what each choice costs. |
| 📸 **Snapshots** | One tap saves a PNG; with visible-light fusion on, three of the same moment: visible (colour), infrared and fused. |
| 🎬 **Video recording** | Hardware **HEVC/H.265** encoding with automatic H.264 fallback. |
| 🌡️ **Temperature captures** | Snapshots and recordings can also save a `.mgt` file holding every pixel's °C — reopen it in the app and read any position, in any frame, drawn with the same denoise and upscaling as the live view. |
| 🔀 **Visible-light fusion (beta)** | Overlay the phone camera's edges on the thermal image (MSX-style), blend, or search in the wide visible view (with see-through +/− buttons that zoom in around the thermal image) — with alignment calibrated at several distances, a calibration wizard (simple: enter the lens spacing from a ruler and align far and near, no distances to measure; advanced: a fit over several measured distances), auto distance from centre-weighted lens focus (with a crosshair showing the patch it measures), and calibration export/import. **Calibrate first**: AI align builds on the calibration (see the note above). |
| 📍 **Optional geo-tag** | Stamp precise GPS location into snapshots and videos — off until you turn it on. |
| 🌐 **Interface language** | English, 繁體中文 or 简体中文, switched in the drawer (or follow the system). |
| 💾 **Remembers your setup** | Palette, range, rotation, upscaler, emissivity and more survive restarts. |
| 🚫 **No watermark** | Your images are yours. |
| 👍 **Compact portrait UI** | Designed for one-handed use in the field. |

</details>

## 🖥️ Desktop app (Windows / Linux) — preview

**LibreTherm Desktop** brings the app to the PC, with the phone app's own picture code: it plays
the phone's temperature recordings and shows thermal cameras live.

<details>
<summary><b>All desktop features</b></summary>

| | |
|---|---|
| 🎞️ **Play `.mgt` recordings** | The temperature files the phone saves next to a snapshot or recording: play, step, scrub at 0.25–4×, with the phone's palettes, display γ, auto or fixed range, temporal denoise and DDE. |
| 🌡️ **Read any point** | Max / min / centre markers, the temperature under the pointer, a click pins a spot; the readouts sit right under the picture — always from the recorded temperatures. |
| 📷 **Live cameras** | InfiRay Tiny1C / Tiny1B / Tiny2C through the system's own camera driver (nothing to install); the MAG160 through its factory SDK run in an emulator (you supply the SDK file — LibreTherm does not ship it); the HIK 4117 with the phone's own protocol code. Recorded to `.mgt`, and to an MP4 with the marks and colour bar that plays anywhere; an opened `.mgt` can be exported as an MP4 too, with Thermal SR and the in-between pictures as shown. **Tiny and HIK not yet tested on real units.** |
| 🧠 **Thermal SR on the GPU** | The phone's super-resolution models (v9: Lite, Medium, Full, Max) on Intel / AMD / NVIDIA through Vulkan, on Intel GPUs and NPUs through OpenVINO (several times faster), on AMD Ryzen AI 300+ NPUs and NVIDIA RTX 30+ through Windows ML (experimental, Windows 11 24H2, set up with a button), on NVIDIA GTX 16 / RTX 20+ through CUDA on Linux (an optional 1.2 GB download, by a button), or on the CPU; **Auto** times this computer once and takes the sharpest model that keeps up with the camera, on the faster device. Frame interpolation ×2 runs on its own thread and doubles the pictures shown. |
| 📐 **Analysis** | Up to 8 spots and 8 boxes (mean / max / min), a profile line with its curve, the histogram; snapshot (PNG + one-frame `.mgt`, Ctrl+S), with all values under the picture if you like; CSV of a frame's temperatures or of every frame's readouts. |
| 📄 **Report** | One HTML file (Ctrl+P): the picture with its marks, spot / box / line analysis, how they compare, trends over time with trend lines; print it for a PDF. |
| 🎯 **Emissivity** | Set ε and the reflected temperature; converted on the PC (8–14 µm band radiance), nothing written to the camera. |
| 🌡️ **°C or °F** | Pick the unit in Settings; exported CSVs and recordings stay in °C. |
| 🌐 **Layout** | The common controls in a toolbar; the side panel has folding cards (Display / Measure / Quality / Settings) and hides; wheel zoom, full screen (F11), drag and drop; the picture follows the window (kept in proportion or stretched); English, 繁體中文, 简体中文 or the system's language. |
| 🔄 **Rotate, mirror, AUTO γ** | Turn the picture 90° / 180° / 270° or mirror it, remembered for recordings and per camera; recordings are saved turned as shown (as the phone does). AUTO γ makes γ follow the scene. |

</details>

**Download** from [desktop-v0.3.26](https://github.com/delphicchen/LibreTherm/releases/tag/desktop-v0.3.26) — nothing to install, Java included:

- **Windows 10 / 11 (x64)**: `LibreTherm-desktop-0.3.26-windows-x64.exe` — one file, double-click
  it. The first start unpacks it (about 85 MB, a few seconds) to `%LOCALAPPDATA%\LibreTherm`;
  later starts are quick. It is not code-signed yet, so SmartScreen may ask: **More info → Run
  anyway**. A portable `.zip` (a folder with `LibreTherm.exe`) is there too.
- **Linux (x64)**: `LibreTherm-desktop-0.3.26-linux-amd64.deb` (Debian 12+ / Ubuntu 22.04+: `sudo apt install ./LibreTherm-desktop-0.3.26-linux-amd64.deb`, then LibreTherm is in the Graphics menu), or untar `LibreTherm-desktop-0.3.26-linux-x64.tar.gz` and run `LibreTherm/bin/LibreTherm`.

**Next**: tests on real units (Tiny, HIK, Windows), visible-light fusion; Guide MobIR is not
planned on the PC. Details and building:
[`android2/desktop/`](android2/desktop/README.md).

## 🔬 How it works

- **Reverse-engineered, then rebuilt.** The Magnity SDK and USB protocol were taken apart
  ([`PROTOCOL.md`](PROTOCOL.md), [`REVERSE_ENGINEERING.md`](android2/REVERSE_ENGINEERING.md)); every
  other module runs through its vendor's own SDK. On the PC, the phone's ARM64 Magnity library runs
  inside an emulator (Dynarmic), so the MAG160 streams on Linux and Windows too.
- **Thermal SR** starts from Real-ESRGAN and is trained on thermal data (FLIR ADAS, CIDIS) into
  small networks that keep up with the camera ([`sr_train/`](sr_train/README.md)). It runs on the
  phone's NPU (MediaTek and Snapdragon, quantized int8 models), on the GPU (LiteRT, or ncnn + Vulkan) or on the CPU.
- **Fusion** places the thermal picture in the phone camera's view from the lens spacing and the
  object distance, and an alignment network measures what is left, which is why the calibration
  comes first.
- **Frame interpolation** computes optical flow on the 160×120 temperature field and draws the
  in-between frame on the GPU (Android 13+).

## 🤝 Help add more modules

Every module speaks its own protocol. With the vendor's **Android SDK** or its **protocol
documentation**, support for a module can be added quickly; without them it has to be
reverse-engineered first, which takes far longer. If you make or sell a thermal module, or
have its SDK, documentation or a unit to test with, please [open an issue](https://github.com/delphicchen/LibreTherm/issues) —
it is the most direct way to get another module supported.

**Module makers:** give us an SDK or protocol document we may redistribute and help with testing
(ideally a sample unit), and a module that passes on real hardware joins the supported list.
Listing is free; sponsorship does not affect it or the test results.

## 😤 How it started

The Magnity **MAG-Mx / MAG-Cx** USB thermal camera (VID `0x833C`) is great hardware — but its
official apps **stopped working on Android 15+**. Plug it into a new phone and you get
nothing. So this app was rebuilt for it from the ground up by reverse-engineering the vendor
SDK, and grew from there to other modules.

## 🧰 Also in this repository

- **🐧 Python MAG160 viewer for Linux** (`viewer.py`, the first prototype) — live 160×120 @ 15 fps in pure Python, bit-exact
  factory NUC, flat-field / bad-pixel / denoise pipeline, Planck-based °C readout.
  Quick start:
  ```bash
  pip install pyusb numpy pillow PySide6 matplotlib
  sudo cp 99-magnity-thermal.rules /etc/udev/rules.d/ && sudo udevadm control --reload-rules
  python3 viewer.py
  ```
- **🧠 Train your own thermal SR model** — a Colab pipeline in [`sr_train/`](sr_train/README.md).
- **🧪 Tests** — the shared image pipeline, the `.mgt` format and the HIK stream parser:
  `./gradlew test` in `android2/desktop/`; the SR range guard (C++): `sh native/tests/run.sh` there.
- **🔬 Reverse-engineering notes** — the full USB protocol in [`PROTOCOL.md`](PROTOCOL.md) and
  the SDK / calibration write-up in
  [`android2/REVERSE_ENGINEERING.md`](android2/REVERSE_ENGINEERING.md).
- **`android/`** — an earlier Android port that runs the fully open, SDK-free pipeline.
- **🛠️ Build the Android app yourself**:
   ```sh
   cd android2
   JAVA_HOME=/path/to/android-studio/jbr ./gradlew :app:assembleRelease   # → app/build/outputs/apk/release/
   ```


> **Note:** the vendor SDK (`libcoresdk.so` / the AAR files under `android2/lib/`) is **not**
> included in this repository. Supply it from your own copy of the vendor software.

## 🗒️ Changelog

What changed in every version: [`CHANGELOG.md`](CHANGELOG.md). Downloads and release notes:
[Releases](https://github.com/delphicchen/LibreTherm/releases).

## 🙏 Thanks

- [@NilsSei](https://github.com/NilsSei) — the Topdon TC001 report and the Tiny1 module-info code (#45, #47).
- [@user-42](https://github.com/user-42) — the Thermal Master P3 port, tested on a P3 (shared on Reddit).
- [ht-203u-linux](https://github.com/Krastanov/ht-203u-linux) by Krastanov — the Hikvision `2BDF:0102` temperature stream (CC0).
- [tc001-nixos](https://github.com/SimpleCarrot42/tc001-nixos) by SimpleCarrot42 and [tc001-mini-linux](https://github.com/babs/tc001-mini-linux) by babs — the `2BDF:0102` video size that carries only temperatures (MIT).
- [thermal-master-viewer](https://github.com/ferrolho/thermal-master-viewer) by ferrolho and [p3-ir-camera](https://github.com/jvdillon/p3-ir-camera) by jvdillon — the
  Thermal Master P3 / P1 USB protocol (Apache-2.0).
- [libseek-thermal](https://github.com/OpenThermal/libseek-thermal) (MIT) and [seek-thermal-documentation](https://github.com/lod/seek-thermal-documentation) — the
  Seek Thermal Compact / Compact PRO USB protocol.
- Everyone who reported, tested and discussed on the issues, EEVblog and Reddit.
- Open-source work this builds on: ncnn, Real-ESRGAN, LiteRT, Dynarmic, libusb, Compose
  Multiplatform; training data from FLIR ADAS and CIDIS — see
  [`THIRD_PARTY_NOTICES.md`](android2/THIRD_PARTY_NOTICES.md).

## 📜 Licence

**Free for noncommercial use** — personal, research, educational and hobby use. Commercial use
needs a separate written licence; see [`LICENSE`](LICENSE). Third-party components keep their
own terms ([`android2/THIRD_PARTY_NOTICES.md`](android2/THIRD_PARTY_NOTICES.md)). The Magnity /
Elo SDK is proprietary and is neither licensed nor redistributed here.

The trained AI models are covered too — in any format, and models fine-tuned, converted or
distilled from them (see [`MODELS.md`](MODELS.md)). Each release lists the SHA-256 of the models
it ships.

Temperature readings are informational only; this is not a calibrated instrument.

## ⭐ Brought your camera back to life?

**Give the repository a star** — it's how I decide whether to keep polishing it.
Issues and pull requests are welcome.

If it saved you a camera, you can also [buy me a coffee on Ko-fi ☕](https://ko-fi.com/delphicchen).

---

## 🔗 友鏈

**友鏈:** [https://linux.do](https://linux.do)

非常感谢 LINUX DO 社区提供的交流平台 / Many thanks to the LINUX DO community for the great discussion platform.
