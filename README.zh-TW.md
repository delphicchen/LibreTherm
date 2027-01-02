<div align="center">

# 🔥 LibreTherm

### 開源熱像儀 App，支援多款 USB 熱像模組 —— Android、Windows、Linux 都能用。

[English](README.md) · **繁體中文** · [简体中文](README.zh-CN.md)

[![Android](https://img.shields.io/github/v/release/delphicchen/LibreTherm?filter=android-*&label=Android&logo=android&logoColor=white&color=3DDC84)](https://github.com/delphicchen/LibreTherm/releases)
[![Desktop](https://img.shields.io/github/v/release/delphicchen/LibreTherm?filter=desktop-*&include_prereleases&label=Windows%20%7C%20Linux&color=0078D6)](https://github.com/delphicchen/LibreTherm/releases)
[![Stars](https://img.shields.io/github/stars/delphicchen/LibreTherm?logo=github)](https://github.com/delphicchen/LibreTherm/stargazers)
![License](https://img.shields.io/badge/license-noncommercial-blue)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-support-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/delphicchen)

</div>

https://github.com/user-attachments/assets/e746394e-5896-42d5-a722-6e5bf1a623f8

把 USB 熱像儀插上你現有的手機，打開同一個 App 就能測溫——不論哪款模組，都有一樣的色盤、
測溫工具、AI 超解析、錄影和可見光融合。不用註冊、沒有廣告、沒有浮水印；非商業用途免費。

## 📥 下載

| | |
|---|---|
| 📱 **Android 10 以上**（arm64） | 到 [Releases](https://github.com/delphicchen/LibreTherm/releases) 下載最新的 `android-v…`：<br>• **`LibreTherm-<版本>-arm64.apk`**（約 77 MB）：適用大多數手機。**不確定就下載這個。**<br>• **`LibreTherm-<版本>-arm64-snapdragon.apk`**（約 158 MB）：只適用 **驍龍 8 Gen 2、8 Gen 3、8 Elite、8 Gen 5、8 Elite Gen 5** 手機，多了用 NPU 加速超分和 AI 對齊。 |
| 🖥️ **Windows 10 / 11、Linux**（x64，預覽） | 最新的 `desktop-v…`：Windows 有單一 `.exe` 或免安裝 `.zip`，Linux 有 `.deb` 或 `.tar.gz`——細節見[下方](#️-電腦版windows--linux-預覽)。 |

用 **USB-C OTG 轉接頭**把熱像儀接到手機（電腦直接插），打開 LibreTherm、允許 USB 權限，畫面就出來了。

> [!NOTE]
> 兩個 APK 都支援所有相機，可以互相覆蓋安裝，也能覆蓋舊版，設定和校正都會保留。2.17.15 起改用
> LibreTherm 自己的發版金鑰簽名（憑證 SHA-256 `A8:73:90:73:…:DF:C0:D1:41`，由舊版的金鑰輪替而來），
> 並已完成 Android 開發者驗證的登記。2.17.20 起 App **沒有網路權限**：App 裡的任何程式，包括相機廠商的
> SDK，都無法把資料傳出手機。

## 📷 支援的模組

| 模組 | 解析度 | Android | 電腦版（預覽） |
|---|---|---|---|
| Magnity **MAG160 / MAG-Mx / MAG-Cx** | 160×120 | ✅ 支援（原廠 SDK） | 🧪 用模擬器執行手機的原廠 SDK — Linux 實測可串流（15 fps、FFC）；需自備 `libcoresdk.so` 或 APK；Windows 要 WinUSB（Zadig） |
| InfiRay **Tiny2C**（AC020） | 256×192 | ✅ 支援（原廠 AC020 SDK） | 🧪 即時影像，尚未實機測試 |
| InfiRay **Tiny1C** / **Tiny1B**（USB） | 256×192 | ✅ 支援（2.9，原廠 IRUVC SDK） | 🧪 即時影像，尚未實機測試 |
| Topdon **TC001**（USB） | 256×192 | ✅ 當成 Tiny1C 使用（使用者回報，issue #45）——第一次請關掉畫面右上角的「**鏡像**」圖示，之後會記住 | 🧪 即時影像，尚未實機測試 |
| 海康 **TB-4117-3/S**（USB） | 160×120 | ✅ 支援（2.9）— 新版韌體約 23 fps，舊版 V5.x 約 3 fps | 🧪 沿用手機版協定（libusb），尚未實機測試；Windows 要 WinUSB（Zadig） |
| 海康 **`2BDF:0102`** 模組（USB）：夜貓 JS-P20、**HIKMICRO Mini2 V2**；HTI HT-203U、Topdon TC001 Mini 代碼相同 | 256×192 | 🧪 JS-P20（2.28 起可切換高低增益）和 Mini2 V2（2.33 起，溫度驗證到 45 °C）實測都是 25 fps；其他型號未測；發射率用相機自己的設定 | — |
| 高德智感 **MobIR 2S** / **2T**（USB） | 256×192 | 🧪 實驗性 — 2S 實機可出圖；不控制對焦（原廠 ZM11A SDK） | — 不支援 |
| Thermal Master **P3** / **P1**（USB） | 256×192 / 160×120 | 🧪 測試版（2.17.16，不需廠商 SDK）——P3 由使用者實機測過；只有高增益（−20…150 °C）；P1 未測試 | 🧪 沿用手機版程式（libusb）——P3 已在 Windows 11 實測（約 25 fps）；P1 未測試；Windows 需要 WinUSB 驅動（原廠電腦軟體會安裝） |
| Thermal Master **X3**（AC020，USB） | 384×288 | 🧪 測試中：2.28 起有即時畫面，可換色盤、套用 AI 超解析，最冷和最熱處有溫度估計值（#104） | 🧪 測試中：0.3.21 起讀 384×290、60 fps；目前只有影像，還沒有溫度（#99）；不用裝驅動 |
| Seek Thermal **Compact** / **Compact PRO**（USB） | 206×154 / 320×240 | 🧪 測試版，2.23 起（不需廠商 SDK）——Compact 已實機測試；近似溫度（原始計數）；PRO 未測試 | 🧪 沿用手機版協定（libusb）——Compact 已於 Linux 實測；Windows 要 WinUSB（Zadig）；PRO 未測試 |

## ✨ 特色

| 🧠 Thermal SR | 🔀 可見光融合 | 🎞️ 30 fps 流暢畫面 |
|:---:|:---:|:---:|
| <img src="docs/live_view.jpg" width="240" alt="Thermal SR 即時畫面"> | <img src="docs/fusion_building.jpg" width="240" alt="大樓的可見光融合"> | <img src="docs/fusion_night.jpg" width="240" alt="夜間廣域搜尋融合"> |
| AI 超解析，160×120 → 640×480 即時運算，參考目前和前兩張畫面，以次像素精度對齊；範圍防護讓它不會憑空畫出熱點或冷點 | 手機鏡頭的輪廓、混合，或在廣角畫面中顯示熱像——先校正一次，AI 就能自動對齊兩顆鏡頭 | 補幀把 15 fps 的感測器變成 30 fps 畫面，融合模式也有；讀值一律來自真實畫面 |
| **🎨 色盤與測溫** | **⚙️ 處理器** | **📦 還有** |
| <img src="docs/palettes.jpg" width="240" alt="九種色盤"> | <img src="docs/processor_panel.jpg" width="240" alt="處理器面板"> | 拍照與 HEVC 錄影 · `.mgt` 溫度檔 · 發射率 · °C / °F · 雙指縮放 · 外加鏡頭的平場校正 · 細節增強 · English、繁體中文、简体中文 |
| 9 種色盤；MIN / MAX / CTR 標記；最多 6 個點、框、線 | 每個步驟自選 NPU、GPU 或 CPU，即時顯示每幀耗時和整機耗電 | |

> [!IMPORTANT]
> **可見光融合：先校正，AI 對齊才會準。** AI 對齊只修正校正後剩下的偏差。每台熱像儀在每支手機上做一次：
> 打開融合，從選單（☰）的 *可見光融合* → *物距與校正* 按 **校正精靈**。*簡易* 模式只要用尺量鏡頭間距，再手動對齊遠（3 公尺以上）、近各一次，
> 不用量距離。存了兩個以上距離的對齊之後，AI 對齊還能從比對結果推算物體距離，遠近都疊得準；
> 沒有校正時，它只能平移熱像，大小仍是依鏡頭估算的值。

<details>
<summary><b>Android App 全部功能</b></summary>

| | |
|---|---|
| 📱 **支援 Android 15+** | 原廠 MAG-Cx / MAG-Mx 跑不動的地方，它可以。 |
| 🌡️ **真實絕對溫度** | 直接取自原廠 SDK，已完整校正，免手動校準。 |
| 📷 **一個 App 多款模組** | Magnity MAG160 / MAG-Mx、InfiRay **Tiny2C**、**Tiny1C** / **Tiny1B**、Topdon **TC001**、高德 **MobIR 2S**、Thermal Master **P3**（256×192）、Seek Thermal **Compact** / **PRO**，以及海康 **TB-4117** — 插哪台都會自動辨識。 |
| 🎯 **MIN / MAX / CTR 標記與多點、方框、線段測溫** | 一眼找出最熱、最冷點，中心十字直接讀溫；開啟 SPOT 後最多同時放 6 個測量——點一下是測溫點，拖曳畫方框或線段——溫度直接標在畫面上（框顯示平均，框與線另標出各自的最高與最低點），拍照與錄影也會帶上；搭配即時色條與平滑跟隨的自動範圍。 |
| 🤏 **絲滑縮放** | 雙指捏合放大熱像畫面的任何位置，最高 8×，並可拖動查看（SPOT 關閉時單指即可）；透明的 1× 鈕平滑回到全畫面；捏合時顯示倍率，可見光融合的廣域搜尋也能捏合 — 只影響畫面，讀值與錄影仍是整張畫面。 |
| 🔄 **旋轉、鏡像、全螢幕** | 用畫面右上角的圖示把畫面左轉或右轉 90°、左右鏡像（每台熱像儀各自記住，錄影照畫面方向存）；增益和錄影時間也疊在畫面上。雙擊畫面切換全螢幕：只留畫面和色條，左右鋪滿。 |
| ⭕ **平場校正（鏡頭鍋蓋）** | 大鏡頭或外加鏡頭造成邊緣冷一圈：對著均勻物體校正一次，之後每幀自動扣除——每台相機（與增益）各一份，手機與電腦版都有，不寫入相機。 |
| 🔍 **細節增強（DDE）** | 「Thermal SR」面板裡的滑桿，0% = 關：把高溫物旁邊的淡淡紋理帶出來，直接加在超分後的畫面上，邊緣不會變粗。顏色不再精確對應溫度，讀值不受影響。 |
| ⚙️ **處理器面板** | 點「加速」標籤：Thermal SR、補幀合成各自選 NPU、GPU 或 CPU，看每個步驟的每幀耗時、幀率和處理器負載，以及整機耗電和電池溫度的圖表。 |
| 🎞️ **補幀 ×2** | 可選：以熱像溫度場的光流算出中間幀，畫面幀率加倍（Android 13 以上由 GPU 繪製），15 fps 相機的廣域搜尋融合也有 — 只影響畫面；讀值、截圖、錄影都用真實幀。 |
| 🧠 **多幀 Thermal SR（v9）** | 因果式多幀超解析（causal burst super-resolution）：手持時的自然微晃讓每幀錯開不到一個像素，目前和前兩幀以次像素精度對齊後，含有單張畫面沒有的真實細節。網路同時拿到時域降噪後的畫面，所以畫面維持乾淨；v9 還看得到先前各幀累積的平均畫面，在上面繼續補細節：在 160×120 實拍錄影上，邊緣比 v8c 銳利約 5%。防過衝限制讓它畫不出比周圍實測更熱或更冷的點。所有 256×192 的相機（Tiny 系列、TC001…）有自己較小的 v9，其他不超過 320×240 的相機共用一個 NPU 模型；手機跑不動完整模型時會自動降到 medium。歷次訓練的模型與評估：[`sr_train/MODEL_HISTORY.md`](sr_train/MODEL_HISTORY.md)。 |
| ✨ **高畫質** | 預設開啟：把前後幾張超解析畫面先跟著手的移動對齊再平均，雜訊和閃動少很多，邊緣一樣銳利；自己在動的東西會重新開始累積。融合用手機鏡頭的 1280×960 畫面繪製，160×120 相機的照片和錄影存成 960×1280。跑不動的手機會自動降級。 |
| 🎚️ **發射率可調** | ε 0.10–1.00 自由設定，皮膚、霧面塗漆、木材一鍵套用。 |
| 🌡️ **°C 或 °F** | 所有溫度可用攝氏或華氏顯示；錄影檔仍存攝氏。 |
| 🚀 **4× AI 超解析** | 針對熱影像微調的 Real-ESRGAN 模型，透過 **LiteRT** 或 **ncnn + Vulkan** 在 GPU 上執行，把 160×120 變成清晰的 640×480。 |
| 🎚️ **Thermal SR 面板** | 點「Thermal SR」：在極致（160×120 相機）、完整、中量、輕量、微型、原生之間切換，旁邊就是整機耗電和每幀時間的曲線，馬上看出每個選擇的代價。 |
| 📸 **拍照** | 一鍵存成 PNG；開著可見光融合時，一次存下同一瞬間的可見光（彩色）、紅外、融合三張。 |
| 🎬 **錄影** | 硬體 **HEVC/H.265** 編碼，不支援時自動改用 H.264。 |
| 🌡️ **溫度碼流** | 拍照與錄影可另存 `.mgt` 溫度檔，記下每個像素的 °C；事後在 App 內開啟，任一幀、任一點都能讀出溫度，畫面套用與即時畫面相同的降噪與超分。 |
| 🔀 **可見光融合（beta）** | 把手機相機的輪廓疊到熱像上（MSX 風格）、混合顯示，或在大視野可見光畫面中搜尋目標（畫面上有半透明 +/− 按鈕，以熱像為中心放大）；可用校正精靈校正對齊（簡易：用尺量鏡頭間距，遠近各對齊一次，不用量距離；進階：多個實量距離的直線擬合），並以十字標出可見光測距的位置。**請先校正**：AI 對齊是建立在校正之上（見上方說明）。 |
| 📍 **可選 geo-tag** | 截圖與錄影寫入精確 GPS 位置——預設關閉，由你決定。 |
| 🌐 **介面語言** | English、繁體中文、简体中文，在側邊選單切換（也可跟隨系統）。 |
| 💾 **記住你的設定** | 色盤、溫度範圍、旋轉、放大方式、發射率等，重開 App 不必重設。 |
| 🚫 **無浮水印** | 你的影像就是你的。 |
| 👍 **精簡直式介面** | 為現場單手操作而設計。 |

</details>

## 🖥️ 電腦版（Windows / Linux）— 預覽

**LibreTherm Desktop** 把 App 搬到電腦上，畫面處理和手機版用同一份程式：可以播放手機錄的溫度檔，
也能接熱像儀看即時影像。

<details>
<summary><b>電腦版全部功能</b></summary>

| | |
|---|---|
| 🎞️ **播放 `.mgt` 溫度檔** | 手機拍照或錄影時一起存的溫度檔：播放、逐幀、拖曳、0.25–4 倍速，色盤、顯示 γ、自動或手動範圍、時域降噪、DDE 都和手機一樣。 |
| 🌡️ **任意點讀溫度** | 最高 / 最低 / 中心標記，游標所在點的溫度，點一下固定測點；讀數列就在畫面正下方——讀數一律來自原始溫度。 |
| 📷 **即時影像** | InfiRay Tiny1C / Tiny1B / Tiny2C 走系統內建的鏡頭驅動（不用裝驅動）；MAG160 用模擬器執行原廠 SDK（SDK 檔要自備，LibreTherm 不附）；HIK 4117 沿用手機版協定。都可以錄成 `.mgt`，也能同時錄成帶有標記和色條的 MP4，任何播放器都能開；開啟的 `.mgt` 也能匯出成 MP4，超解析和補幀照畫面存下來。**Tiny 和 HIK 還沒在實機上測過。** |
| 🧠 **GPU 超解析** | 手機版的超解析模型（v9：輕量、中量、完整、極致），透過 Vulkan 跑在 Intel / AMD / NVIDIA 顯卡，Intel 內顯和 NPU 另用 OpenVINO（快好幾倍），AMD Ryzen AI 300 以後的 NPU 和 NVIDIA RTX 30 以後的顯示卡可用 Windows ML（實驗性，需 Windows 11 24H2，按一次按鈕設定），Linux 上的 NVIDIA GTX 16／RTX 20 以後可另外下載 CUDA（1.2 GB，按一次按鈕），或跑在 CPU；「自動」會先量這台電腦的速度，挑跟得上相機幀率的最清晰模型和最快的裝置。補幀 ×2 在自己的執行緒上跑，顯示幀率加倍。 |
| 📐 **分析工具** | 最多 8 個測點和 8 個框（平均 / 最高 / 最低）、剖面線和曲線、直方圖；拍照（PNG + 單幀 `.mgt`，Ctrl+S），可在畫面下方附上所有數值；匯出單幀溫度或整段錄影讀數的 CSV。 |
| 📄 **報告** | 一個 HTML 檔（Ctrl+P）：影像和標記、點／面／線分析、相對統計、時間趨勢和趨勢線；列印可轉成 PDF。 |
| 🎯 **發射率** | 設定 ε 和反射溫度，在電腦上換算（8–14 µm 波段輻射），不寫入熱像儀。 |
| 🌡️ **°C 或 °F** | 在設定裡選單位；匯出的 CSV 和錄影檔仍是攝氏。 |
| 🌐 **介面** | 上方工具列放常用功能，側欄是「顯示／量測／畫質／設定」四張可收合的卡片、可以整個收起；滾輪縮放、全螢幕（F11）、拖放開檔；畫面隨視窗縮放（可選保持比例或填滿）；介面語言可選繁中、簡中、English 或跟隨系統。 |
| 🔄 **旋轉、鏡像、AUTO γ** | 畫面轉 90° / 180° / 270°、左右鏡像，錄影檔和每台熱像儀各自記住，錄影照畫面方向存（和手機一樣）；AUTO γ 讓 γ 跟著場景。 |

</details>

**下載**：[desktop-v0.3.26](https://github.com/delphicchen/LibreTherm/releases/tag/desktop-v0.3.26)，免安裝、已內附 Java：

- **Windows 10 / 11（x64）**：`LibreTherm-desktop-0.3.26-windows-x64.exe`——單一檔案，雙擊就能開。
  第一次啟動會解壓到 `%LOCALAPPDATA%\LibreTherm`（約 85 MB，幾秒鐘），之後啟動很快。
  目前沒有程式碼簽章，SmartScreen 可能會擋：按 **其他資訊 → 仍要執行**。另有免安裝 `.zip`
  （資料夾裡的 `LibreTherm.exe`）。
- **Linux（x64）**：`LibreTherm-desktop-0.3.26-linux-amd64.deb`（Debian 12 以上 / Ubuntu 22.04 以上：`sudo apt install ./LibreTherm-desktop-0.3.26-linux-amd64.deb`，裝好後在「圖形」選單裡），或解開 `LibreTherm-desktop-0.3.26-linux-x64.tar.gz`，執行 `LibreTherm/bin/LibreTherm`。

**接下來**：實機測試（Tiny、HIK、Windows）、可見光融合；高德 MobIR 不在電腦版規劃內。細節與編譯方式見 [`android2/desktop/`](android2/desktop/README.md)。

## 🔬 怎麼做到的

- **先逆向，再重寫。** Magnity 的 SDK 和 USB 協定都拆解過了（[`PROTOCOL.md`](PROTOCOL.md)、
  [`REVERSE_ENGINEERING.md`](android2/REVERSE_ENGINEERING.md)）；其他模組則透過各家原廠自己的 SDK。
  電腦版用模擬器（Dynarmic）執行手機上的 ARM64 Magnity 函式庫，所以 MAG160 在 Linux 和 Windows 上也能出圖。
- **Thermal SR** 以 Real-ESRGAN 為起點，用熱像資料（FLIR ADAS、CIDIS）訓練成跟得上相機的小型網路
  （[`sr_train/`](sr_train/README.md)），可以跑在手機的 NPU（聯發科、驍龍，int8 量化模型）、GPU（LiteRT 或 ncnn + Vulkan）或 CPU。
- **融合**依鏡頭間距和物體距離，把熱像放進手機鏡頭的畫面，剩下的偏差由對齊網路量出來，所以要先校正。
- **補幀**在 160×120 的溫度場上算光流，中間那張由 GPU 繪製（Android 13 以上）。

## 🤝 一起支援更多模組

每款模組的通訊協定都不一樣。有原廠的 **Android SDK** 或**協定文件**，就能很快加上支援；
沒有的話得先逆向分析，要花上很多倍的時間。如果你是模組廠商或經銷商，或手上有某款模組的
SDK、文件或可供測試的實機，歡迎[開 issue](https://github.com/delphicchen/LibreTherm/issues) 聯繫——這是讓更多模組獲得支援最直接
的方式。

**模組廠商**：只要提供允許我們散布的 SDK 或通訊協定文件，並配合測試（最好有一台樣品），實機測試通過後
就會列入支援清單。列入清單不收費，贊助也不影響能否列入與測試結果。

## 😤 緣起

Magnity **MAG-Mx / MAG-Cx** USB 熱像儀（VID `0x833C`）硬體很好，但原廠 App
**在 Android 15 以上已經無法使用**。插上新手機，什麼都沒有。於是透過逆向工程原廠 SDK，
為它從零重寫了這個 App，之後再擴展到其他模組。

## 🧰 本專案還包含

- **🐧 Python 版 MAG160 Linux 檢視器**（`viewer.py`，最早的原型）——純 Python 即時 160×120 @ 15 fps、與原廠逐位元一致的
  NUC、平場 / 壞點 / 降噪處理、基於 Planck 的 °C 讀值。快速開始：
  ```bash
  pip install pyusb numpy pillow PySide6 matplotlib
  sudo cp 99-magnity-thermal.rules /etc/udev/rules.d/ && sudo udevadm control --reload-rules
  python3 viewer.py
  ```
- **🧠 訓練你自己的熱影像超解析模型**——Colab 流程在 [`sr_train/`](sr_train/README.md)。
- **🧪 自動化測試**——共用的影像處理、`.mgt` 格式、海康串流解析：在 `android2/desktop/` 執行 `./gradlew test`；
  超分的範圍保護（C++）：在同一處執行 `sh native/tests/run.sh`。
- **🔬 逆向工程筆記**——完整 USB 協定見 [`PROTOCOL.md`](PROTOCOL.md)，SDK 與校正分析見
  [`android2/REVERSE_ENGINEERING.md`](android2/REVERSE_ENGINEERING.md)。
- **`android/`**——較早期的 Android 移植版，使用完全開源、不依賴 SDK 的處理流程。
- **🛠️ 自行編譯 Android App**：
   ```sh
   cd android2
   JAVA_HOME=/path/to/android-studio/jbr ./gradlew :app:assembleRelease   # → app/build/outputs/apk/release/
   ```


> **注意：**原廠 SDK（`libcoresdk.so` 及 `android2/lib/` 下的 AAR 檔）**不包含**在本
> repository 中，請從你自己持有的原廠軟體取得。

## 🗒️ 版本紀錄

每一版改了什麼：[`CHANGELOG.zh-TW.md`](CHANGELOG.zh-TW.md)。下載與發佈說明：[Releases](https://github.com/delphicchen/LibreTherm/releases)。

## 🙏 感謝

- [@NilsSei](https://github.com/NilsSei)：Topdon TC001 的回報，以及 Tiny1 模組資訊的程式（#45、#47）。
- [@user-42](https://github.com/user-42)：Thermal Master P3 的移植，並在 P3 上實測（在 Reddit 分享）。
- Krastanov 的 [ht-203u-linux](https://github.com/Krastanov/ht-203u-linux) — 海康 `2BDF:0102` 的溫度串流協定（CC0）。
- SimpleCarrot42 的 [tc001-nixos](https://github.com/SimpleCarrot42/tc001-nixos) 與 babs 的 [tc001-mini-linux](https://github.com/babs/tc001-mini-linux) — `2BDF:0102` 只送溫度的影像尺寸（MIT）。
- ferrolho 的 [thermal-master-viewer](https://github.com/ferrolho/thermal-master-viewer) 與 jvdillon 的 [p3-ir-camera](https://github.com/jvdillon/p3-ir-camera)：
  Thermal Master P3 / P1 的 USB 協定（Apache-2.0）。
- [libseek-thermal](https://github.com/OpenThermal/libseek-thermal)（MIT）與 [seek-thermal-documentation](https://github.com/lod/seek-thermal-documentation)：
  Seek Thermal Compact / Compact PRO 的 USB 協定。
- 每一位在 issue、EEVblog、Reddit 回報、測試和討論的人。
- 本專案用到的開源成果：ncnn、Real-ESRGAN、LiteRT、Dynarmic、libusb、Compose Multiplatform；
  訓練資料來自 FLIR ADAS 和 CIDIS——詳見 [`THIRD_PARTY_NOTICES.md`](android2/THIRD_PARTY_NOTICES.md)。

## 📜 授權

**非商業用途免費**——個人、研究、教育與業餘用途皆可。商業用途需另行取得書面授權，詳見
[`LICENSE`](LICENSE)。第三方元件依其各自授權條款
（[`android2/THIRD_PARTY_NOTICES.md`](android2/THIRD_PARTY_NOTICES.md)）。Magnity / Elo SDK
為專有軟體，本專案不授權也不散布。

訓練出的 AI 模型同樣適用：不論格式，也包括以其微調、轉檔或蒸餾而來的模型（見
[`MODELS.md`](MODELS.md)）。每個版本的發布說明都會列出所附模型的 SHA-256。

溫度讀值僅供參考，本軟體並非經校正的量測儀器。

## ⭐ 讓你的熱像儀復活了嗎？

**幫這個 repository 按個星星**——這是我決定要不要繼續打磨它的依據。
歡迎提 Issue 和 Pull Request。

如果它救活了你的熱像儀，也可以[在 Ko-fi 請我喝杯咖啡 ☕](https://ko-fi.com/delphicchen)。
