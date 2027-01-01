package com.magnity.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.magnity.viewer.pipeline.TempUnit
import java.util.Locale

/** UI text in the phone app's three languages: the system's, or the one picked in the
 *  settings ([pickLanguage]) — every string is read afresh, so the window redraws in it. */
object S {
    private enum class Lang { EN, TW, CN }

    private val system = Locale.getDefault().let { l ->
        when {
            l.language != "zh" -> Lang.EN
            l.script == "Hans" || l.country == "CN" || l.country == "SG" -> Lang.CN
            else -> Lang.TW
        }
    }

    /** [LANGUAGES]: "system", "zh-TW", "zh-CN" or "en". */
    var language by mutableStateOf(System.getenv("LIBRETHERM_LANG") ?: Settings.language)   // the variable: screenshots
        private set
    val LANGUAGES = listOf("system", "zh-TW", "zh-CN", "en")
    fun pickLanguage(c: String) { language = c; Settings.language = c }
    fun languageName(c: String) = when (c) {
        "zh-TW" -> "繁體中文"
        "zh-CN" -> "简体中文"
        "en" -> "English"
        else -> t("Follow the system", "跟隨系統", "跟随系统")
    }

    private val lang: Lang get() = when (language) { "en" -> Lang.EN; "zh-TW" -> Lang.TW; "zh-CN" -> Lang.CN; else -> system }

    private fun t(en: String, tw: String, cn: String) = when (lang) { Lang.EN -> en; Lang.TW -> tw; Lang.CN -> cn }

