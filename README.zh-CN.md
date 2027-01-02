<div align="center">

# 🔥 LibreTherm

### 开源热像仪 App，支持多款 USB 热像模组 —— Android、Windows、Linux 都能用。

[English](README.md) · [繁體中文](README.zh-TW.md) · **简体中文**

[![Android](https://img.shields.io/github/v/release/delphicchen/LibreTherm?filter=android-*&label=Android&logo=android&logoColor=white&color=3DDC84)](https://github.com/delphicchen/LibreTherm/releases)
[![Desktop](https://img.shields.io/github/v/release/delphicchen/LibreTherm?filter=desktop-*&include_prereleases&label=Windows%20%7C%20Linux&color=0078D6)](https://github.com/delphicchen/LibreTherm/releases)
[![Stars](https://img.shields.io/github/stars/delphicchen/LibreTherm?logo=github)](https://github.com/delphicchen/LibreTherm/stargazers)
![License](https://img.shields.io/badge/license-noncommercial-blue)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-support-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/delphicchen)

</div>

https://github.com/user-attachments/assets/1eaa8f67-5670-406c-b10b-2a47f1e4ccda

把 USB 热像仪插上你现有的手机，打开同一个 App 就能测温——不论哪款模组，都有一样的色盘、
测温工具、AI 超分辨率、录像和可见光融合。无需注册、没有广告、没有水印；非商业用途免费。

## 📥 下载

| | |
|---|---|
| 📱 **Android 10 及以上**（arm64） | 到 [Releases](https://github.com/delphicchen/LibreTherm/releases) 下载最新的 `android-v…`：<br>• **`LibreTherm-<版本>-arm64.apk`**（约 77 MB）：适用大多数手机。**不确定就下载这个。**<br>• **`LibreTherm-<版本>-arm64-snapdragon.apk`**（约 158 MB）：只适用 **骁龙 8 Gen 2、8 Gen 3、8 Elite、8 Gen 5、8 Elite Gen 5** 手机，多了用 NPU 加速超分和 AI 对齐。 |
| 🖥️ **Windows 10 / 11、Linux**（x64，预览） | 最新的 `desktop-v…`：Windows 有单个 `.exe` 或免安装 `.zip`，Linux 有 `.deb` 或 `.tar.gz`——细节见[下方](#️-电脑版windows--linux-预览)。 |

用 **USB-C OTG 转接头**把热像仪接到手机（电脑直接插），打开 LibreTherm、允许 USB 权限，画面就出来了。

> [!NOTE]
> 两个 APK 都支持所有相机，可以互相覆盖安装，也能覆盖旧版，设置和校准都会保留。2.17.15 起改用
> LibreTherm 自己的发布密钥签名（证书 SHA-256 `A8:73:90:73:…:DF:C0:D1:41`，由旧版的密钥轮换而来），
> 并已完成 Android 开发者验证的登记。2.17.20 起 App **没有网络权限**：App 里的任何代码，包括相机厂商的
> SDK，都无法把数据传出手机。

## 📷 支持的模组

| 模组 | 分辨率 | Android | 电脑版（预览） |
|---|---|---|---|
| Magnity **MAG160 / MAG-Mx / MAG-Cx** | 160×120 | ✅ 支持（原厂 SDK） | 🧪 用模拟器运行手机的原厂 SDK — Linux 实测可串流（15 fps、FFC）；需自备 `libcoresdk.so` 或 APK；Windows 要 WinUSB（Zadig） |
| InfiRay **Tiny2C**（AC020） | 256×192 | ✅ 支持（原厂 AC020 SDK） | 🧪 实时画面，尚未实机测试 |
| InfiRay **Tiny1C** / **Tiny1B**（USB） | 256×192 | ✅ 支持（2.9，原厂 IRUVC SDK） | 🧪 实时画面，尚未实机测试 |
| Topdon **TC001**（USB） | 256×192 | ✅ 当作 Tiny1C 使用（用户反馈，issue #45）——第一次请关闭画面右上角的「**镜像**」图标，之后会记住 | 🧪 实时画面，尚未实机测试 |
| 海康 **TB-4117-3/S**（USB） | 160×120 | ✅ 支持（2.9）— 新版固件约 23 fps，旧版 V5.x 约 3 fps | 🧪 沿用手机版协议（libusb），尚未实机测试；Windows 要 WinUSB（Zadig） |
| 海康 **`2BDF:0102`** 模组（USB）：夜猫 JS-P20、**HIKMICRO Mini2 V2**；HTI HT-203U、Topdon TC001 Mini 代码相同 | 256×192 | 🧪 JS-P20（2.28 起可切换高低增益）和 Mini2 V2（2.33 起，温度验证到 45 °C）实测都是 25 fps；其他型号未测；发射率用相机自己的设置 | — |
| 高德智感 **MobIR 2S** / **2T**（USB） | 256×192 | 🧪 实验性 — 2S 实机可出图；不控制对焦（原厂 ZM11A SDK） | — 不支持 |
| Thermal Master **P3** / **P1**（USB） | 256×192 / 160×120 | 🧪 测试版（2.17.16，无需厂商 SDK）——P3 由用户实机测过；只有高增益（−20…150 °C）；P1 未测试 | 🧪 沿用手机版代码（libusb）——P3 已在 Windows 11 实测（约 25 fps）；P1 未测试；Windows 需要 WinUSB 驱动（原厂电脑软件会安装） |
| Thermal Master **X3**（AC020，USB） | 384×288 | 🧪 测试中：2.28 起有实时画面，可换色盘、套用 AI 超分辨率，最冷和最热处有温度估计值（#104） | 🧪 测试中：0.3.21 起读 384×290、60 fps；目前只有影像，还没有温度（#99）；不用装驱动 |
| Seek Thermal **Compact** / **Compact PRO**（USB） | 206×154 / 320×240 | 🧪 测试版，2.23 起（无需厂商 SDK）——Compact 已实机测试；近似温度（原始计数）；PRO 未测试 | 🧪 沿用手机版协议（libusb）——Compact 已于 Linux 实测；Windows 要 WinUSB（Zadig）；PRO 未测试 |

## ✨ 特色

| 🧠 Thermal SR | 🔀 可见光融合 | 🎞️ 30 fps 流畅画面 |
|:---:|:---:|:---:|
| <img src="docs/live_view.jpg" width="240" alt="Thermal SR 实时画面"> | <img src="docs/fusion_building.jpg" width="240" alt="大楼的可见光融合"> | <img src="docs/fusion_night.jpg" width="240" alt="夜间广域搜索融合"> |
| AI 超分辨率，160×120 → 640×480 实时运算，参考当前和前两张画面，以亚像素精度对齐；范围防护让它不会凭空画出热点或冷点 | 手机镜头的轮廓、混合，或在广角画面中显示热像——先校准一次，AI 就能自动对齐两颗镜头 | 补帧把 15 fps 的传感器变成 30 fps 画面，融合模式也有；读数一律来自真实画面 |
| **🎨 色盘与测温** | **⚙️ 处理器** | **📦 还有** |
| <img src="docs/palettes.jpg" width="240" alt="九种色盘"> | <img src="docs/processor_panel.jpg" width="240" alt="处理器面板"> | 拍照与 HEVC 录像 · `.mgt` 温度文件 · 发射率 · °C / °F · 双指缩放 · 外加镜头的平场校准 · 细节增强 · English、繁體中文、简体中文 |
| 9 种色盘；MIN / MAX / CTR 标记；最多 6 个点、框、线 | 每个步骤自选 NPU、GPU 或 CPU，实时显示每帧耗时和整机功耗 | |

> [!IMPORTANT]
> **可见光融合：先校准，AI 对齐才会准。** AI 对齐只修正校准后剩下的偏差。每台热像仪在每部手机上做一次：
> 打开融合，从菜单（☰）的 *可见光融合* → *物距与校准* 点 **校准向导**。*简易* 模式只要用尺量镜头间距，再手动对齐远（3 米以上）、近各一次，
> 不用量距离。保存了两个以上距离的对齐之后，AI 对齐还能从比对结果推算物体距离，远近都叠得准；
> 没有校准时，它只能平移热像，大小仍是按镜头估算的值。

<details>
<summary><b>Android App 全部功能</b></summary>

| | |
|---|---|
| 📱 **支持 Android 15+** | 原厂 MAG-Cx / MAG-Mx 跑不动的地方，它可以。 |
| 🌡️ **真实绝对温度** | 直接取自原厂 SDK，已完整校正，免手动标定。 |
| 📷 **一个 App 多款模组** | Magnity MAG160 / MAG-Mx、InfiRay **Tiny2C**、**Tiny1C** / **Tiny1B**、Topdon **TC001**、高德 **MobIR 2S**、Thermal Master **P3**（256×192）、Seek Thermal **Compact** / **PRO**，以及海康 **TB-4117** — 插哪台都会自动识别。 |
| 🎯 **MIN / MAX / CTR 标记与多点、方框、线段测温** | 一眼找出最热、最冷点，中心十字直接读温；开启 SPOT 后最多同时放 6 个测量——点一下是测温点，拖动画方框或线段——温度直接标在画面上（框显示平均，框与线另标出各自的最高与最低点），拍照与录像也会带上；配合实时色条与平滑跟随的自动范围。 |
| 🤏 **丝滑缩放** | 双指缩放放大热像画面的任何位置，最高 8×，并可拖动查看（SPOT 关闭时单指即可）；透明的 1× 键平滑回到全画面；捏合时显示倍率，可见光融合的广域搜索也能捏合 — 只影响画面，读数与录像仍是整张画面。 |
| 🔄 **旋转、镜像、全屏** | 用画面右上角的图标把画面左转或右转 90°、左右镜像（每台热像仪各自记住，录像照画面方向保存）；增益和录像时间也叠在画面上。双击画面切换全屏：只留画面和色条，左右铺满。 |
| ⭕ **平场校正（镜头锅盖）** | 大镜头或外加镜头造成边缘冷一圈：对着均匀物体校正一次，之后每帧自动扣除——每台相机（与增益）各一份，手机与电脑版都有，不写入相机。 |
| 🔍 **细节增强（DDE）** | 「热成像超分」面板里的滑杆，0% = 关：把高温物旁边的淡淡纹理带出来，直接加在超分后的画面上，边缘不会变粗。颜色不再精确对应温度，读数不受影响。 |
| ⚙️ **处理器面板** | 点「加速」标签：Thermal SR、补帧合成各自选 NPU、GPU 或 CPU，查看每个步骤的每帧耗时、帧率和处理器负载，以及整机功耗和电池温度的图表。 |
| 🎞️ **补帧 ×2** | 可选：以热像温度场的光流算出中间帧，画面帧率加倍（Android 13 及以上由 GPU 绘制），15 fps 相机的广域搜索融合也有 — 只影响画面；读数、截图、录像都用真实帧。 |
| 🧠 **多帧 Thermal SR（v9）** | 因果式多帧超分辨率（causal burst super-resolution）：手持时的自然微晃让每帧错开不到一个像素，当前和前两帧以亚像素精度对齐后，含有单张画面没有的真实细节。网络同时拿到时域降噪后的画面，所以画面保持干净；v9 还看得到先前各帧累积的平均画面，在上面继续补细节：在 160×120 实拍录像上，边缘比 v8c 锐利约 5%。防过冲限制让它画不出比周围实测更热或更冷的点。所有 256×192 的相机（Tiny 系列、TC001…）有自己较小的 v9，其他不超过 320×240 的相机共用一个 NPU 模型；手机跑不动完整模型时会自动降到 medium。历次训练的模型与评估：[`sr_train/MODEL_HISTORY.md`](sr_train/MODEL_HISTORY.md)。 |
| ✨ **高画质** | 默认开启：把前后几张超分辨率画面先跟着手的移动对齐再平均，噪点和闪动少很多，边缘一样锐利；自己在动的东西会重新开始累积。融合用手机镜头的 1280×960 画面绘制，160×120 相机的照片和录像存成 960×1280。跑不动的手机会自动降级。 |
| 🎚️ **发射率可调** | ε 0.10–1.00 自由设置，皮肤、哑光涂漆、木材一键套用。 |
| 🌡️ **°C 或 °F** | 所有温度可用摄氏或华氏显示；录像文件仍存摄氏。 |
| 🚀 **4× AI 超分辨率** | 针对热成像微调的 Real-ESRGAN 模型，通过 **LiteRT** 或 **ncnn + Vulkan** 在 GPU 上运行，把 160×120 变成清晰的 640×480。 |
| 🎚️ **热成像超分面板** | 点「热成像超分」：在极致（160×120 相机）、完整、中量、轻量、微型、原生之间切换，旁边就是整机功耗和每帧时间的曲线，马上看出每个选择的代价。 |
| 📸 **拍照** | 一键保存为 PNG；开着可见光融合时，一次存下同一瞬间的可见光（彩色）、红外、融合三张。 |
| 🎬 **录像** | 硬件 **HEVC/H.265** 编码，不支持时自动改用 H.264。 |
| 🌡️ **温度码流** | 拍照与录像可另存 `.mgt` 温度文件，记录每个像素的 °C；事后在 App 内打开，任一帧、任一点都能读出温度，画面套用与实时画面相同的降噪与超分。 |
| 🔀 **可见光融合（beta）** | 把手机相机的轮廓叠到热像上（MSX 风格）、混合显示，或在大视野可见光画面中搜索目标（画面上有半透明 +/− 按钮，以热像为中心放大）；可用校准向导校准对齐（简易：用尺量镜头间距，远近各对齐一次，不用量距离；高级：多个实测距离的直线拟合），并以十字标出可见光测距的位置。**请先校准**：AI 对齐是建立在校准之上（见上方说明）。 |
| 📍 **可选 geo-tag** | 截图与录像写入精确 GPS 位置——默认关闭，由你决定。 |
| 🌐 **界面语言** | English、繁體中文、简体中文，在侧边菜单切换（也可跟随系统）。 |
| 💾 **记住你的设置** | 色盘、温度范围、旋转、放大方式、发射率等，重开 App 无需重设。 |
| 🚫 **无水印** | 你的图像就是你的。 |
| 👍 **精简竖屏界面** | 为现场单手操作而设计。 |

</details>

## 🖥️ 电脑版（Windows / Linux）— 预览

**LibreTherm Desktop** 把 App 搬到电脑上，画面处理和手机版用同一份代码：可以播放手机录的温度文件，
也能接热像仪看实时画面。

<details>
<summary><b>电脑版全部功能</b></summary>

| | |
|---|---|
| 🎞️ **播放 `.mgt` 温度文件** | 手机拍照或录像时一起保存的温度文件：播放、逐帧、拖动、0.25–4 倍速，色板、显示 γ、自动或手动范围、时域降噪、DDE 都和手机一样。 |
| 🌡️ **任意点读温度** | 最高 / 最低 / 中心标记，光标所在点的温度，点一下固定测点；读数栏就在画面正下方——读数一律来自原始温度。 |
| 📷 **实时画面** | InfiRay Tiny1C / Tiny1B / Tiny2C 走系统自带的摄像头驱动（不用装驱动）；MAG160 用模拟器运行原厂 SDK（SDK 文件要自备，LibreTherm 不附带）；HIK 4117 沿用手机版协议。都可以录成 `.mgt`，也能同时录成带有标记和色条的 MP4，任何播放器都能打开；打开的 `.mgt` 也能导出成 MP4，超分和补帧照画面存下来。**Tiny 和 HIK 还没在实机上测过。** |
| 🧠 **GPU 超分辨率** | 手机版的超分辨率模型（v9：轻量、中量、完整、极致），通过 Vulkan 运行在 Intel / AMD / NVIDIA 显卡，Intel 集显和 NPU 另用 OpenVINO（快好几倍），AMD Ryzen AI 300 以后的 NPU 和 NVIDIA RTX 30 以后的显卡可用 Windows ML（实验性，需 Windows 11 24H2，按一次按钮设置），Linux 上的 NVIDIA GTX 16／RTX 20 以后可另外下载 CUDA（1.2 GB，按一次按钮），或运行在 CPU；「自动」会先测这台电脑的速度，挑跟得上相机帧率的最清晰模型和最快的设备。补帧 ×2 在自己的线程上运行，显示帧率加倍。 |
| 📐 **分析工具** | 最多 8 个测点和 8 个框（平均 / 最高 / 最低）、剖面线和曲线、直方图；拍照（PNG + 单帧 `.mgt`，Ctrl+S），可在画面下方附上所有数值；导出单帧温度或整段录像读数的 CSV。 |
| 📄 **报告** | 一个 HTML 文件（Ctrl+P）：影像和标记、点／面／线分析、相对统计、时间趋势和趋势线；打印可转成 PDF。 |
| 🎯 **发射率** | 设置 ε 和反射温度，在电脑上换算（8–14 µm 波段辐射），不写入热像仪。 |
| 🌡️ **°C 或 °F** | 在设置里选单位；导出的 CSV 和录像文件仍是摄氏。 |
| 🌐 **界面** | 上方工具栏放常用功能，侧栏是「显示／测量／画质／设置」四张可折叠的卡片、可以整个收起；滚轮缩放、全屏（F11）、拖放打开文件；画面随窗口缩放（可选保持比例或填满）；界面语言可选繁中、简中、English 或跟随系统。 |
| 🔄 **旋转、镜像、AUTO γ** | 画面转 90° / 180° / 270°、左右镜像，录像文件和每台热像仪各自记住，录像照画面方向保存（和手机一样）；AUTO γ 让 γ 跟着场景。 |

</details>

**下载**：[desktop-v0.3.26](https://github.com/delphicchen/LibreTherm/releases/tag/desktop-v0.3.26)，免安装、已内置 Java：

- **Windows 10 / 11（x64）**：`LibreTherm-desktop-0.3.26-windows-x64.exe`——单个文件，双击即可打开。
  首次启动会解压到 `%LOCALAPPDATA%\LibreTherm`（约 85 MB，几秒钟），之后启动很快。
  目前没有代码签名，SmartScreen 可能会拦：点 **更多信息 → 仍要运行**。另有免安装 `.zip`
  （文件夹里的 `LibreTherm.exe`）。
- **Linux（x64）**：`LibreTherm-desktop-0.3.26-linux-amd64.deb`（Debian 12 及以上 / Ubuntu 22.04 及以上：`sudo apt install ./LibreTherm-desktop-0.3.26-linux-amd64.deb`，装好后在「图形」菜单里），或解开 `LibreTherm-desktop-0.3.26-linux-x64.tar.gz`，运行 `LibreTherm/bin/LibreTherm`。

**接下来**：实机测试（Tiny、HIK、Windows）、可见光融合；高德 MobIR 不在电脑版规划内。细节与编译方式见 [`android2/desktop/`](android2/desktop/README.md)。

## 🔬 怎么做到的

- **先逆向，再重写。** Magnity 的 SDK 和 USB 协议都拆解过了（[`PROTOCOL.md`](PROTOCOL.md)、
  [`REVERSE_ENGINEERING.md`](android2/REVERSE_ENGINEERING.md)）；其他模组则通过各家原厂自己的 SDK。
  电脑版用模拟器（Dynarmic）运行手机上的 ARM64 Magnity 库，所以 MAG160 在 Linux 和 Windows 上也能出图。
- **Thermal SR** 以 Real-ESRGAN 为起点，用热像数据（FLIR ADAS、CIDIS）训练成跟得上相机的小型网络
  （[`sr_train/`](sr_train/README.md)），可以运行在手机的 NPU（联发科、骁龙，int8 量化模型）、GPU（LiteRT 或 ncnn + Vulkan）或 CPU。
- **融合**根据镜头间距和物体距离，把热像放进手机镜头的画面，剩下的偏差由对齐网络测出来，所以要先校准。
- **补帧**在 160×120 的温度场上计算光流，中间那张由 GPU 绘制（Android 13 及以上）。

## 🤝 一起支持更多模组

每款模组的通信协议都不一样。有原厂的 **Android SDK** 或**协议文档**，就能很快加上支持；
没有的话得先逆向分析，要多花很多倍的时间。如果你是模组厂商或经销商，或手上有某款模组的
SDK、文档或可供测试的实机，欢迎[提 issue](https://github.com/delphicchen/LibreTherm/issues) 联系——这是让更多模组得到支持最直接
的方式。

**模组厂商**：只要提供允许我们分发的 SDK 或通信协议文档，并配合测试（最好有一台样品），真机测试通过后
就会列入支持清单。列入清单不收费，赞助也不影响能否列入与测试结果。

## 😤 缘起

Magnity **MAG-Mx / MAG-Cx** USB 热像仪（VID `0x833C`）硬件很好，但原厂 App
**在 Android 15 及以上已经无法使用**。插上新手机，什么都没有。于是通过逆向工程原厂 SDK，
为它从零重写了这个 App，之后再扩展到其他模组。

## 🧰 本项目还包含

- **🐧 Python 版 MAG160 Linux 查看器**（`viewer.py`，最早的原型）——纯 Python 实时 160×120 @ 15 fps、与原厂逐位一致的
  NUC、平场 / 坏点 / 降噪处理、基于 Planck 的 °C 读数。快速开始：
  ```bash
  pip install pyusb numpy pillow PySide6 matplotlib
  sudo cp 99-magnity-thermal.rules /etc/udev/rules.d/ && sudo udevadm control --reload-rules
  python3 viewer.py
  ```
- **🧠 训练你自己的热成像超分辨率模型**——Colab 流程在 [`sr_train/`](sr_train/README.md)。
- **🧪 自动化测试**——共用的图像处理、`.mgt` 格式、海康串流解析：在 `android2/desktop/` 运行 `./gradlew test`；
  超分的范围保护（C++）：在同一处运行 `sh native/tests/run.sh`。
- **🔬 逆向工程笔记**——完整 USB 协议见 [`PROTOCOL.md`](PROTOCOL.md)，SDK 与校正分析见
  [`android2/REVERSE_ENGINEERING.md`](android2/REVERSE_ENGINEERING.md)。
- **`android/`**——较早期的 Android 移植版，使用完全开源、不依赖 SDK 的处理流程。
- **🛠️ 自行编译 Android App**：
   ```sh
   cd android2
   JAVA_HOME=/path/to/android-studio/jbr ./gradlew :app:assembleRelease   # → app/build/outputs/apk/release/
   ```


> **注意：**原厂 SDK（`libcoresdk.so` 及 `android2/lib/` 下的 AAR 文件）**不包含**在本
> 仓库中，请从你自己持有的原厂软件获取。

## 🗒️ 版本记录

每一版改了什么：[`CHANGELOG.zh-CN.md`](CHANGELOG.zh-CN.md)。下载与发布说明：[Releases](https://github.com/delphicchen/LibreTherm/releases)。

## 🙏 感谢

- [@NilsSei](https://github.com/NilsSei)：Topdon TC001 的反馈，以及 Tiny1 模组信息的代码（#45、#47）。
- [@user-42](https://github.com/user-42)：Thermal Master P3 的移植，并在 P3 上实测（在 Reddit 分享）。
- Krastanov 的 [ht-203u-linux](https://github.com/Krastanov/ht-203u-linux) — 海康 `2BDF:0102` 的温度流协议（CC0）。
- SimpleCarrot42 的 [tc001-nixos](https://github.com/SimpleCarrot42/tc001-nixos) 与 babs 的 [tc001-mini-linux](https://github.com/babs/tc001-mini-linux) — `2BDF:0102` 只送温度的视频尺寸（MIT）。
- ferrolho 的 [thermal-master-viewer](https://github.com/ferrolho/thermal-master-viewer) 与 jvdillon 的 [p3-ir-camera](https://github.com/jvdillon/p3-ir-camera)：
  Thermal Master P3 / P1 的 USB 协议（Apache-2.0）。
- [libseek-thermal](https://github.com/OpenThermal/libseek-thermal)（MIT）与 [seek-thermal-documentation](https://github.com/lod/seek-thermal-documentation)：
  Seek Thermal Compact / Compact PRO 的 USB 协议。
- 每一位在 issue、EEVblog、Reddit 反馈、测试和讨论的人。
- 本项目用到的开源成果：ncnn、Real-ESRGAN、LiteRT、Dynarmic、libusb、Compose Multiplatform；
  训练数据来自 FLIR ADAS 和 CIDIS——详见 [`THIRD_PARTY_NOTICES.md`](android2/THIRD_PARTY_NOTICES.md)。

## 📜 许可

**非商业用途免费**——个人、研究、教育与业余用途均可。商业用途需另行取得书面许可，详见
[`LICENSE`](LICENSE)。第三方组件遵循其各自许可条款
（[`android2/THIRD_PARTY_NOTICES.md`](android2/THIRD_PARTY_NOTICES.md)）。Magnity / Elo SDK
为专有软件，本项目不授权也不分发。

训练出的 AI 模型同样适用：无论格式，也包括以其微调、转换或蒸馏而来的模型（见
[`MODELS.md`](MODELS.md)）。每个版本的发布说明都会列出所附模型的 SHA-256。

温度读数仅供参考，本软件并非经过校准的测量仪器。

## ⭐ 让你的热像仪复活了吗？

**给这个仓库点个 Star**——这是我决定要不要继续打磨它的依据。
欢迎提 Issue 和 Pull Request。

如果它救活了你的热像仪，也可以[在 Ko-fi 请我喝杯咖啡 ☕](https://ko-fi.com/delphicchen)。
