package com.magnity.viewer.usb

import com.energy.iruvc.utils.CommonParams
import com.energy.iruvc.utils.CommonUtils
import com.energy.iruvc.utils.DeviceType

/**
 * An InfiRay module's part number (IRCMD `DEV_INFO_GET_PN`), decoded by the IRUVC SDK's own
 * parser ([CommonUtils.getPNInfo]) and put into English.
 *
 * The parser answers with fixed Chinese (simplified) labels from the SDK's `CommonUtils` —
 * all 15 of them are in [EN] (found with `javap -v` on IRUVC SDK 1.4.2). A label can lead a
 * value: "焦距3.2mm" is focal length 3.2 mm.
 *
 * A Topdon TC001 (0x0BDA:0x5830) answers "P2STDMD25603211XSWRXX_1170100160", firmware
 * "P2_V3.03": P2STDMD · 256×192 · 焦距3.2mm · GAIN_MODE_HIGH_LOW · 工业测温 — InfiRay's P2
 * module; nothing in it names Topdon.
 */
object InfiRayPn {
    /** The SDK's labels → English. */
    val EN: Map<String, String> = linkedMapOf(
        "WN系列" to "WN series",
        "TB系列" to "TB series",
        "TC系列" to "TC series",
        "GL系列" to "GL series",
        "焦距" to "focal length ",
        "工业测温" to "industrial temperature measurement",
        "生物测温" to "body temperature measurement",
        "粗略测温" to "rough temperature measurement",
        "无测温" to "no temperature measurement",
        "单成像" to "imaging only",
        "定焦" to "fixed focus",
        "手调" to "manual focus",
        "电调" to "motorised focus",
        "该焦距、f数、调焦模式的第一款镜头" to "first lens of this focal length, f-number and focus mode",
        "第二款镜头" to "second lens",
    )

    /** Longest label first: "该焦距、…" holds "焦距". */
    private val byLength = EN.entries.sortedByDescending { it.key.length }

    fun translate(s: String?): String? {
        if (s.isNullOrBlank() || s == "null") return null
        var t: String = s
        for ((zh, en) in byLength) t = t.replace(zh, en)
        return t.trim()
    }

    fun gain(g: CommonParams.GainMode?): String? = when (g) {
        CommonParams.GainMode.GAIN_MODE_LOW -> "low gain"
        CommonParams.GainMode.GAIN_MODE_HIGH -> "high gain"
        CommonParams.GainMode.GAIN_MODE_HIGH_LOW -> "high/low gain"
        null -> null
    }

    /** The parser's lens field when it parsed: "焦距" + a number + "mm". */
    private val LENS = Regex("焦距[0-9.]+mm")

    /** "P2STDMD · 256×192 · focal length 3.2mm · high/low gain · industrial temperature
     *  measurement", or null when [pn] is not in the layout the parser knows. The SDK's
     *  parser never throws on a bad PN: it logs its NumberFormatException and hands back
     *  what it got so far ("TC1B192 · 焦距11Xmm" for a part number of another layout), so a
     *  decode only counts with a resolution and a numeric focal length. */
    fun describe(pn: String, type: DeviceType = DeviceType.P2): String? = try {
        CommonUtils.getPNInfo(type, pn)?.takeIf { p ->
            !p.resolution.isNullOrBlank() && p.resolution != "null" &&
                p.cameraLens?.let { LENS.matches(it) } == true
        }?.let { p ->
            listOfNotNull(
                p.productName?.takeIf { it.isNotBlank() && it != "null" },
                p.resolution?.takeIf { it.isNotBlank() && it != "null" }?.replace('*', '×'),
                translate(p.cameraLens),
                gain(p.gainMode),
                translate(p.measurement),
                translate(p.focusType),
            ).joinToString(" · ").ifEmpty { null }
        }
    } catch (e: Throwable) {
        null
    }
}