    val appName get() = "LibreTherm"
    val open get() = t("Open…", "開啟…", "打开…")
    val openTitle get() = t("Open a temperature recording", "開啟溫度錄影", "打开温度录像")
    val noFile get() = t("Open a LibreTherm temperature recording (.mgt) — Open… or Ctrl+O — or connect a camera.",
                   "開啟 LibreTherm 的溫度錄影（.mgt）— 按「開啟」或 Ctrl+O — 或接上熱像儀。",
                   "打开 LibreTherm 的温度录像（.mgt）— 按「打开」或 Ctrl+O — 或接上热像仪。")
    val palette get() = t("Palette", "色盤", "色盘")
    val gamma get() = t("Display γ", "顯示 γ", "显示 γ")
    val gammaAuto get() = t("AUTO γ", "AUTO γ", "AUTO γ")
    val gammaAutoHint get() = t("γ follows the scene: its median temperature gets the palette's middle colour; dragging γ turns AUTO off",
                          "γ 跟著場景：中位數溫度對到色盤的中間色；拖動 γ 就回到手動",
                          "γ 跟着场景：中位数温度对到色盘的中间色；拖动 γ 就回到手动")
    val orientation get() = t("Orientation", "畫面方向", "画面方向")
    fun rotated(deg: Int) = t("Turned $deg°", "已轉 $deg°", "已转 $deg°")
    val mirror get() = t("Mirror (left ↔ right)", "鏡像（左右翻轉）", "镜像（左右翻转）")
    val orientHint get() = t("remembered for recordings and for each camera; recordings are saved turned as shown",
                       "錄影檔和每台熱像儀各自記住；錄影會照畫面方向存",
                       "录像文件和每台热像仪各自记住；录像会照画面方向保存")
    val orientLocked get() = t("can't change while recording", "錄影中不能改", "录像中不能改")
    val range get() = t("Range", "溫度範圍", "温度范围")
    val auto get() = t("Auto", "自動", "自动")
    val low get() = TempUnit.symbol.let { u -> t("Low $u", "低 $u", "低 $u") }
    val high get() = TempUnit.symbol.let { u -> t("High $u", "高 $u", "高 $u") }
    val useCurrent get() = t("Use current", "用目前範圍", "用当前范围")
    val denoise get() = t("Temporal denoise", "時域降噪", "时域降噪")
    val dde get() = t("Detail enhancement (DDE)", "細節增強（DDE）", "细节增强（DDE）")
    val off get() = t("Off", "關", "关")
    val ddeHint get() = t("display only — colours no longer match °C exactly", "只影響畫面 — 顏色不再精確對應溫度",
                    "仅影响画面 — 颜色不再精确对应温度")
    val smooth get() = t("Smooth ×4 (bicubic)", "平滑 ×4（雙三次）", "平滑 ×4（双三次）")
    val flatField get() = t("Flat field (lens ring)", "平場校正（鏡頭鍋蓋）", "平场校正（镜头锅盖）")
    val flatHint get() = t("For a bigger or add-on lens whose edge reads colder than the centre: hold something matte, flat and not shiny (cardboard, a book cover, a wall) close in front of the lens so it fills the view — near, not touching — click Calibrate and hold still for a few seconds; best after the camera has run 5–10 minutes. Kept per camera; nothing is written to the camera.",
                           "大鏡頭或外加鏡頭造成邊緣比中心冷一圈時使用：拿霧面、平整、不反光的東西（紙箱、書的封面、牆）靠近鏡頭擋滿畫面——靠近但不要貼住，按「校正」並保持不動幾秒；相機開機 5–10 分鐘後再校正最準。每台相機各存一份，不寫入相機。",
                           "大镜头或外加镜头造成边缘比中心冷一圈时使用：拿哑光、平整、不反光的东西（纸箱、书的封面、墙）靠近镜头挡满画面——靠近但不要贴住，按“校正”并保持不动几秒；相机开机 5–10 分钟后再校正最准。每台相机各存一份，不写入相机。")
    fun flatSaved(c: String) = t("Calibrated: corrects up to $c", "已校正：最大修正 $c", "已校正：最大修正 $c")
    val flatCalibrate get() = t("Calibrate", "校正", "校正")
    val flatBusy get() = t("Hold still…", "保持不動…", "保持不动…")
    val flatClear get() = t("Clear", "清除", "清除")
    val flatHold get() = t("Hold still on the uniform view…", "對著均勻物體保持不動…", "对着均匀物体保持不动…")
    fun flatDone(c: String) = t("Flat field saved: corrects up to $c", "平場校正完成：最大修正 $c", "平场校正完成：最大修正 $c")
    fun flatFailed(c: String) = t("Flat field not saved: the view spans $c — something warm or cold is in it",
                                  "平場校正未儲存：畫面溫差 $c，裡面有熱或冷的東西", "平场校正未保存：画面温差 $c，里面有热或冷的东西")
    fun flatMoved(c: String) = t("Flat field not saved: the view changed by $c while calibrating (moved, or an FFC) — try again",
                                 "平場校正未儲存：校正時畫面變化了 $c（移動或剛好 FFC），請再試一次",
                                 "平场校正未保存：校正时画面变化了 $c（移动或刚好 FFC），请再试一次")
    fun flatSmall(c: String) = t("Flat field saved: only $c — this lens shows no ring to speak of",
                                 "平場校正已儲存：最大只差 $c，這個鏡頭沒有明顯鍋蓋", "平场校正已保存：最大只差 $c，这个镜头没有明显锅盖")
    val sr get() = t("Thermal SR ×4 (AI)", "AI 超分 ×4（Thermal SR）", "AI 超分 ×4（Thermal SR）")
    val srAuto get() = t("Automatic — the fastest here", "自動 — 這台最快的", "自动 — 这台最快的")
    val srCpu get() = "CPU"
    val srSmoothHint get() = t("used when Thermal SR is off or cannot run", "AI 超分關閉或無法執行時使用",
                         "AI 超分关闭或无法运行时使用")
    fun srKind(k: String) = when (k) {
        "discrete", "gpu" -> t("discrete", "獨顯", "独显")
        "integrated" -> t("integrated", "內顯", "集显")
        "npu" -> "NPU"
        else -> k
    }
    fun srCannot(why: String) = t("Thermal SR cannot run: $why — bicubic instead", "AI 超分無法執行：$why，改用雙三次",
                                  "AI 超分无法运行：$why，改用双三次")
    val readouts get() = t("Readouts", "讀數", "读数")
    val max get() = t("Max", "最高", "最高")
    val min get() = t("Min", "最低", "最低")
    val center get() = t("Centre", "中心", "中心")
    val spot get() = t("Spot", "測點", "测点")
    val cursor get() = t("Cursor", "游標", "光标")
    val spotHint get() = t("Click the picture to pin spots (S1, S2 … up to 8); click one again to remove it.", "點畫面固定測點（S1、S2…最多 8 個），再點一次取消。",
                     "点画面固定测点（S1、S2…最多 8 个），再点一次取消。")
    val file get() = t("File", "檔案", "文件")
    val size get() = t("Size", "解析度", "分辨率")
    val frames get() = t("Frames", "幀數", "帧数")
    val duration get() = t("Length", "長度", "长度")
    val rate get() = t("Frame rate", "幀率", "帧率")
    val emissivity get() = t("Emissivity", "發射率", "发射率")
    val recorded get() = t("Recorded", "錄製時間", "录制时间")
    val speed get() = t("Speed", "速度", "速度")
    val loop get() = t("Loop", "循環", "循环")
    val camera get() = t("Camera", "熱像儀", "热像仪")
    val findCameras get() = t("Find cameras", "尋找熱像儀", "寻找热像仪")
    // no thermal camera in the list: what is on USB (UsbSeen)
    val noThermal get() = t("No thermal camera found: this computer does not see one it knows on USB.",
                            "找不到熱像儀：這台電腦的 USB 上沒有認得的熱像儀。", "找不到热像仪：这台电脑的 USB 上没有认得的热像仪。")
    val checkCable get() = t("Try another cable (many USB-C cables only charge), turn the plug over, or use another port. Then press Find cameras.",
                             "請換一條能傳資料的線（很多 USB-C 線只能充電）、把接頭翻面，或換一個 USB 孔，再按「尋找熱像儀」。",
                             "请换一条能传数据的线（很多 USB-C 线只能充电）、把接头翻面，或换一个 USB 口，再按「寻找热像仪」。")
    fun thermalNotReady(which: String) = t("On USB, but it can't be opened here: $which. Unplug it and plug it in again, and close other camera apps. If that does not help, this version may not support it yet.",
                                           "USB 上有 $which，但這裡無法開啟。請重新插拔，並關閉其他相機程式；還是不行的話，可能是這個版本尚未支援。",
                                           "USB 上有 $which，但这里无法打开。请重新插拔，并关闭其他相机程序；还是不行的话，可能是这个版本尚未支持。")
    fun usbSeen(list: String) = t("On USB now (send us this list if your camera is in it):\n$list", "目前 USB 上的裝置（如果你的熱像儀在裡面，請把這份清單傳給我們）：\n$list",
                                  "目前 USB 上的设备（如果你的热像仪在里面，请把这份清单发给我们）：\n$list")
    val usbNothing get() = t("Nothing is on USB.", "USB 上沒有任何裝置。", "USB 上没有任何设备。")
    fun usbUnreadable(why: String) = t("USB can't be read: $why", "無法讀取 USB：$why", "无法读取 USB：$why")
    val usbCamera get() = t("camera", "攝影機", "摄像头")
    val usbAudio get() = t("audio", "音訊裝置", "音频设备")
    val usbStorage get() = t("storage", "儲存裝置", "存储设备")
    val usbWireless get() = t("Bluetooth / wireless", "藍牙／無線", "蓝牙／无线")
    val usbPrinter get() = t("printer", "印表機", "打印机")
    val usbInput get() = t("keyboard / mouse or similar", "鍵盤、滑鼠之類", "键盘、鼠标之类")
    val otherCamera get() = t("not a thermal camera — brightness shown as °C, to test the path only",
                        "不是熱像儀 — 亮度當溫度顯示，只用來測試", "不是热像仪 — 亮度当温度显示，仅用于测试")
    val cameraInTesting get() = t("in testing: check its temperatures against something you know",
                        "測試中：請先用已知溫度的東西核對讀數", "测试中：请先用已知温度的东西核对读数")
    val rawFrames get() = t("Save raw frames, to help us support this camera", "儲存原始畫面，協助我們支援這台相機", "保存原始画面，协助我们支持这台相机")
    val rawReading get() = t("Reading raw frames from the camera… (up to half a minute)", "正在讀取相機的原始畫面…（最多半分鐘）", "正在读取相机的原始画面…（最多半分钟）")
    fun rawSaved(path: String) = t("Saved $path — it holds pictures from the camera; attach it to your GitHub issue",
                                   "已存 $path — 內含相機拍到的畫面，可以附在 GitHub issue", "已保存 $path — 内含相机拍到的画面，可以附在 GitHub issue")
    fun cameraNoAnswer(why: String) = t("does not answer: $why. Unplugging it and plugging it in again may help.",
                                        "沒有回應：$why。可以試試拔掉再重新插上。", "没有响应：$why。可以试试拔掉再重新插上。")
    val pictureOnly get() = t("Picture only — the °C shown are NOT real. We don't have this camera's temperatures yet: please save raw frames (camera menu) and send them to us.",
                               "只有影像，顯示的 °C 不是真的溫度。我們還讀不到這台相機的溫度，請在相機選單儲存原始畫面並傳給我們。",
                               "只有影像，显示的 °C 不是真的温度。我们还读不到这台相机的温度，请在相机菜单保存原始画面并发给我们。")
    val waitingPicture get() = t("Waiting for the first picture…", "等待第一張畫面…", "等待第一张画面…")
    fun afterFrames(n: Long) = t("after $n frames", "已收到 $n 格", "已收到 $n 帧")
    fun noFrames(s: Long) = t("it sent no picture for $s seconds. Unplug it, plug it in again and close other programs that use it.",
                              "$s 秒內沒有送出任何畫面。請拔掉重新插上，並關閉其他使用相機的程式。",
                              "$s 秒内没有送出任何画面。请拔掉重新插上，并关闭其他使用相机的程序。")
    fun wrongFrames(got: Int, want: Int) = t("its frames hold $got bytes instead of $want", "畫面資料是 $got 位元組，應該是 $want", "画面数据是 $got 字节，应该是 $want")
    fun flatFrames(raw: Int) = t("Pictures arrive, but without temperatures: every value is $raw. Please save raw frames (camera menu) and send them to us.",
                                 "有收到畫面，但裡面沒有溫度：每個值都是 $raw。請用相機選單的「儲存原始畫面」存檔傳給我們。",
                                 "有收到画面，但里面没有温度：每个值都是 $raw。请用相机菜单的「保存原始画面」保存后发给我们。")
    val disconnect get() = t("Disconnect", "中斷連線", "断开连接")
    val ffc get() = t("FFC (shutter)", "FFC 校正", "FFC 校正")
    val mag160Detail get() = t("vendor SDK, run in an emulator", "原廠 SDK（模擬器執行）", "原厂 SDK（模拟器运行）")
    val sdkMissing get() = t("first time: choose libcoresdk.so, or the LibreTherm APK that carries it",
                       "第一次使用：選 libcoresdk.so，或直接選 LibreTherm 的 APK", "第一次使用：选 libcoresdk.so，或直接选 LibreTherm 的 APK")
    val sdkPickTitle get() = t("The MAG160 SDK: libcoresdk.so (arm64-v8a) or the LibreTherm APK",
                         "MAG160 SDK：libcoresdk.so（arm64-v8a）或 LibreTherm 的 APK", "MAG160 SDK：libcoresdk.so（arm64-v8a）或 LibreTherm 的 APK")
    val sdkChange get() = t("Use another SDK file…", "更換 SDK 檔…", "更换 SDK 文件…")
    val sdkArm32 get() = t("this is the 32-bit SDK (armeabi-v7a); the 64-bit one (arm64-v8a) is needed",
                     "這是 32 位元的 SDK（armeabi-v7a），要用 64 位元版（arm64-v8a）", "这是 32 位的 SDK（armeabi-v7a），需要 64 位版（arm64-v8a）")
    val sdkNotInApk get() = t("this APK has no lib/arm64-v8a/libcoresdk.so", "這個 APK 裡沒有 lib/arm64-v8a/libcoresdk.so",
                        "这个 APK 里没有 lib/arm64-v8a/libcoresdk.so")
    val sdkNotSdk get() = t("not the MAG160 SDK (libcoresdk.so, arm64-v8a)", "不是 MAG160 的 SDK（libcoresdk.so，arm64-v8a）",
                      "不是 MAG160 的 SDK（libcoresdk.so，arm64-v8a）")
    val mag160NotFound get() = t("no MAG160 on USB", "USB 上找不到 MAG160", "USB 上找不到 MAG160")
    val mag160NoAccess get() = if (NativeFiles.windows)
        t("no access to the MAG160: give it the WinUSB driver with Zadig first",
          "無法存取 MAG160：要先用 Zadig 把驅動換成 WinUSB", "无法访问 MAG160：要先用 Zadig 把驱动换成 WinUSB")
    else t("no USB permission for the MAG160: the .deb sets it up; otherwise add the udev rule (README)",
           "沒有 MAG160 的 USB 權限：裝 .deb 版會自動設定，否則要加 udev 規則（見 README）",
           "没有 MAG160 的 USB 权限：装 .deb 版会自动设置，否则要加 udev 规则（见 README）")
    val record get() = t("Record", "錄影", "录像")
    val stopRecord get() = t("Stop", "停止", "停止")
    val recordFolder get() = t("Folder…", "資料夾…", "文件夹…")
    val recordAs get() = t("Record as", "錄影格式", "录像格式")
    val recordAsHint get() = t("MP4: a video of the picture with its marks, for any player. .mgt: every pixel's temperature, to open and measure in LibreTherm again.",
        "MP4：畫面連同標記的影片，任何播放器都能開。.mgt：保留每個像素的溫度，可以在 LibreTherm 重新開啟和量測。",
        "MP4：画面连同标记的视频，任何播放器都能打开。.mgt：保留每个像素的温度，可以在 LibreTherm 重新打开和测量。")
    val recordFolderTitle get() = t("Where to save recordings", "錄影存放的資料夾", "录像保存的文件夹")
    fun recording(n: Int, s: Float) = t("REC %d frames · %.1f s", "錄影中 %d 幀 · %.1f 秒", "录像中 %d 帧 · %.1f 秒").format(n, s)
    fun saved(name: String) = t("Saved $name", "已存 $name", "已保存 $name")
    fun cameraFailed(why: String) = t("Camera: $why", "熱像儀：$why", "热像仪：$why")
    fun cameraLost(why: String) = t("The camera stopped: $why", "熱像儀中斷：$why", "热像仪中断：$why")
    fun recordFailed(why: String) = t("Recording failed: $why", "錄影失敗：$why", "录像失败：$why")
    fun openFailed(why: String) = t("Cannot open: $why", "無法開啟：$why", "无法打开：$why")
    fun saveFailed(why: String) = t("Could not save: $why", "無法儲存：$why", "无法保存：$why")

    val hikDetail get() = if (NativeFiles.windows)
        t("the phone app's protocol over WinUSB — give it that driver with Zadig first",
          "沿用手機版協定（WinUSB）— 要先用 Zadig 把驅動換成 WinUSB", "沿用手机版协议（WinUSB）— 要先用 Zadig 把驱动换成 WinUSB")
    else t("the phone app's protocol over libusb", "沿用手機版協定（libusb）", "沿用手机版协议（libusb）")
    val tmDetail get() = t("USB, −20…150 °C — starts in about 3 s", "USB，−20…150 °C — 約 3 秒後開始", "USB，−20…150 °C — 约 3 秒后开始")
    val hikTesting get() = t("finding its live stream (a few seconds)", "尋找即時溫度串流中（約數秒）", "寻找实时温度串流中（约数秒）")
    val seekDetail get() = if (NativeFiles.windows)
        t("open-source protocol over WinUSB — approximate °C; give it WinUSB with Zadig first",
          "開源協定（WinUSB）— 近似溫度；需先用 Zadig 換成 WinUSB", "开源协议（WinUSB）— 近似温度；需先用 Zadig 换成 WinUSB")
    else t("open-source protocol over libusb (approximate °C)", "開源協定（libusb，近似溫度）", "开源协议（libusb，近似温度）")

    // Thermal SR model, frame interpolation
    val srModel get() = t("Model", "模型", "模型")
    val srV6 get() = t("v6 — light", "v6 — 輕量", "v6 — 轻量")
    val srV7 get() = t("v7 — sharper, for a discrete GPU", "v7 — 較清晰，適合獨顯", "v7 — 较清晰，适合独显")
    val interp get() = t("Frame interpolation ×2", "補幀 ×2", "补帧 ×2")
    val interpHint get() = t("display only — an in-between picture measures nothing", "只影響畫面 — 中間幀不是量測值",
                       "仅影响画面 — 中间帧不是测量值")
    val interpWaiting get() = t("waiting for the next frame", "等待下一幀", "等待下一帧")
    val interpCut get() = t("skipped: the frames differ too much", "略過：前後兩幀差太多", "略过：前后两帧差太多")
    fun interpFailed(why: String) = t("cannot run: $why", "無法執行：$why", "无法运行：$why")

    // emissivity
    val emisCustom get() = t("Set the emissivity here", "在這裡設定發射率", "在这里设置发射率")
    fun emisSource(e: Float) = t("off: the file's / camera's own, %.2f", "關閉時用檔案 / 熱像儀的值：%.2f",
                                 "关闭时用文件 / 热像仪的值：%.2f").format(e)
    val reflected get() = TempUnit.symbol.let { u -> t("Reflected (surroundings) $u", "反射（環境）溫度 $u", "反射（环境）温度 $u") }
    val emisSkin get() = t("Skin .98", "皮膚 .98", "皮肤 .98")
    val emisMatte get() = t("Matte .95", "霧面 .95", "雾面 .95")
    val emisWood get() = t("Wood .90", "木材 .90", "木材 .90")
    val emisHint get() = t("converted on this computer — nothing is sent to the camera; shiny metal still reads low",
                     "在電腦上換算，不會寫入熱像儀；亮面金屬仍會偏低",
                     "在电脑上换算，不会写入热像仪；亮面金属仍会偏低")

    // tools, analysis, export
    val tools get() = t("Tools", "工具", "工具")
    val toolSpot get() = t("Spot", "測點", "测点")
    val toolRoi get() = t("Box", "框", "框")
    val toolLine get() = t("Profile line", "剖面線", "剖面线")
    val roiHint get() = t("Drag on the picture to draw a box (up to 8).", "在畫面上拖曳畫框（最多 8 個）。",
                    "在画面上拖拽画框（最多 8 个）。")
    val lineHint get() = t("Drag on the picture to draw the profile line; point at its chart to see the place on the line.", "在畫面上拖曳畫剖面線；游標移到圖表上，線上會標出對應位置。", "在画面上拖拽画剖面线；光标移到图表上，线上会标出对应位置。")
    // the report
    val htmlLang get() = t("en", "zh-Hant", "zh-Hans")
    val marks get() = t("Marks on the picture", "畫面上的標記", "画面上的标记")
    val marksHint get() = t("Also in snapshots, reports and videos. A click on Max, Min or Centre under the picture does the same.",
        "照片、報告和影片也一樣。點畫面下方的「最高」「最低」「中心」也能開關。", "照片、报告和视频也一样。点画面下方的“最高”“最低”“中心”也能开关。")
    fun markTip(on: Boolean) = if (on) t("Click to hide its mark on the picture", "點一下，隱藏畫面上的標記", "点一下，隐藏画面上的标记")
        else t("Click to show its mark on the picture", "點一下，顯示畫面上的標記", "点一下，显示画面上的标记")
    val valuesBox get() = t("Values table", "數值表", "数值表")
    val valuesHint get() = t("Max, min, centre, spots and boxes. In the window: a small table you can drag. In snapshots, reports and videos: a strip under the picture, with each box's and the line's mean, max and min.",
        "最高、最低、中心、測點和框。畫面上是可以拖動的小表格；照片、報告和影片則放在畫面下方，並列出每個框和剖面線的平均、最高、最低。", "最高、最低、中心、测点和框。画面上是可以拖动的小表格；照片、报告和视频则放在画面下方，并列出每个框和剖面线的平均、最高、最低。")
    val textSize get() = t("Text size", "文字大小", "文字大小")
    val textSizeHint get() = t("The labels and values on the picture, also in snapshots, reports and videos.", "畫面上的標籤和數值，照片、報告和影片也一樣。", "画面上的标签和数值，照片、报告和视频也一样。")
    val textSizes get() = listOf(t("Small", "小", "小"), t("Normal", "中", "中"), t("Large", "大", "大"))
    val report get() = t("Report", "報告", "报告")
    val saveReport get() = t("Save report…", "匯出報告…", "导出报告…")
    val reportHint get() = t("the picture, the spots, boxes and line, how they compare, and trends over time, as one HTML file (Ctrl+P); print it from the browser for a PDF", "影像、測點、框、剖面線、相對統計和時間趨勢，存成一個 HTML 檔（Ctrl+P）；從瀏覽器列印可轉成 PDF", "影像、测点、框、剖面线、相对统计和时间趋势，保存为一个 HTML 文件（Ctrl+P）；从浏览器打印可转成 PDF")
    val reportTitle get() = t("Thermal report", "熱像分析報告", "热像分析报告")
    val repPicture get() = t("Whole picture", "整個畫面", "整个画面")
    val repItem get() = t("Item", "項目", "项目")
    val repValue get() = t("Value", "數值", "数值")
    val repAverage get() = t("Average", "平均", "平均")
    val repStd get() = t("Std. deviation", "標準差", "标准差")
    val repFrame get() = t("Frame", "幀", "帧")
    val repCoords get() = t("Positions are (x, y) in sensor pixels from the top left, as the picture is turned.", "位置是 (x, y) 感測器像素座標，以畫面左上角為原點（依目前的畫面方向）。", "位置是 (x, y) 传感器像素坐标，以画面左上角为原点（按当前的画面方向）。")
    val repSpots get() = t("Spots", "測點分析", "测点分析")
    val repBoxes get() = t("Boxes", "面分析", "面分析")
    val repLine get() = t("Profile line A → B", "線分析 A → B", "线分析 A → B")
    val repPosition get() = t("Position", "位置", "位置")
    val repArea get() = t("Corners", "範圍（左上 – 右下）", "范围（左上 – 右下）")
    val repPixels get() = t("Pixels", "像素", "像素")
    val repAlong get() = t("Distance from A, px", "與 A 的距離（像素）", "与 A 的距离（像素）")
    val repLength get() = t("Length", "長度", "长度")
    val repTrendLine get() = t("Trend line", "趨勢線斜率", "趋势线斜率")
    val repDashed get() = t("Dashed: linear trend line.", "虛線：線性趨勢線。", "虚线：线性趋势线。")
    val repRelative get() = t("Relative statistics", "相對統計", "相对统计")
    val repVsMean get() = t("Δ picture average", "與畫面平均的差", "与画面平均的差")
    val repCooler get() = t("Cooler pixels", "比它冷的像素", "比它冷的像素")
    val repRelativeNote get() = t("Boxes and the line are compared by their averages.", "框和線以平均溫度比較。", "框和线以平均温度比较。")
    val repTrends get() = t("Trends over time", "時間趨勢", "时间趋势")
    val repNoTrend get() = t("No trend: a recording of at least 3 frames, or a camera running for a few seconds, is needed.", "沒有趨勢資料：需要至少 3 幀的錄影，或相機開啟幾秒以上。", "没有趋势数据：需要至少 3 帧的录像，或相机开启几秒以上。")
    val repWhole get() = t("Over the whole recording.", "取自整段錄影。", "取自整段录像。")
    val repSinceOpen get() = t("Since the camera was opened.", "從相機開啟到現在。", "从相机打开到现在。")
    val repMinutes get() = t("Time, min", "時間（分）", "时间（分）")
    val repSeconds get() = t("Time, s", "時間（秒）", "时间（秒）")
    val repStart get() = t("Start", "開始", "开始")
    val repEnd get() = t("End", "結束", "结束")
    val repChange get() = t("Change", "變化", "变化")
    val repTrendNote get() = t("R² tells how well the straight line fits: near 1 a steady trend, near 0 none.", "R² 表示直線符合的程度：接近 1 是穩定的趨勢，接近 0 代表沒有明顯趨勢。", "R² 表示直线符合的程度：接近 1 是稳定的趋势，接近 0 代表没有明显趋势。")
    fun repVs(name: String) = t("Δ $name", "與 $name 的差", "与 $name 的差")
    val mean get() = t("avg", "平均", "平均")
    val clearAll get() = t("Clear all", "全部清除", "全部清除")
    val charts get() = t("Charts (histogram, profile)", "圖表（直方圖、剖面）", "图表（直方图、剖面）")
    val histogram get() = t("Histogram", "直方圖", "直方图")
    val profile get() = t("Profile A → B", "剖面 A → B", "剖面 A → B")
    val noLine get() = t("draw a profile line", "先畫一條剖面線", "先画一条剖面线")
    val snapshot get() = t("Snapshot", "拍照", "拍照")
    val snapshotFolder get() = t("Snapshot folder…", "照片資料夾…", "照片文件夹…")
    val snapshotFolderTitle get() = t("Where to save snapshots", "照片存放的資料夾", "照片保存的文件夹")
    val exportFrame get() = t("Export frame CSV…", "匯出這一幀 CSV…", "导出这一帧 CSV…")
    val exportSeries get() = t("Export every frame's readouts (CSV)…", "匯出每一幀的讀數（CSV）…", "导出每一帧的读数（CSV）…")
    val exportVideoTitle get() = t("Video", "影片", "视频")
    val exportVideo get() = t("Export as MP4…", "匯出 MP4…", "导出 MP4…")
    val exportVideoHint get() = t("The whole recording, each picture as shown now: palette, Thermal SR, frame interpolation, marks and colour bar. No frame is left out, so it can take longer than playing it.",
        "整段錄影，每張畫面都和現在顯示的一樣：色盤、超分、補幀、標記和色條。每一幀都會算完，所以可能比播放還久。",
        "整段录像，每张画面都和现在显示的一样：色板、超分、补帧、标记和色条。每一帧都会算完，所以可能比播放还久。")
    val exportTitle get() = t("Save as CSV", "存成 CSV", "保存为 CSV")
    fun exporting(p: Float) = t("Exporting… %d %%", "匯出中… %d %%", "导出中… %d %%").format((p * 100).toInt())

    // layout (top bar, side panel's pages), language, speed
    val tabDisplay get() = t("Display", "顯示", "显示")
    val tabMeasure get() = t("Measure", "量測", "测量")
    val tabQuality get() = t("Quality", "畫質", "画质")
    val tabSettings get() = t("Settings", "設定", "设置")
    val panelShow get() = t("Show the side panel", "展開側欄", "展开侧栏")
    val panelHide get() = t("Hide the side panel", "收起側欄", "收起侧栏")
    val languageTitle get() = t("Language", "語言", "语言")
    val tempUnitTitle get() = t("Temperature unit", "溫度單位", "温度单位")
    val folders get() = t("Where files are saved", "檔案存放位置", "文件保存位置")
    val change get() = t("Change…", "變更…", "更改…")
    val info get() = t("About what is shown", "目前內容", "当前内容")
    val keepAspect get() = t("Keep the picture's proportions", "保持畫面比例", "保持画面比例")
    val keepAspectHint get() = t("off: stretched to fill the window", "關閉時拉伸填滿視窗", "关闭时拉伸填满窗口")
    val processing get() = t("Image processing", "影像處理", "图像处理")
    val srQuality get() = t("Model", "模型", "模型")
    val srAutoModel get() = t("Automatic — the sharpest that keeps up", "自動 — 跟得上的最清晰模型", "自动 — 跟得上的最清晰模型")
    fun srAutoNow(model: String) = t("Automatic: $model", "自動：$model", "自动：$model")
    val srDevice get() = t("Runs on", "運算裝置", "运算设备")
    val srTiming get() = t("timing Thermal SR on this computer (once)…", "正在量這台電腦的超分速度（只量一次）…",
                           "正在测这台电脑的超分速度（只测一次）…")
    fun accelSetup(w: Int, h: Int) = when {
        NativeFiles.windows -> t("Set up the NPU / RTX engine for $w×$h", "設定 NPU／RTX 加速（$w×$h）", "设置 NPU／RTX 加速（$w×$h）")
        Cuda.installed() -> t("Set up NVIDIA CUDA for $w×$h", "設定 NVIDIA CUDA（$w×$h）", "设置 NVIDIA CUDA（$w×$h）")
        else -> t("Download NVIDIA CUDA (1.2 GB)", "下載 NVIDIA CUDA（1.2 GB）", "下载 NVIDIA CUDA（1.2 GB）")
    }
    val accelHint get() = if (NativeFiles.windows)
        t("AMD Ryzen AI 300 and later, NVIDIA RTX 30 and later; Windows 11 24H2. Downloads the maker's engine from Microsoft, then compiles the models, once: some minutes for NVIDIA, up to half an hour a model for AMD's NPU.",
          "適用 AMD Ryzen AI 300 以後、NVIDIA RTX 30 以後，Windows 11 24H2。會從微軟下載廠商的加速元件並編譯模型，只做一次；NVIDIA 約幾分鐘，AMD 的 NPU 每個模型可能要半小時。",
          "适用 AMD Ryzen AI 300 以后、NVIDIA RTX 30 以后，Windows 11 24H2。会从微软下载厂商的加速组件并编译模型，只做一次；NVIDIA 约几分钟，AMD 的 NPU 每个模型可能要半小时。")
    else t("NVIDIA GTX 16 / RTX 20 and later. Fetched once from PyPI, 1.7 GB on disk; NVIDIA's licence terms apply. The card already works through Vulkan without it; CUDA keeps its speed better at a camera's frame rate.",
           "適用 NVIDIA GTX 16／RTX 20 以後。從 PyPI 下載一次，佔 1.7 GB，適用 NVIDIA 的授權條款。不裝也能用 Vulkan 加速，CUDA 在相機的格率下速度較穩定。",
           "适用 NVIDIA GTX 16／RTX 20 以后。从 PyPI 下载一次，占 1.7 GB，适用 NVIDIA 的授权条款。不装也能用 Vulkan 加速，CUDA 在相机的帧率下速度更稳定。")
    val accelTitle get() = t("Maker's engine", "廠商加速引擎", "厂商加速引擎")
    val accelReady get() = t("ready", "已就緒", "已就绪")
    val accelAgain get() = t("Check again", "重新檢查", "重新检查")
    val accelMore get() = t("Add models or check again…", "加入模型或重新檢查…", "添加模型或重新检查…")
    val accelSlow get() = t("The first time, AMD's compiler can take 25 minutes or more for each model. You can go on using the app; keep the computer awake and plugged in. Each finished model is kept.",
        "第一次設定時，AMD 的編譯器每個模型可能要 25 分鐘以上。這段時間可以繼續使用 App，但電腦要接著電源、不要睡眠。每完成一個就會保留。",
        "第一次设置时，AMD 的编译器每个模型可能要 25 分钟以上。这段时间可以继续使用 App，但电脑要接着电源、不要睡眠。每完成一个就会保留。")
    fun accelHas(ms: Float) = t("already set up · %.0f ms", "已設定 · %.0f ms", "已设置 · %.0f ms").format(ms)
    fun accelStart(n: Int) = t(if (n == 1) "Set up 1 model" else "Set up $n models", "設定 $n 個模型", "设置 $n 个模型")
    fun accelMinutes(n: Int) = if (n < 1) "" else t(" ($n min)", "（已 $n 分鐘）", "（已 $n 分钟）")
    fun accelLost(models: List<String>) = t("Not usable there: ", "無法在上面使用：", "无法在上面使用：") + models.joinToString(t(", ", "、", "、"), transform = ::srModelName)
    fun accelOtherModel(model: String) = t("${srModelName(model)} is not set up there yet: the automatic device runs it", "「${srModelName(model)}」還沒有在上面設定，目前用自動選的裝置執行", "“${srModelName(model)}”还没有在上面设置，目前用自动选的设备运行")
    val flatSetup get() = t("Run the calibration…", "執行校正…", "执行校正…")
    fun srBehind(ms: Float, fps: Float) = t("%.0f ms a frame does not keep up with %.0f fps: choose a lighter model or another device",
        "每格 %.0f ms，跟不上 %.0f fps：可改用較輕的模型或其他裝置", "每帧 %.0f ms，跟不上 %.0f fps：可改用较轻的模型或其他设备").format(ms, fps)
    val cancel get() = t("Cancel", "取消", "取消")
    val accelStop get() = t("Stop", "停止", "停止")
    fun accelStep(s: WinMl.Setup.State) = when (s.step) {
        "download" -> if (s.of > 0) t("${s.label}: ${s.n} of ${s.of} MB…", "${s.label}：已下載 ${s.n}／${s.of} MB…", "${s.label}：已下载 ${s.n}／${s.of} MB…")
            else t("downloading the engine for ${s.label}…", "正在下載 ${s.label} 的加速元件…", "正在下载 ${s.label} 的加速组件…")
        "model" -> t("${s.label}: compiling and checking model ${s.n} of ${s.of}, ${srModelName(s.model)}…", "${s.label}：正在編譯並檢查模型 ${s.n}／${s.of}：${srModelName(s.model)}…", "${s.label}：正在编译并检查模型 ${s.n}／${s.of}：${srModelName(s.model)}…")
        else -> t("looking for an NPU / RTX engine…", "正在尋找 NPU／RTX 加速元件…", "正在寻找 NPU／RTX 加速组件…")
    }
    fun accelEnd(s: WinMl.Setup.State): String? = when {
        s.device != null -> {
            val ms = "%.0f / %.0f ms".format(s.ms, s.otherMs)
            if (s.ms < s.otherMs) t("${s.label} is ready ($ms against the fastest other device); Automatic uses it where it is faster", "${s.label} 已可使用（$ms，後者是其他裝置中最快的），「自動」會在它較快時採用", "${s.label} 已可使用（$ms，后者是其他设备中最快的），「自动」会在它更快时采用")
            else t("${s.label} works but is no faster here ($ms, against the automatic device)", "${s.label} 可以用，但在這台沒有比較快（$ms，後者是自動選的裝置）", "${s.label} 可以用，但在这台没有更快（$ms，后者是自动选的设备）")
        }
        s.why == null -> null
        s.why == "none" -> t("Windows has no NPU / RTX engine for this computer", "Windows 沒有適合這台電腦的 NPU／RTX 加速元件", "Windows 没有适合这台电脑的 NPU／RTX 加速组件")
        s.why == "crash" -> t("${s.label}: the driver crashed during the check, so it is not used", "${s.label}：檢查時驅動程式當掉，所以不使用", "${s.label}：检查时驱动程序崩溃，所以不使用")
        else -> t("not usable: ${s.why}", "無法使用：${s.why}", "无法使用：${s.why}")
    }
    fun accelOtherSize(w: Int, h: Int) = t("not set up for $w×$h yet: the automatic device runs", "還沒有為 $w×$h 設定，目前用自動選的裝置", "还没有为 $w×$h 设置，目前用自动选的设备")
    fun srModelName(name: String) = when (name) {
        "full" -> t("Max — sharpest", "極致 — 最清晰", "极致 — 最清晰")
        "light" -> t("Full", "完整", "完整")
        "medium" -> t("Medium", "中量", "中量")
        "lite" -> t("Lite — fastest", "輕量 — 最快", "轻量 — 最快")
        else -> name
    }
    fun srTimes(ms: String) = t("this computer: $ms", "這台電腦：$ms", "这台电脑：$ms")
    fun cameraFps(f: Float) = t("camera %.1f fps", "相機 %.1f fps", "相机 %.1f fps").format(f)
    fun displayFps(f: Float) = t("shown %.0f fps", "顯示 %.0f fps", "显示 %.0f fps").format(f)
    fun interpOn(ms: Float) = t("×2 · %.1f ms per in-between picture", "×2 · 每張中間幀 %.1f ms", "×2 · 每张中间帧 %.1f ms").format(ms)
    val srShort get() = t("AI SR", "AI 超分", "AI 超分")
    val interpShort get() = t("Interpolate ×2", "補幀 ×2", "补帧 ×2")
    val noCameras get() = t("Find cameras to list them here", "按「尋找熱像儀」列出接上的熱像儀", "按「寻找热像仪」列出接上的热像仪")
    val manual get() = t("Manual", "手動", "手动")
    val recent get() = t("Opened recently", "最近開啟", "最近打开")
    val startHint get() = t("Open a temperature recording (.mgt) or drop it here, or connect a thermal camera.",
                            "開啟溫度錄影（.mgt），或直接拖進視窗，也可以接上熱像儀。", "打开温度录像（.mgt），或直接拖进窗口，也可以接上热像仪。")
    val scanning get() = t("looking for cameras…", "正在尋找熱像儀…", "正在寻找热像仪…")
    val dropOnlyMgt get() = t("Only .mgt temperature recordings can be opened.", "只能開啟 .mgt 溫度錄影。", "只能打开 .mgt 温度录像。")
    val fullscreen get() = t("Full screen (Esc leaves it)", "全螢幕（按 Esc 離開）", "全屏（按 Esc 退出）")
    val zoomHint get() = t("Wheel: zoom · right-drag: move · click here: whole picture", "滾輪縮放 · 右鍵拖曳移動 · 按這裡看整張", "滚轮缩放 · 右键拖动 · 点这里看整张")
    val prevFrame get() = t("Previous frame", "上一幀", "上一帧")
    val nextFrame get() = t("Next frame", "下一幀", "下一帧")
    val playPause get() = t("Play / pause", "播放／暫停", "播放／暂停")
    val spaceKey get() = t("Space", "空白鍵", "空格键")
    val srOff get() = t("AI SR off", "AI 超分已關閉", "AI 超分已关闭")
    val srOffHint get() = t("AI SR is off: switch it on in the toolbar.", "AI 超分已關閉，可在上方工具列開啟。", "AI 超分已关闭，可在上方工具栏打开。")
    val readoutsNone get() = t("—", "—", "—")

    fun paletteName(id: String) = when (id) {
        "inferno" -> t("inferno", "熔岩", "熔岩")
        "ironbow" -> t("ironbow", "鐵紅", "铁红")
        "jet" -> t("jet", "藍紅", "蓝红")
        "gray" -> t("white hot", "白熱", "白热")
        "black_hot" -> t("black hot", "黑熱", "黑热")
        "hot" -> t("hot", "熱金屬", "热金属")
        "viridis" -> t("viridis", "翠綠", "翠绿")
        "rainbow" -> t("rainbow", "彩虹", "彩虹")
        "nipy_spectral" -> t("spectral", "光譜", "光谱")
        else -> id
    }
}
