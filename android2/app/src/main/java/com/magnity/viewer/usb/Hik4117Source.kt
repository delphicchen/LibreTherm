package com.magnity.viewer.usb

import android.content.Context
import android.content.SharedPreferences
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hikvision TB-4117-3/S (160×120 VOx) on its USB "HCUSB" UVC firmware — **diagnostic
 * build** (PLAN_HIK4117.md, step 1).
 *
 * No vendor SDK: plain [UsbDeviceConnection], after the protocol notes of
 * github.com/vilicvane/hik-tb4117 (`docs/hcusb-uvc-protocol.md`, reverse-engineered from
 * the vendor's `libHCUSBSDK.so` and checked on a unit):
 *  - video: one bulk endpoint, 240×320 MJPEG with the module's own palette and OSD,
 *    whatever format the probe asks for;
 *  - commands: UVC extension unit 10 on the control interface. Selector 5 picks
 *    (group, sub), the group's selector (1 system · 2 image · 3 thermal) carries the data.
 *    The channel stays locked until the version probe (selector 4 = "2.0") has run after
 *    each attach, and only answers while video streams;
 *  - temperature: command 2046 (group 3 sub 9, a two-phase "DoubleGet") returns a JPEG and
 *    a 120×160 f32 °C matrix, read back in ≤512-byte control transfers — ~1–2 s a frame.
 *
 * So this source streams the video only to count and classify what arrives, and loops
 * 2046 for the temperature frames the viewer shows. [runStreamTest] is the experiment the
 * build exists for: switch the thermal stream parameter (2038/2039, byVideoCodingType)
 * and each advertised UVC format, and record what the bulk stream turns into — a
 * per-frame temperature stream there would make the 4117 a live camera like the others.
 *
 * The vendor's HCUSBSDK V2.4.0.3 (Android) adds, from its `HCUsbSDK.h` and manual: coding
 * types 1–11, the "FRMI" header such a stream starts with, and — from the command table in
 * its `libHCUSBSDK.so` — 2025 manual correct (FFC, group 2 sub 4) and 2031 basic parameter
 * (emissivity, group 3 sub 1). The SDK itself is not used.
 *
 * Not every 4117 answers "2.0" to the version probe (issue #4: all zeros, yet the vendor
 * app works). The SDK then switches to an older protocol, ProtocolStrategyUvc10, decoded
 * from its disassembly: [legacyGet] / [legacyDoubleGet]. Reads and 2046 only; writes
 * (compensation, ε, FFC, 2039) wait until a report shows the reads work. 2.9-alpha2's
 * reads came back as an echo of the command. In 2.9-alpha4 the SDK's byte order
 * {group, 0, sub, channel} got the real 2011 answer ("V5.5.4 build 200822"), but after
 * its "read twice" and alpha2-order tries every answer was zeros — those two are gone;
 * an all-zero answer now re-sends sel3 {00 05} and asks once more ([legacyResync]), and
 * 2046 alternates two request payloads until one works ([LEGACY_2046]). 2.9-alpha7's
 * report: every read answers, and the 2046 length head is big-endian (00 01 45 c6 =
 * 83398 B, a 76800-byte matrix plus a JPEG) — it was read little-endian and refused.
 *
 * 2046 is ~1 frame/s at best. So the stream test now runs by itself on connect, and every
 * "FRMI" frame that carries a 120×160 matrix (f32, or u16 ÷ dwTmScale) is used as a
 * temperature frame ([frmiTemps]). The fastest coding/format it finds is kept live
 * ([goLive]) and remembered: the next connect starts in it straight away ([resumeLive]),
 * and runs the test again if it gives nothing. The stream parameter is restored on [stop].
 *
 * Without temperatures (channel locked, or 2046 keeps failing) the module's own MJPEG is
 * handed to the viewer as [videoFrame], so there is a picture, without readouts.
 *
 * Writes to the module: body-temperature compensation (2044/2045, which lifts skin by
 * ~3 °C) is off while connected and emissivity is the viewer's; both are restored on
 * [stop]. The stream test restores the stream parameter, and keeps the original in prefs
 * until it is back, so a crash mid-test is undone on the next connect.
 *
 * 2BDF:0102 (夜猫 JS-P20 "UVC HiKCamera", Topdon TC001 Mini — issues #77, #75): another Hikvision
 * module, 256×192. The HTI HT-203U has the same id and "2.0" commands; its stream and the order
 * that works (start the video, then coding 8) come from github.com/Krastanov/ht-203u-linux (CC0),
 * see [calibratedTemps]. Runs on a JS-P20 since 2.22. A HIKMICRO Mini2 V2 (#111) has the same id but
 * only sends raw values: [HikRawScale]. For the 0102 ([is0102]) only the stream coding and
 * the measuring range ([setGain], issue #101) are written, and put back on [stop]: no
 * compensation, no ε, no automatic stream test.
 */
class Hik4117Source(val device: UsbDevice) : ThermalSource {

    companion object {
        private const val TAG = "Hik4117Source"
        const val VID = 0x2BDF
        const val PID = 0x0101
        /** The 256×192 module, see the class comment. */
        const val PID_0102 = 0x0102
        /** The 2046 matrix: portrait, like the module's 240×320 video. */
        const val W = 120
        const val H = 160

        private const val XU_UNIT = 10
        /** The measuring range in the basic thermometry parameter (2030 / 2031): the offset from
         *  Krastanov's notes (CC0). Which codes a camera takes: [parseRanges]. */
        private const val RANGE_AT = 6
        /** byTemperatureRangeAutoChangedEnabled in the same message, its last byte (HCUSBSDK's packing). */
        private const val AUTO_RANGE_AT = 0x44
        private const val TIMEOUT_MS = 1000
        private const val SET_CUR = 0x01
        private const val GET_CUR = 0x81
        private const val GET_LEN = 0x85
        private const val REQ_OUT = 0x21        // class request to an interface
        private const val REQ_IN = 0xA1
        private const val VS_PROBE = 0x0100
        private const val VS_COMMIT = 0x0200
        /** Control reads above 512 bytes stall the pipe on this firmware. */
        private const val CHUNK = 512
        private const val MAX_DOUBLE_GET = 2 shl 20
        private const val DEFAULT_INTERVAL = 333_333   // 30 fps in 100 ns units

        /** Stream test: byVideoCodingType values in the order tried, and the time each format
         *  gets. HCUsbSDK.h: 1 raw · 2 full-screen temperature · 3 real-time raw · 4 heat map ·
         *  5 thermal live · 6 YUV · 7 PS MJPEG · 8 temperature + YUV · 9 YUV + raw ·
         *  10 YUV without header · 11 header + YUV + raw. Only 2 and 4 have carried
         *  temperatures on the "2.0" units reported (12-12: coding 2 + H264 at 26 frames/s):
         *  they go first, the rest only when neither gives any. */
        private val PREFERRED_CODINGS = listOf(2, 4)
        private val OTHER_CODINGS = (1..11).filter { it !in PREFERRED_CODINGS }
        private const val SETTLE_MS = 400L
        private const val MEASURE_MS = 1500L
        /** After a coding change the camera may send nothing for a while (2–4 s, once ~30 s
         *  in the 12-12 reports): its first format waits up to this long for frames before
         *  it is measured — the next ones up to [PICK_FRAMES_MS]. */
        private const val CODING_FRAMES_MS = 8_000L
        private const val PICK_FRAMES_MS = 2_500L
        /** Temperature frames per second that end the test at once (the camera runs at 25). */
        private const val GOOD_TPS = 20f

        /** The stream header's magic, "FRMI": HCUsbSDK.h writes it 0x70827773 (the letters'
         *  decimal ASCII), so both readings in both byte orders are looked for. */
        private val FRMI_MAGICS = listOf(
            byteArrayOf(0x46, 0x52, 0x4D, 0x49), byteArrayOf(0x49, 0x4D, 0x52, 0x46),
            byteArrayOf(0x73, 0x77, 0x82.toByte(), 0x70), byteArrayOf(0x70, 0x82.toByte(), 0x77, 0x73),
        )
        /** sizeof(USB_THERMAL_STREAM_TEMP_S); the heat-map header (…_TEMP_HOT) is longer. */
        private const val FRMI_TEMP_HEAD = 132

        /**
         * The temperature matrix of a FRMI frame at [k], as [W]×[H] milli-°C (120×160), or null when it
         * has none. STREAM_RT_DATA_INFO_S gives w×h ([W]×[H], or [H]×[W] — turned clockwise to
         * portrait); STREAM_FS_SUPPLE_INFO_TEMP mode 0 = f32 °C, 1 = u16 ÷ dwTmScale + dwTmOffset
         * (read as kelvin when it averages above 150). Null too if over 1 % is not °C-like.
         * Pure (no device state), so the desktop tests can feed it synthetic frames.
         */
        internal fun frmiTemps(b: ByteArray, n: Int, k: Int, W: Int = this.W, H: Int = this.H): IntArray? {
            if (k < 0 || k + 16 > n) return null
            val head = le32(b, k + 4)
            val rt = k + if (head > FRMI_TEMP_HEAD) 20 else 16
            if (head < 16 || rt + 64 > n) return null
            val w = le32(b, rt + 28); val h = le32(b, rt + 32)
            if (!((w == W && h == H) || (w == H && h == W))) return null
            val mode = le32(b, rt + 48)
            val scale = le32(b, rt + 52).coerceAtLeast(1).toFloat(); val off = le32(b, rt + 56)
            val px = W * H
            val bytes = px * (if (mode == 1) 2 else 4)
            // dwLen = matrix + 4 (SDK); on hardware the 4 bytes come first — read from k + head
            // they made the matrix one pixel late: 0.0 °C as MIN, a seam along one edge
            val d = k + head + if (le32(b, k + 12) == bytes + 4) 4 else 0
            if (d + bytes > n) return null
            val bb = ByteBuffer.wrap(b, 0, n).order(ByteOrder.LITTLE_ENDIAN)
            val c = FloatArray(px) {
                if (mode == 1) (bb.getShort(d + it * 2).toInt() and 0xffff) / scale + off
                else bb.getFloat(d + it * 4)
            }
            if (mode == 1 && c.average() > 150) for (i in c.indices) c[i] -= 273.15f
            if (c.count { !it.isFinite() || it < -60f || it > 1000f } * 100 > px) return null
            // newer firmware: a few pixels (the first one at least) arrive as exactly 0 —
            // MIN pinned at 0.0 °C in the top-left corner. Take the next real pixel instead.
            if (mode != 1) {
                val holes = c.count { it == 0f }
                if (holes in 1..px / 100) {
                    val good = c.indexOfFirst { it != 0f && it.isFinite() }
                    var last = if (good >= 0) c[good] else 0f
                    for (i in c.indices) if (c[i] == 0f) c[i] = last else last = c[i]
                }
            }
            return IntArray(px) { i ->
                val x = i % W; val y = i / W
                val f = if (w == W) c[i] else c[(W - 1 - x) * H + y]
                if (f.isFinite()) (f.coerceIn(-60f, 1000f) * 1000f).roundToInt() else 0
            }
        }

        private const val CALIB_MAGIC = 0x70827773
        /** Bytes of each frame kept for the report: the header's fields up to the picture's size. */
        private const val FRAME_HEAD = 136
        private const val CODING_CALIB = 8
        private const val CODING_RAW = 9
        private const val TEMP_ONLY_HEAD = FRMI_TEMP_HEAD + 4
        private const val HEAD_END = 0xAABBCCDD.toInt()

        /** Whole size of the 0102's coding 8 frame whose first [n] bytes are in [b]: head, u16
         *  matrix, YUY2 picture. 0 if it is not one. Longer than what the UVC probe announces. */
        internal fun calibratedSize(b: ByteArray, n: Int, px: Int): Int {
            if (n < 8 || le32(b, 0) != CALIB_MAGIC) return 0
            val head = le32(b, 4)
            return if (head in 72..65536) head + 4 + px * 4 else 0
        }

        /** [calibratedSize]'s layout with an NV12 picture (12 bits a pixel) instead of YUY2. */
        internal fun isNv12Frame(b: ByteArray, n: Int, px: Int): Boolean =
            n >= 96 && calibratedSize(b, n, px).let { it > 0 && n == it - px / 2 }

        /** Whole size of a frame with the temperatures alone: a 132 + 4 byte head, then the u16 matrix.
         *  0 if [b] does not start one. A TC001 (same USB id) sends it once the video size that just
         *  holds it is committed (YUY2 4x12305), with no command (SimpleCarrot42/tc001-nixos, MIT). */
        internal fun tempOnlySize(b: ByteArray, n: Int, px: Int): Int =
            if (n >= 8 && le32(b, 0) == CALIB_MAGIC && le32(b, 4) == FRMI_TEMP_HEAD) TEMP_ONLY_HEAD + px * 2 else 0

        /** Is [w]×[h] YUY2 the video size that holds [tempOnlySize]'s frame and nothing else? */
        internal fun isTempOnlyVideo(w: Int, h: Int, px: Int): Boolean = w * h * 2 == TEMP_ONLY_HEAD + px * 2

        /** [tempOnlySize]'s frame as [W]×[H] (portrait) milli-°C, or null. It must name itself
         *  temperatures (the type is at 16 here), with its size at 44 and the head's end mark. */
        internal fun tempOnlyTemps(b: ByteArray, n: Int, W: Int, H: Int): IntArray? {
            val size = tempOnlySize(b, n, W * H)
            if (size == 0 || n < size || le32(b, 16) != RT_TEMPS || le32(b, 44) != H || le32(b, 48) != W ||
                le32(b, FRMI_TEMP_HEAD) != HEAD_END) return null
            return codedTemps(b, TEMP_ONLY_HEAD, W, H)
        }

        /** The [W]×[H] matrix at [d], sent landscape as u16 (°C + 50) × 64, turned clockwise. */
        private fun codedTemps(b: ByteArray, d: Int, W: Int, H: Int) = IntArray(W * H) { i ->
            val o = d + ((W - 1 - i % W) * H + i / W) * 2
            val v = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
            (v * 1000f / 64f).roundToInt() - 50_000
        }

        /** dwRTDataType: 1 = raw sensor values, 2 = temperatures, 3 = YUV (HCUsbSDK.h). */
        internal fun rtType(b: ByteArray): Int = le32(b, 20)
        private const val RT_RAW = 1
        private const val RT_TEMPS = 2

        /**
         * The 0102's coding 8 frame as [W]×[H] (portrait) milli-°C, or null: u32 magic, u32 head
         * length less 4, w and h at 64, then w×h u16, °C = v / 64 − 50. The camera sends it
         * landscape: turned clockwise as [frmiTemps] does.
         *
         * [nv12]: also take the shorter frame of a HIKMICRO Mini2 V2 (#111), whose picture is NV12.
         * Off unless the camera is known to send temperatures: coding 9 ("YUV + raw data") has the
         * same size, with raw sensor values where the temperatures are.
         */
        internal fun calibratedTemps(b: ByteArray, n: Int, W: Int, H: Int, nv12: Boolean = false): IntArray? {
            val px = W * H
            val size = calibratedSize(b, n, px)
            if (size == 0) return null
            fun sized(at: Int) = le32(b, at) == H && le32(b, at + 4) == W
            if (n < size) {
                if (!nv12 || !isNv12Frame(b, n, px) || rtType(b) == RT_RAW || !(sized(64) || sized(88))) return null
            } else if (!sized(64)) return null
            return codedTemps(b, le32(b, 4) + 4, W, H)
        }

        // selector 6's codes (HCUSBSDK's developer guide, appendix D)
        private const val ERR_BUSY = 1
        private const val ERR_LIMIT = 4         // a parameter the camera does not take
        private const val ERR_PROTOCOL = 11     // "protocol exception": 2031 refused, the range stays
        /** How long 2031's own answer is awaited; a JS-P20 says "busy" for over 2 s although 2030
         *  already names the new range (#108), so after this 2030 is asked. */
        private const val SET_WAIT_MS = 500L
        /** How long the range in use is asked for after each 2031, the last time longest. */
        private val RANGE_LOOK_MS = longArrayOf(2700, 1200, 3000)
        private const val RANGE_LOOK_EVERY_MS = 300L
        /** No 2031 this soon after the last one: of 33 switches on a JS-P20 the 5 it refused with
         *  [ERR_PROTOCOL] came 4.1…7.8 s after the one before, and all with 11 s or more between
         *  them worked (#109). */
        internal const val RANGE_GAP_MS = 12_000L
        /** After a refusal it took the next one 5.7 s later at the soonest (#109). */
        private const val RANGE_QUIET_MS = 6000L
        /** At most this long for "busy" to end before the next 2031. */
        private const val RANGE_BUSY_MS = 3000L
        private const val KEY_RANGE_LOG = "range_log"
        private const val RANGE_LOG_LINES = 20

        /** [switchRange]'s end: the last answer to 2031, the range the camera then named (−1 =
         *  it could not be read) and how often 2031 was sent. */
        internal data class Switched(val err: Int, val now: Int, val sends: Int)

        /**
         * One range change: [send] 2031 and take the camera's own word ([read], 2030; null = no
         * answer) for the result. Its error code is not enough: on a JS-P20 the range in use
         * changed while the switch was reported as failed (#107). It is sent again only after
         * the camera has kept the other range all the time it was asked; after [ERR_PROTOCOL],
         * whichever send that answered (#109: the second), only once, [quietMs] later, with
         * nothing asked in between.
         */
        internal fun switchRange(code: Int, send: () -> Int, read: () -> Int?,
                                 lookMs: LongArray = RANGE_LOOK_MS, quietMs: Long = RANGE_QUIET_MS, clock: () -> Long = System::currentTimeMillis,
                                 sleep: (Long) -> Unit = Thread::sleep): Switched {
            var err = -1
            var now = -1
            var refused = false
            for ((i, ms) in lookMs.withIndex()) {
                err = send()
                val until = clock() + ms
                while (true) {
                    now = read() ?: -1
                    if (now == code) return Switched(err, now, i + 1)
                    if (err == ERR_LIMIT && now != -1) return Switched(err, now, i + 1)
                    if (clock() >= until) break
                    sleep(RANGE_LOOK_EVERY_MS)
                }
                if (err == ERR_PROTOCOL) {
                    if (refused || i == lookMs.lastIndex) return Switched(err, now, i + 1)
                    refused = true
                    sleep(quietMs)
                }
            }
            return Switched(err, now, lookMs.size)
        }

        /** The kept range lines with [line] added, the oldest dropped. */
        internal fun keepLine(log: String, line: String): String =
            (log.lines().filter { it.isNotEmpty() } + line.replace('\n', ' ')).takeLast(RANGE_LOG_LINES).joinToString("\n")

        /** One measuring range the camera lists: the code 2031 takes, and its °C. */
        internal data class TempRange(val id: Int, val lowC: Int, val highC: Int)

        /** 2077's dwTemperatureRange bits, °C low to high (HCUsbSDK.h). */
        private val RANGE_BITS = mapOf(0 to (-20 to 150), 1 to (0 to 550), 2 to (0 to 650), 6 to (-20 to 650),
            9 to (-20 to 120), 10 to (100 to 550), 12 to (20 to 350), 14 to (0 to 400), 16 to (100 to 400),
            17 to (100 to 350), 18 to (-40 to 150), 19 to (100 to 650), 22 to (-20 to 200), 23 to (0 to 800))

        /**
         * The ranges in the answer to 2077 (group 8 sub 0x31, only read), laid out as HCUSBSDK
         * decodes USB_THERMOMETRY_BASIC_PARAM_CAPABILITIES: how many at 0x5d, then from 0x5e up to
         * ten of {code u8, upper i32, lower i32} in °C; 0xb8 = 1 when the range cannot be changed.
         * Empty when it cannot, or when anything listed makes no sense: never guess a code (#103).
         *
         * Older firmware (夜猫 JS, #105) sends 112 bytes, before that list: then only the bits at 0
         * say which ranges there are. Their codes start at 2: that camera is at 2 or 3 (3 = its hot
         * range by its own app, #106) and answers 1 with "out of limits" (4). A camera found at 1
         * ([now]) counts from 1.
         */
        internal fun parseRanges(b: ByteArray, now: Int = -1): List<TempRange> {
            if (b.size in 4..0xb8) return bitRanges(le32(b, 0), if (now == 1) 1 else 2)
            if (b.size <= 0xb8 || b[0xb8].toInt() == 1) return emptyList()
            val n = b[0x5d].toInt() and 0xff
            if (n !in 1..10) return emptyList()
            val all = List(n) { i ->
                val o = 0x5e + 9 * i
                TempRange(b[o].toInt() and 0xff, highC = le32(b, o + 1), lowC = le32(b, o + 5))
            }
            val sane = all.all { it.id in 1..32 && it.lowC in -100..400 && it.highC in it.lowC + 10..3000 } &&
                all.distinctBy { it.id }.size == n
            return if (sane) all else emptyList()
        }

        private fun bitRanges(bits: Int, first: Int): List<TempRange> {
            val set = (0..31).filter { bits ushr it and 1 == 1 }
            if (set.size !in 1..5 || set.any { it !in RANGE_BITS }) return emptyList()
            return set.mapIndexed { i, bit -> RANGE_BITS.getValue(bit).let { (lo, hi) -> TempRange(first + i, lo, hi) } }
        }

        /** [all] checked against the range in use: [basic] (2030) names its code and its °C. When
         *  those are the °C of the other one of two, the codes run the other way round. */
        internal fun byCurrent(all: List<TempRange>, basic: ByteArray?): List<TempRange> {
            if (basic == null || basic.size < 0x3c || all.size != 2) return all
            val hi = le32(basic, 0x34) / 10 - 100
            val lo = le32(basic, 0x38) / 10 - 100
            val used = all.firstOrNull { it.lowC == lo && it.highC == hi } ?: return all
            return if (used.id == (basic[RANGE_AT].toInt() and 0xff)) all
                   else listOf(all[0].copy(id = all[1].id), all[1].copy(id = all[0].id))
        }

        /** The °C of the range in use as 2030 ([basic]) has them; null where the camera leaves them
         *  empty (a JS-P20: −100…−100) or they make no sense. */
        internal fun currentSpan(basic: ByteArray?): ClosedFloatingPointRange<Float>? {
            if (basic == null || basic.size < 0x3c) return null
            val hi = le32(basic, 0x34) / 10 - 100
            val lo = le32(basic, 0x38) / 10 - 100
            return if (lo in -60..400 && hi in lo + 50..3000) lo.toFloat()..hi.toFloat() else null
        }

        /** The ε in 2030's answer ([basic]); null when it makes no sense. */
        internal fun basicEmissivity(basic: ByteArray): Float? =
            if (basic.size < 20) null else le32(basic, 16).takeIf { it in 1..100 }?.let { it / 100f }

        /** The two for the gain switch: the lowest top is the high gain, the highest the low
         *  gain; null when there are not two different ones. */
        internal fun gainRanges(r: List<TempRange>): Pair<TempRange, TempRange>? {
            val hi = r.minByOrNull { it.highC } ?: return null
            val lo = r.maxByOrNull { it.highC } ?: return null
            return if (hi.highC < lo.highC) hi to lo else null
        }

        /** [text] of the device info without the module's serial number (reports are public):
         *  the long number at the end of a word goes, dates and versions stay. */
        internal fun maskSerial(text: String): String =
            text.replace(Regex("(?<=[A-Za-z])\\d{6,}(?![\\dA-Za-z])|(?<![\\dA-Za-z])\\d{9,}(?![\\dA-Za-z])"), "***")

        /** The basic parameter [b] as read, to be written back with only the range changed, and
         *  the camera's own switching between ranges ([AUTO_RANGE_AT]) set to [auto]: while that is
         *  on it may refuse a range (#103: error 4, not proven to be why). */
        internal fun withRange(b: ByteArray, code: Int, auto: Int = 0): ByteArray =
            b.copyOf().also {
                it[0] = 1; it[RANGE_AT] = code.toByte()
                if (it.size > AUTO_RANGE_AT) it[AUTO_RANGE_AT] = auto.toByte()
            }

        /** What 2030 says of the range in use: its code, its °C (sent as (°C + 100) × 10) and
         *  whether the camera switches by itself. */
        internal fun rangeState(b: ByteArray): String =
            "code ${b[RANGE_AT].toInt() and 0xff}" +
                (if (b.size >= 0x3c) " · %.1f…%.1f °C".format(java.util.Locale.US, le32(b, 0x38) / 10f - 100, le32(b, 0x34) / 10f - 100) else "") +
                (if (b.size > AUTO_RANGE_AT) " · switches by itself: ${b[AUTO_RANGE_AT]}" else "")

        private const val LEGACY_NO_WRITE = "legacy protocol: writes not decoded yet"

        /** Legacy reads: how the OUT command is framed and timed ([legacyProbe]). The
         *  SDK's builder writes {group, flags (0 = read, 0x88 = write), sub} and, for
         *  commands with a channel, the channel byte; alpha2 sent {group, sub, 0, 1}. */
        private class LegacyWay(val label: String, val sdkOrder: Boolean, val channel: Boolean,
                                val gapMs: Long, val twice: Boolean)
        // alpha4: "read twice" and alpha2's order were followed by zeros only — not retried
        private val LEGACY_WAYS = listOf(
            LegacyWay("SDK {g 0 s ch}", true, true, 0, false),
            LegacyWay("SDK {g 0 s}", true, false, 0, false),
        )
        /** Legacy 2046 OUT payloads: the command head alone, or {g 0 s} + the 13-byte
         *  request "2.0" firmware takes (channel 1, year) — which one the module wants is
         *  unknown; [capture2046] alternates until one gives a frame, then keeps it. */
        private val LEGACY_2046 = listOf("head only", "head + 2.0 request")
        /** Re-sync attempts written to the report (later ones only counted). */
        private const val RESYNC_REPORTED = 5
        /** 2046 failures before the module's own video stands in for temperatures. */
        private const val VIDEO_ONLY_AFTER = 3

        private const val PREFS = "hik4117"
        private const val PREFS_0102 = "hik0102"     // never the 4117's 2038 into this one
        private const val KEY_RESTORE_2038 = "restore_2038"
        /** "coding,fmt,frame,interval" of the stream that gave temperatures (coding 0: unchanged). */
        private const val KEY_LIVE = "live_stream"
        /** Its temperature frames per second when the test measured it (×10; absent before 2.17.5). */
        private const val KEY_LIVE_TPS = "live_tps10"
        /** 2038 as it was before that stream's coding was set: what [stop] puts back. */
        private const val KEY_LIVE_ORIG = "live_orig_2038"
        /** Right after the stream starts, 2.0 firmware answers GET_LEN 0 to every command for
         *  a few seconds (issue #4, 12-11 report): wait this long for 2038 to read. */
        private const val COMMANDS_WAIT_MS = 10_000L
        /** A kept stream must give its temperatures within this long after it is set. */
        private const val RESUME_WAIT_MS = 6_000L
        /** No stream temperature frame for this long: 2046 snapshots fill in until it is back. */
        private const val STALL_NS = 1_000_000_000L
        /** No stream temperature frame for this long: commit the stream again ([maybeRecover])… */
        private const val RECOVER_AFTER_NS = 2_000_000_000L
        /** …at most this often… */
        private const val RECOVER_EVERY_NS = 4_000_000_000L
        /** …and keep 2046 off the control pipe for this long after it. */
        private const val RECOVER_QUIET_NS = 1_500_000_000L
        /** Fast bulk failures in a row before the reader rests (an unplugged device). */
        private const val FAST_FAILS_REST = 20
        /** Bulk reads kept queued (issue #80): the camera always has somewhere to send. */
        private const val BULK_QUEUE = 4
        /** A rate shown in Debug reads 0 once its frames have stopped this long. */
        private const val RATE_STALE_NS = 1_500_000_000L
        /** Temperature frames per second a stream must give to replace 2046. */
        private const val LIVE_MIN_FPS = 2f

        fun isKnown(device: UsbDevice): Boolean =
            device.vendorId == VID && (device.productId == PID || device.productId == PID_0102)

        fun is0102(device: UsbDevice): Boolean = device.vendorId == VID && device.productId == PID_0102
    }

    /** 2BDF:0102: writes nothing but its stream coding. */
    private val readOnly = is0102(device)
    /** The video was committed again: the coding has to follow ([snapLoop]). */
    @Volatile private var codingAgain = false
    /** The short NV12 frames carry temperatures, see [checkNv12]. */
    @Volatile private var nv12Temps = false
    /** The camera only sends raw values: their conversion, see [startRaw]. */
    @Volatile private var rawScale: HikRawScale? = null
    override val kind = if (readOnly) "hik0102" else "hik4117"
    /** Unverified guess: a 3 mm lens on the 12 µm core is 250 px (fusion's start zoom). */
    override val focalPx = if (readOnly) 292f else 250f      // 0102: 3.5 mm
    override val width = if (readOnly) 192 else W
    override val height = if (readOnly) 256 else H
    /** Temperature frames are 2046 snapshots (~1/s): 0 keeps the SR speed guard off. */
    override val fps = 0
    /** Snapshots are slow and pause for the stream test — not a dead camera. */
    override val stallRecovery = false
    @Volatile override var frameCount = 0L; private set
    override val frameSignal = FrameSignal()

    private class UvcFrame(val index: Int, val w: Int, val h: Int, val interval: Int)
    private class UvcFormat(val index: Int, val kind: String) {
        val frames = mutableListOf<UvcFrame>()
    }
    /** One format/frame the stream test commits. */
    private class Pick(val fmt: Int, val frame: Int, val interval: Int, val label: String)
    /** A stream that gave temperatures: the coding type set for it (null: left as it was). */
    private class Live(val coding: Int?, val pick: Pick, val tps: Float)

    private var conn: UsbDeviceConnection? = null
    private var vcIf: UsbInterface? = null
    private var vsIf: UsbInterface? = null
    private var epIn: UsbEndpoint? = null
    private var prefs: SharedPreferences? = null
    private val formats = mutableListOf<UvcFormat>()
    private val xuUnits = mutableListOf<Int>()
    private var xuUnit = XU_UNIT
    /** Older firmware without the "2.0" version string: see [versionProbe], [legacyGet]. */
    @Volatile private var legacy = false
    @Volatile private var way = LEGACY_WAYS[0]
    /** Index into [LEGACY_2046]; fixed once a legacy 2046 succeeds. */
    @Volatile private var legacy2046 = 0
    @Volatile private var legacy2046Fixed = false
    @Volatile private var resyncs = 0
    /** No temperatures from this module: [videoSeq] / [videoFrame] stand in. */
    @Volatile private var tempsDead = false
    @Volatile private var lastJpeg: ByteArray? = null
    @Volatile private var jpegSeq = 0L
    /** Temperatures come from the bulk stream ([goLive]); 2046 rests. */
    @Volatile private var streamLive = false
    @Volatile private var liveLabel = ""
    /** 2038 as it was before [goLive], put back on [stop]. */
    private var liveOrig: ByteArray? = null
    /** The stream [goLive] switched to: a test that finds nothing goes back to it. */
    @Volatile private var liveNow: Live? = null
    /** Temperature frames taken from the stream ([frmiTemps]). */
    @Volatile private var streamTemps = 0L
    @Volatile private var streamFps = 0f
    private var tfStart = 0L
    private var tfFrames = 0

    private val running = AtomicBoolean(false)
    private val snapping = AtomicBoolean(false)
    @Volatile private var testing = false
    private var reader: Thread? = null
    private var snapper: Thread? = null
    /** Everything on endpoint 0: XU transactions must not interleave. */
    private val ep0 = ReentrantLock()
    private val tempLock = ReentrantLock()
    private var latestTemp: IntArray? = null
    private var compRestore: ByteArray? = null
    private var epsRestore: ByteArray? = null

    private val report = StringBuilder()

    // bulk stream, written by the reader thread
    @Volatile private var bufSize = 1 shl 16
    @Volatile private var maxFrame = 0
    @Volatile private var payloads = 0L
    @Volatile private var bytesIn = 0L
    @Volatile private var badHeaders = 0L
    @Volatile private var fullReads = 0L
    @Volatile private var bulkErrors = 0L
    @Volatile private var fastErrors = 0L          // failed within 5 ms
    @Volatile private var timeoutErrors = 0L       // the full 500 ms timeout
    /** The stream's last temperature frame (nanoTime), its gaps while live, and 2046 fill-ins. */
    @Volatile private var lastStreamNs = 0L
    @Volatile private var recovers = 0            // stream recommits after a stall
    @Volatile private var recoversBack = 0        // …after which the stream came back
    @Volatile private var recoverPending = false
    @Volatile private var lastRecoverNs = 0L
    @Volatile private var quietUntilNs = 0L        // 2046 holds off until then
    @Volatile private var stalls = 0
    @Volatile private var longestGapMs = 0L
    @Volatile private var fillIns = 0L
    @Volatile private var videoFrames = 0L
    @Volatile private var lastFrameLen = 0
    @Volatile private var lastFrameKind = "—"
    @Volatile private var lastFrameHead = ByteArray(0)
    @Volatile private var videoFps = 0f
    @Volatile private var lastVideoNs = 0L
    private var frame = ByteArray(1 shl 16)
    private var frameLen = 0
    private var frameFid = -1
    private var fpsFrames = 0
    private var fpsStart = 0L

    // 2046 snapshots
    @Volatile private var snapMs = 0f
    @Volatile private var snapErrors = 0L
    /** How the last 2046 matrix was laid out (legacy firmware says 160×120), for [diag]. */
    @Volatile private var matrixInfo = ""
    @Volatile private var snapError: String? = null
    @Volatile private var devEmissivity = "?"
    /** The 0102's own, as 2030 had it on connect: never written. */
    @Volatile override var ownEmissivity: Float? = null; private set
    private var speed = "?"

    /** What [open] / [start] / [runStreamTest] found, for the drawer and Copy report. */
    override fun report(): String = synchronized(report) { report.toString() } +
        (if (earlierRanges.isEmpty()) "" else "range switches before this connection:\n" +
            earlierRanges.lines().joinToString("") { "  $it\n" })

    /** The range lines of earlier connections: the report starts anew with each one, and a switch
     *  that failed is usually copied after plugging in again (#107). */
    @Volatile private var earlierRanges = ""

    /** [say], and kept for the reports of later connections. */
    private fun sayRange(line: String) {
        val t = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        say("$t $line")
        prefs?.let { p -> p.edit().putString(KEY_RANGE_LOG, keepLine(p.getString(KEY_RANGE_LOG, "") ?: "", "$t $line")).apply() }
    }

    private fun say(line: String) {
        Log.i(TAG, line)
        synchronized(report) { report.append(line).append('\n') }
    }

    override fun open(context: Context, onCaliProgress: (Int) -> Unit) {
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        check(usb.hasPermission(device)) { "no USB permission for ${ThermalSources.idText(device)}" }
        prefs = context.getSharedPreferences(if (readOnly) PREFS_0102 else PREFS, Context.MODE_PRIVATE)
        attach(usb.openDevice(device) ?: error("openDevice failed"))
    }

    /** [open] past the system services: take over [c] and find the UVC interfaces. */
    internal fun attach(c: UsbDeviceConnection) {
        synchronized(report) { report.setLength(0) }
        earlierRanges = if (readOnly) prefs?.getString(KEY_RANGE_LOG, "") ?: "" else ""
        formats.clear(); xuUnits.clear(); vcIf = null; vsIf = null; epIn = null
        payloads = 0; bytesIn = 0; badHeaders = 0; fullReads = 0; bulkErrors = 0
        videoFrames = 0; lastFrameLen = 0; lastFrameKind = "—"; videoFps = 0f; lastVideoNs = 0L
        frameCount = 0; snapErrors = 0; snapError = null; snapMs = 0f
        tempsDead = false; lastJpeg = null; jpegSeq = 0; way = LEGACY_WAYS[0]
        legacy2046 = 0; legacy2046Fixed = false; resyncs = 0
        nv12Temps = false; rawScale = null; fixedSpan = null; ownEmissivity = null
        rangeNow = -1; rangeAtConnect = -1; autoAtConnect = 0; rangeWritten = false; basicAtConnect = null; ranges = null
        streamLive = false; liveLabel = ""; liveOrig = null; liveNow = null; streamTemps = 0; streamFps = 0f
        fastErrors = 0; timeoutErrors = 0; lastStreamNs = 0; stalls = 0; longestGapMs = 0; fillIns = 0
        recovers = 0; recoversBack = 0; recoverPending = false; lastRecoverNs = 0; quietUntilNs = 0

        say("HIK ${if (readOnly) "0102" else "4117"} diagnostic · ${ThermalSources.idText(device)} · " +
            listOfNotNull(runCatching { device.manufacturerName }.getOrNull(),
                          runCatching { device.productName }.getOrNull()).joinToString(" "))
        conn = c
        parseDescriptors(c.rawDescriptors)

        for (i in 0 until device.interfaceCount) {
            val itf = device.getInterface(i)
            if (itf.interfaceClass != UsbConstants.USB_CLASS_VIDEO) continue
            when (itf.interfaceSubclass) {
                1 -> if (vcIf == null) vcIf = itf
                2 -> for (e in 0 until itf.endpointCount) {
                    val ep = itf.getEndpoint(e)
                    if (epIn == null && ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                        ep.direction == UsbConstants.USB_DIR_IN) {
                        vsIf = itf; epIn = ep
                    }
                }
            }
        }
        if (readOnly) for (i in 0 until device.interfaceCount) {
            val itf = device.getInterface(i)
            say("if${itf.id}/${itf.alternateSetting} class ${itf.interfaceClass}/${itf.interfaceSubclass}: " +
                (0 until itf.endpointCount).joinToString { e ->
                    val ep = itf.getEndpoint(e)
                    "ep%02x type ${ep.type} max ${ep.maxPacketSize}".format(ep.address)
                }.ifEmpty { "no endpoint" })
        }
        val vc = vcIf ?: error("no UVC control interface")
        if (vsIf == null && readOnly) {
            // no video without isochronous transfers, which Android's USB API has not: what the
            // command channel answers still tells which protocol this is
            say("no bulk stream: commands only")
            if (c.claimInterface(vc, true)) runCatching {
                xuUnit = if (XU_UNIT in xuUnits || xuUnits.isEmpty()) XU_UNIT else xuUnits.first()
                if (versionProbe()) { if (legacy) legacyProbe(); readInfo() }
            }.onFailure { say("commands: ${it.message}") }
        }
        val vs = vsIf ?: error("no UVC bulk stream (isochronous only?)")
        val ep = epIn!!
        speed = when (ep.maxPacketSize) {
            512 -> "USB2 high speed"
            64 -> "USB full speed"
            1024 -> "USB3"
            else -> "maxPacket ${ep.maxPacketSize}"
        }
        say("stream if${vs.id} ep%02x bulk maxPacket ${ep.maxPacketSize} → $speed · control if${vc.id}"
            .format(ep.address))
        check(c.claimInterface(vc, true)) { "claim control interface failed" }
        check(c.claimInterface(vs, true)) { "claim stream interface failed" }
        xuUnit = if (XU_UNIT in xuUnits || xuUnits.isEmpty()) XU_UNIT else xuUnits.first()
    }

    override fun start() {
        val def = defaultPick()
        val pr = commit(def) ?: error("UVC probe/commit failed")
        say("commit ${def.label}: ${probeText(pr)}")
        running.set(true)
        reader = thread(name = "hik4117-bulk", isDaemon = true) { readLoop() }
        val until = System.currentTimeMillis() + 3000
        while (videoFrames == 0L && System.currentTimeMillis() < until) Thread.sleep(20)
        say(if (videoFrames > 0) "video: $lastFrameLen B · $lastFrameKind · ${hex(lastFrameHead, 12)}"
            else "video: no frame in 3 s (payloads=$payloads bad=$badHeaders err=$bulkErrors)")

        if (versionProbe()) {
            if (!legacy) {
                waitCommands()
                restorePending2038()
            } else legacyProbe()
            readInfo()
            if (!legacy) compensationOff()        // legacy writes: format not decoded yet
            if (readOnly) { if (!legacy) startCalibrated() } else resumeLive()
        } else {
            tempsDead = true
            say("showing the module's own video (no temperature)")
        }
        snapping.set(true)
        snapper = thread(name = "hik4117-2046", isDaemon = true) { snapLoop() }
    }

    /** No live stream yet: the viewer runs [runStreamTest] on connect (test builds). */
    val autoTest: Boolean get() = running.get() && !streamLive && !readOnly

    override fun stop() {
        snapping.set(false)
        snapper?.join(4000); snapper = null
        if (streamLive) {
            streamLive = false
            liveOrig?.let { o -> ep0.withLock { restore2038(o, "after the live stream") } }
            liveOrig = null
        }
        // needs the stream still running: the command channel only answers while it does
        compRestore?.let { c ->
            val err = runCatching { simpleSet(3, 8, c) }.getOrDefault(-1)
            Log.i(TAG, "body-temperature compensation restored (err=$err)")
        }
        compRestore = null
        epsRestore?.let { b ->
            val err = runCatching { simpleSet(3, 1, b) }.getOrDefault(-1)
            Log.i(TAG, "emissivity restored (err=$err)")
        }
        epsRestore = null
        if (rangeWritten) {
            if (rangeNow != rangeAtConnect || autoAtConnect != 0)
                sayRange("measuring range back to $rangeAtConnect: ${if (writeRange(rangeAtConnect, autoAtConnect, leaving = true)) "ok" else "failed"}")
            rangeNow = rangeAtConnect
            rangeWritten = false                            // [close] stops once more
        }
        running.set(false)
        reader?.join(1500); reader = null
    }

    override fun close() {
        stop()
        conn?.let { c ->
            vsIf?.let { runCatching { c.releaseInterface(it) } }
            vcIf?.let { runCatching { c.releaseInterface(it) } }
            runCatching { c.close() }
        }
        conn = null; vcIf = null; vsIf = null; epIn = null
        tempLock.withLock { latestTemp = null }
    }

    override fun getTemperatureData(): IntArray? = tempLock.withLock { latestTemp }

    override val videoSeq: Long get() = if (tempsDead && frameCount == 0L) jpegSeq else 0L

    override fun videoFrame(): android.graphics.Bitmap? =
        lastJpeg?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }

    /** [rate] while its frames still come, else 0 (it is only updated when one arrives). */
    private fun fresh(rate: Float, lastNs: Long): Float =
        if (lastNs == 0L || System.nanoTime() - lastNs > RATE_STALE_NS) 0f else rate

    override fun diag(): String = buildString {
        append("HIK $speed · video %.1f fps · %s · %d B"
            .format(fresh(videoFps, lastVideoNs), lastFrameKind.substringBefore(" · "), lastFrameLen))
        append("\n2046 %.0f ms/frame · ok=%d err=%d".format(snapMs, frameCount, snapErrors))
        snapError?.let { append(" · ").append(it.take(60)) }
        if (matrixInfo.isNotEmpty()) append("\nmatrix $matrixInfo")
        if (streamLive) {
            append("\nlive stream $liveLabel · %.1f temps/s · %d".format(fresh(streamFps, lastStreamNs), streamTemps))
            rawScale?.let { append("\n  raw values: ").append(it.report) }
            append("\n  gaps > 1 s: $stalls · longest %.1f s · 2046 fill-ins $fillIns".format(longestGapMs / 1000f))
            if (recovers > 0) append(" · recover $recovers (back $recoversBack)")
            if (lastStreamNs != 0L && streamStalled())
                append(" · STALLED %.1f s".format((System.nanoTime() - lastStreamNs) / 1e9f))
        }
        if (legacy) append("\nlegacy ${way.label} · 2046 ${LEGACY_2046[legacy2046]}" +
            (if (legacy2046Fixed) " ✓" else "") + " · resync $resyncs")
        append("\nbulk pl=$payloads bad=$badHeaders full=$fullReads err=$bulkErrors " +
               "(fast $fastErrors, timeout $timeoutErrors) · ε(dev) $devEmissivity")
        if (testing) append("\nstream test running… (seconds; up to about 1 min)")
    }

    override fun sensorTemp(): Int? = null

    /**
     * 2031 (group 3 sub 1): the 2030 basic parameter read back with dwEmissivity (byte 16)
     * set to ε × 100, [0.01, 1.00]. The module's own value is put back on [stop].
     */
    override fun setEmissivity(e: Float): Boolean = !readOnly && runCatching {
        val v = (e * 100f).roundToInt().coerceIn(1, 100)
        val err = ep0.withLock {
            val b = simpleGet(3, 1)
            check(b.size >= 20) { "2030: ${b.size} B" }
            if (epsRestore == null) epsRestore = b.copyOf().also { it[0] = 1 }
            simpleSet(3, 1, b.copyOf().also { it[0] = 1; put32(it, 16, v) })
        }
        val now = runCatching { le32(simpleGet(3, 1), 16) }.getOrDefault(-1)
        if (now > 0) devEmissivity = "%.2f".format(now / 100f)
        say("2031 emissivity $v/100: err=$err, now $now")
        err == 0
    }.getOrElse { say("2031: ${it.message}"); false }

    /** The 0102's measuring range as 2030 last had it (byte 6, 1..5 by HCUsbSDK.h, "see the
     *  product's manual"), −1 = not read. */
    @Volatile private var rangeNow = -1
    /** The one found at connect, put back on [stop]. */
    @Volatile private var rangeAtConnect = -1
    /** Whether the camera switched ranges by itself then, as sent; put back with the range. */
    @Volatile private var autoAtConnect = 0
    @Volatile private var rangeWritten = false
    /** 2030's whole answer on connect, which also has the °C of the range in use. */
    @Volatile private var basicAtConnect: ByteArray? = null
    /** The ranges behind the gain switch, high then low, as the camera lists them (issues #101,
     *  #103: a JS-P20 is at code 2 and refuses 1); null = no switch. */
    @Volatile private var ranges: Pair<TempRange, TempRange>? = null

    /** The one range of a camera whose range in use is none of those it lists. */
    @Volatile override var fixedSpan: ClosedFloatingPointRange<Float>? = null; private set

    private fun rangeOf(g: Gain): TempRange? = ranges?.let { if (g == Gain.HIGH) it.first else it.second }

    override fun gainSpan(g: Gain): ClosedFloatingPointRange<Float>? =
        rangeOf(g)?.let { it.lowC.toFloat()..it.highC.toFloat() }

    override val gainActual: Gain? get() = Gain.entries.firstOrNull { rangeOf(it)?.id == rangeNow }

    /** When the last 2031 ended, [System.currentTimeMillis]; 0 = none yet. */
    @Volatile private var rangeSentAt = 0L

    override fun gainWaitMs(): Long =
        if (ranges == null || rangeSentAt == 0L) 0L
        else (rangeSentAt + RANGE_GAP_MS - System.currentTimeMillis()).coerceIn(0L, RANGE_GAP_MS)

    override fun setGain(g: Gain): Boolean {
        val want = rangeOf(g)?.id ?: return false
        return rangeNow == want || writeRange(want)
    }

    /** 2077, only read: which measuring ranges there are. */
    private fun readRanges() {
        ranges = null
        runCatching { simpleGet(8, 0x31) }.fold(
            onSuccess = { b ->
                say("2077 range capabilities: ${b.size} B ${hex(b, 200)}")
                val all = byCurrent(parseRanges(b, rangeAtConnect), basicAtConnect)
                say("  ranges: " + all.joinToString(" · ") { "${it.id} = ${it.lowC}…${it.highC} °C" }.ifEmpty { "none usable" })
                // a Mini2 V2 (#111) lists −20…150 and 100…400, runs at −20…550 and refuses the first
                val span = currentSpan(basicAtConnect)
                if (span != null && all.none { it.lowC.toFloat() == span.start && it.highC.toFloat() == span.endInclusive }) {
                    fixedSpan = span
                    say("  the range in use, %.0f…%.0f °C, is none of them".format(java.util.Locale.US, span.start, span.endInclusive))
                } else if (rangeAtConnect > 0) ranges = gainRanges(all)
                say("  range switch: " + (ranges?.let { "${it.first.id} / ${it.second.id}" } ?: "off"))
            },
            onFailure = { say("2077 range capabilities: ${it.message} → no range switch") })
    }

    /** 2031, then the camera's word once it has finished with it: the SDK asks every 10 ms while the
     *  answer is 1, "the previous request is still being worked on". */
    private fun setAndWait(p: ByteArray): Int {
        var err = simpleSet(3, 1, p)
        val until = System.currentTimeMillis() + SET_WAIT_MS
        while (err == ERR_BUSY && System.currentTimeMillis() < until) { Thread.sleep(10); err = lastError() }
        return err
    }

    /** 2031 with only the range changed (and the camera's own switching: off, or back to [auto]);
     *  done when 2030 names the new one ([switchRange]). Each command takes [ep0] by itself, so
     *  the temperatures go on in between. [leaving] = the camera is being let go: no long waits. */
    private fun writeRange(code: Int, auto: Int = 0, leaving: Boolean = false): Boolean = runCatching {
        val since = if (rangeSentAt == 0L) "" else "%.1f s after the last, ".format(java.util.Locale.US, (System.currentTimeMillis() - rangeSentAt) / 1000f)
        val busyFrom = System.currentTimeMillis()
        val busyEnd = busyFrom + if (leaving) 0L else RANGE_BUSY_MS
        var state = lastError()
        while (state == ERR_BUSY && System.currentTimeMillis() < busyEnd) { Thread.sleep(200); state = lastError() }
        val busyMs = System.currentTimeMillis() - busyFrom
        val b = simpleGet(3, 1)
        check(b.size > RANGE_AT) { "2030: ${b.size} B" }
        rangeWritten = true
        val t0 = System.currentTimeMillis()
        val from = b[RANGE_AT].toInt() and 0xff
        if (auto == 0 && b.size > AUTO_RANGE_AT && b[AUTO_RANGE_AT].toInt() != 0)
            sayRange("2031 own switching off: err=${setAndWait(withRange(b, from))}")
        val p = withRange(b, code, auto)
        var last: ByteArray? = null
        val sent = StringBuilder()
        val r = switchRange(code, quietMs = if (leaving) 0L else RANGE_QUIET_MS,
            send = {
                val at = System.currentTimeMillis() - t0
                setAndWait(p).also { rangeSentAt = System.currentTimeMillis(); sent.append(" $it at $at") }
            },
            read = { runCatching { simpleGet(3, 1) }.getOrNull()?.takeIf { it.size > RANGE_AT }
                         ?.let { last = it; it[RANGE_AT].toInt() and 0xff } })
        rangeNow = r.now                                // −1 = unknown: the next choice is sent, whichever it is
        sayRange("2031 measuring range $from → $code: ${since}before $state ($busyMs ms), err at ms$sent, " +
                 "${System.currentTimeMillis() - t0} ms, " +
                 (last?.takeIf { r.now >= 0 }?.let { "now ${rangeState(it)} · ${hex(it, 80)}" } ?: "2030 does not answer"))
        r.now == code
    }.getOrElse { sayRange("2031 measuring range $code: ${it.message}"); false }

    /**
     * 2025 manual correct (group 2 sub 4), the shutter FFC. The SDK sends it without a
     * parameter: the payload here is the channel byte, padded to what GET_LEN asks for.
     */
    override fun triggerFfc(): Boolean = runCatching {
        check(!legacy) { LEGACY_NO_WRITE }
        val (len, err) = ep0.withLock {
            select(2, 4)
            val len = xuLen(2)
            val p = ByteArray(if (len in 1..CHUNK) len else 1).also { it[0] = 1 }
            len to if (xuSet(2, p)) lastError() else -1
        }
        say("2025 FFC: GET_LEN $len, err=$err")
        err == 0
    }.getOrElse { say("2025 FFC: ${it.message}"); false }

    // ---- the experiment ---------------------------------------------------------------

    /**
     * For each byVideoCodingType of the thermal stream parameter (2038/2039) — coding 2 and 4
     * first ([PREFERRED_CODINGS]) — commit each advertised format (H.264 first) and record
     * what the bulk stream turns into: rate, frame size, JPEG or raw, the 16-bit and float
     * value ranges of a raw frame. A stream of [GOOD_TPS] temperature frames/s ends it at once;
     * the other codings run only when coding 2 and 4 gave no temperatures. The best stream is
     * kept as soon as it is found (an interrupted test keeps it), and never one slower than the
     * stream kept before. Blocking: seconds usually, about a minute when the camera has none;
     * the temperature snapshots pause meanwhile.
     */
    fun runStreamTest() {
        if (!running.get()) { say("FAIL stream test: not streaming"); return }
        if (readOnly && streamLive) { say("stream test: not needed, temperatures are live"); return }
        testing = true
        val def = defaultPick()
        var orig: ByteArray? = null
        var best: Live? = null
        var origForKeep: ByteArray? = null
        val prev = if (streamLive) liveNow else null   // the fallback when nothing qualifies
        val prevOrig = liveOrig
        // the stream to beat: the one running now, or the one a test kept (never downgrade)
        val prevTps = if (streamLive) streamFps else 0f
        val beatTps = maxOf(prevTps, keptTps())
        // what the camera runs now: the winner needs no second switch (each one stalls it)
        var setCoding: Int? = null
        var setPick: Pick? = null
        fun note(coding: Int?, pk: Pick, s: Sample) {
            if (s.tps >= LIVE_MIN_FPS && s.tps > (best?.tps ?: 0f)) {
                val b = Live(coding, pk, s.tps)
                best = b
                // kept right away: a test cut short (unplugged, app closed) used to keep nothing,
                // and the next connect ran it all again
                if (b.tps > beatTps && (coding == null || origForKeep != null)) keep(b, origForKeep)
            }
        }
        if (streamLive) {                         // test from the default stream again
            streamLive = false
            liveOrig?.let { restore2038(it, "before the test") }
            liveOrig = null
        }
        try {
            ep0.withLock { }                      // a 2046 in flight finishes first
            say("— stream test")
            say("baseline: ${measure(2000)}")
            if (legacy) {
                say("legacy protocol: 2038/2039 not decoded yet — UVC formats only")
                for (f in formats.filter { it.index != def.fmt }) {
                    val pk = pickOf(f) ?: continue
                    if (!running.get()) break
                    val pr = commit(pk)
                    setPick = pk
                    Thread.sleep(SETTLE_MS)
                    awaitFrames(PICK_FRAMES_MS)
                    val s = measure(MEASURE_MS)
                    say("  ${pk.label}: ${probeText(pr)} → $s")
                    note(null, pk, s)
                }
                return
            }
            val o = read2038(COMMANDS_WAIT_MS) ?: error("2038 does not read")
            orig = o
            origForKeep = o
            say("2038 stream param: ${hex(o)}")
            check(o.size >= 2) { "2038 payload too short" }
            prefs?.edit()?.putString(KEY_RESTORE_2038, hex(o, o.size, ""))?.apply()
            // H.264 first: with coding 2 it carried the full 25 temperature frames/s (12-12)
            val picks = (listOf(def) + formats.filter { it.index != def.fmt }.mapNotNull { pickOf(it) })
                .sortedBy { if (it.label.startsWith("H264")) 0 else 1 }
            var failures = 0                      // a value the firmware chokes on: try the next
            for (v in PREFERRED_CODINGS + OTHER_CODINGS) {
                if (!running.get() || failures >= 3) break
                if ((best?.tps ?: 0f) >= GOOD_TPS) break
                if (v == OTHER_CODINGS.first()) {
                    if (best != null) break       // coding 2 or 4 gave temperatures: enough
                    say("coding 2 and 4 gave no temperatures — trying the others")
                }
                val p = o.copyOf().also { it[0] = 1; it[1] = v.toByte() }
                val err = try {
                    simpleSet(3, 5, p)
                } catch (t: Throwable) {
                    failures++
                    say("coding=$v: ${t.message}")
                    continue
                }
                failures = 0
                setCoding = v
                val now = runCatching { hex(simpleGet(3, 5)) }.getOrElse { "read failed" }
                say("coding=$v: set err=$err, now $now")
                for ((i, pk) in picks.withIndex()) {
                    if (!running.get()) break
                    val pr = commit(pk)
                    setPick = pk
                    Thread.sleep(SETTLE_MS)
                    // the camera may go quiet for seconds after the change: measure once it sends
                    val waitMs = if (i == 0) CODING_FRAMES_MS else PICK_FRAMES_MS
                    val t0 = System.currentTimeMillis()
                    val sends = awaitFrames(waitMs)
                    val waited = System.currentTimeMillis() - t0
                    val s = measure(MEASURE_MS)
                    say("  ${pk.label}: ${probeText(pr)} → $s" +
                        if (!sends) " (nothing in %.1f s)".format(waitMs / 1000f)
                        else if (waited >= 1000) " (after %.1f s quiet)".format(waited / 1000f) else "")
                    note(v, pk, s)
                    if (s.tps >= GOOD_TPS) break
                }
            }
        } catch (t: Throwable) {
            say("FAIL ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            val b = best
            val o = orig ?: prevOrig
            // a slower stream than the one running before the test does not replace it
            val prevBetter = b != null && prev != null && prevTps > b.tps
            if (b != null && !prevBetter && running.get() && (b.coding == null || orig != null)) {
                goLive(b, orig, switch = b.coding != setCoding || b.pick !== setPick)
            } else if (prev != null && running.get() && (prev.coding == null || o != null)) {
                // the camera may stall for a while after a coding change: the stream it ran
                // before the test is known to work, 2046 snapshots only if it stays silent
                say(if (prevBetter) "the stream before the test was faster (%.1f/s against %.1f/s) — back to it"
                        .format(prevTps, b!!.tps)
                    else "no stream gave temperatures (≥ $LIVE_MIN_FPS/s) — back to the stream before the test")
                val t0 = streamTemps
                goLive(prev, o)
                streamLive = false                // until it proves itself
                if (awaitTemps(t0)) streamLive = true
                else {
                    o?.let { restore2038(it, "after the test") }
                    liveOrig = null; liveNow = null
                    commit(def)
                    say("  2046 snapshots stay; the stream is kept for the next connect")
                }
            } else {
                orig?.let { restore2038(it, "after the test") }
                commit(def)
                say("no stream gave temperatures (≥ $LIVE_MIN_FPS/s) — 2046 snapshots stay")
            }
            Thread.sleep(SETTLE_MS)
            say("after: ${measure(1500)}")
            testing = false
        }
    }

    /** Switch to [l] (2039 coding, then its format), remember it for the next connect.
     *  [orig] is 2038 before any change; prefs keep it until [stop] puts it back. */
    private fun goLive(l: Live, orig: ByteArray?, switch: Boolean = true) {
        if (!switch) say("live: coding=${l.coding ?: "–"} ${l.pick.label} runs already")
        else if (l.coding != null && orig != null) {
            val err = runCatching { simpleSet(3, 5, orig.copyOf().also { it[0] = 1; it[1] = l.coding.toByte() }) }
                .getOrDefault(-1)
            say("live: coding=${l.coding} set err=$err")
        }
        if (switch) commit(l.pick)
        liveOrig = if (l.coding != null) orig else null
        liveLabel = "coding=${l.coding ?: "–"} ${l.pick.label}"
        liveNow = l
        lastStreamNs = System.nanoTime()
        streamLive = true
        keep(l, orig)
        say("LIVE stream: $liveLabel" + (if (l.tps > 0f) " → %.1f temperature frames/s".format(l.tps) else "") +
            " (kept for the next connect)")
    }

    /** Remember [l] for the next connect, with its rate; [orig] is 2038 before its coding. */
    private fun keep(l: Live, orig: ByteArray?) {
        prefs?.edit()?.let { e ->
            e.putString(KEY_LIVE, "${l.coding ?: 0},${l.pick.fmt},${l.pick.frame},${l.pick.interval}")
            e.putInt(KEY_LIVE_TPS, (l.tps * 10).roundToInt())
            if (l.coding != null && orig != null) e.putString(KEY_LIVE_ORIG, hex(orig, orig.size, ""))
            else e.remove(KEY_LIVE_ORIG)
            e.apply()
        }
    }

    /** Temperature frames/s of the stream kept for the next connect; 0 if none or unknown. */
    private fun keptTps(): Float =
        if (prefs?.getString(KEY_LIVE, null) != null) (prefs?.getInt(KEY_LIVE_TPS, 0) ?: 0) / 10f else 0f

    /** Up to [maxMs] for the stream to send again after a change: true once 2 frames came. */
    private fun awaitFrames(maxMs: Long): Boolean {
        val f0 = videoFrames
        val until = System.currentTimeMillis() + maxMs
        while (videoFrames - f0 < 2 && running.get() && System.currentTimeMillis() < until) Thread.sleep(50)
        return videoFrames - f0 >= 2
    }

    /** The stream a previous test kept: start in it; if no temperatures come in 3 s, forget
     *  it, go back to 2046 and let the test run again. */
    private fun resumeLive() {
        val p = prefs?.getString(KEY_LIVE, null)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return
        val forget = { prefs?.edit()?.remove(KEY_LIVE)?.remove(KEY_LIVE_ORIG)?.remove(KEY_LIVE_TPS)?.apply() }
        if (p.size < 4) { forget(); return }
        val coding = p[0].takeIf { it > 0 }
        if (coding != null && legacy) { forget(); return }
        val pick = Pick(p[1], p[2], p[3], formats.firstOrNull { it.index == p[1] }?.let { f ->
            f.frames.firstOrNull { it.index == p[2] }?.let { "${f.kind} ${it.w}x${it.h}" } } ?: "fmt${p[1]}/${p[2]}")
        say("— live stream from the last test: coding=${coding ?: "–"} ${pick.label}")
        testing = true
        try {
            // 2038 now, else the copy kept with the stream (the firmware may still be starting)
            val orig = if (coding == null) null else read2038(3000) ?: unhex(prefs?.getString(KEY_LIVE_ORIG, null))
                ?.also { say("  2038 does not read yet — the kept original ${hex(it)}") }
            if (coding != null && orig == null) { say("  2038 read failed — test instead"); forget(); return }
            if (orig != null) prefs?.edit()?.putString(KEY_RESTORE_2038, hex(orig, orig.size, ""))?.apply()
            val t0 = streamTemps
            goLive(Live(coding, pick, keptTps()), orig)
            streamLive = false                    // until it proves itself
            if (awaitTemps(t0)) {
                streamLive = true
            } else {
                say("  back to 2046, the test runs again")
                forget()
                orig?.let { restore2038(it, "after a failed resume") }
                liveOrig = null; liveNow = null
                commit(defaultPick())
            }
        } finally {
            testing = false
        }
    }

    /** The 0102's temperatures: coding 8, sent while the video runs. Committing the format
     *  afterwards, as [goLive] does, would bring its uncalibrated picture back. */
    private fun startCalibrated() {
        val orig = read2038(3000) ?: run { say("2038 does not read: no temperature stream"); return }
        say("2038 stream param: ${hex(orig)}")
        prefs?.edit()?.putString(KEY_RESTORE_2038, hex(orig, orig.size, ""))?.apply()
        val t0 = streamTemps
        liveOrig = orig
        setCalibrated(orig)
        if (checkNv12(orig, t0)) {
            if (!startRaw(orig) && !trySizes(orig)) say("  no video size gives temperatures — trying 2046")
            return
        }
        if (awaitTemps(t0)) {
            liveLabel = "coding=$CODING_CALIB"
            liveNow = Live(CODING_CALIB, defaultPick(), 0f)
            lastStreamNs = System.nanoTime()
            streamLive = true
            say("LIVE stream: $liveLabel · $lastFrameLen B")
        } else if (lastFrameLen == HikRawScale.LEN && startRaw(orig)) {
            return                                        // it never left its raw values
        } else {
            say("  no temperatures: $lastFrameLen B · $lastFrameKind · ${hex(lastFrameHead, 16)} — trying 2046")
            restore2038(orig, "after the failed start")
            liveOrig = null
        }
    }

    /**
     * A camera that answers with the short NV12 frames ([isNv12Frame], #111): they are taken as
     * temperatures only when the frame says so itself, or 2038 reads back as [CODING_CALIB] and the
     * frame does not say raw. Asked for once more, unless 2038 has the coding and the frame says
     * raw all the same: "err 1" can mean the camera was busy.
     * True: it keeps sending raw sensor values, no use waiting for temperatures.
     */
    private fun checkNv12(orig: ByteArray, t0: Long): Boolean {
        nv12Temps = false
        fun short() = isNv12Frame(lastFrameHead, lastFrameLen, width * height)
        for (attempt in 1..2) {
            val until = System.currentTimeMillis() + 1500
            while (streamTemps == t0 && !short() && running.get() && System.currentTimeMillis() < until) Thread.sleep(50)
            if (streamTemps != t0 || !short()) return false      // a JS-P20: nothing more is asked
            val now = read2038(1500)
            val head = lastFrameHead
            if (!short()) return false
            val type = rtType(head)
            nv12Temps = type == RT_TEMPS || (type != RT_RAW && now != null && now[1].toInt() == CODING_CALIB)
            say("  NV12 frame: $lastFrameLen B, data type $type, 2038 now ${now?.let { hex(it) } ?: "?"} → " +
                if (nv12Temps) "temperatures" else "not temperatures")
            say("  head ${hex(head, FRAME_HEAD)}")
            say("  $lastFrameKind")
            if (nv12Temps) return false
            if (type == RT_RAW && now != null && now[1].toInt() == CODING_CALIB) return true
            if (attempt < 2) setCalibrated(orig)
        }
        return true
    }

    /**
     * A camera that sends raw values whatever 2038 says (#111): the 256x344 video in the coding it
     * had, whose end carries the camera's own readings, and [HikRawScale] to turn it into °C.
     */
    private fun startRaw(orig: ByteArray): Boolean {
        val (f, fr) = formats.filter { it.kind == "YUY2" }.flatMap { f -> f.frames.map { f to it } }
            .firstOrNull { (_, fr) -> fr.w * fr.h * 2 == HikRawScale.LEN } ?: return false
        restore2038(orig, "for the raw values")
        liveOrig = null
        if (orig[1].toInt() != CODING_RAW) {
            prefs?.edit()?.putString(KEY_RESTORE_2038, hex(orig, orig.size, ""))?.apply()
            liveOrig = orig
            setCoding(orig, CODING_RAW)
        }
        val pick = Pick(f.index, fr.index, fr.interval.takeIf { it > 0 } ?: DEFAULT_INTERVAL, "${f.kind} ${fr.w}x${fr.h}")
        val pr = commit(pick)
        conn?.let { c -> vsIf?.let { c.setInterface(it) } }           // as [maybeRecover] does
        say("raw values, ${pick.label}: ${probeText(pr)}")
        val scale = HikRawScale()
        val t0 = streamTemps
        rawScale = scale
        if (pr != null && awaitTemps(t0)) {
            val coding = if (liveOrig != null) CODING_RAW else null
            liveLabel = "raw → °C ${pick.label}"
            liveNow = Live(coding, pick, 0f)
            lastStreamNs = System.nanoTime()
            streamLive = true
            say("LIVE stream: $liveLabel · $lastFrameLen B · ${scale.report}")
            return true
        }
        rawScale = null
        say("  no usable readings: ${scale.report}")
        sayFrame()
        liveOrig?.let { restore2038(it, "after the raw values") }
        liveOrig = null
        return false
    }

    /**
     * A camera that sends raw values whatever 2038 says (#111): its other video sizes, first the one
     * that holds the temperatures alone ([isTempOnlyVideo]), as the camera is set; the others with
     * [CODING_CALIB] as well. Live with the first that gives temperatures, else all is put back.
     * What each size sends goes into the report.
     */
    private fun trySizes(orig: ByteArray): Boolean {
        restore2038(orig, "before the other video sizes")
        liveOrig = null
        val px = width * height
        val sizes = formats.filter { it.kind != "MJPEG" && !it.kind.startsWith("H26") }.flatMap { f -> f.frames.map { f to it } }
            .sortedBy { (_, fr) -> if (isTempOnlyVideo(fr.w, fr.h, px)) 0 else 1 }
        for ((f, fr) in sizes) {
            if (!running.get()) return false
            val pick = Pick(f.index, fr.index, fr.interval.takeIf { it > 0 } ?: DEFAULT_INTERVAL, "${f.kind} ${fr.w}x${fr.h}")
            nv12Temps = false
            val pr = commit(pick)
            conn?.let { c -> vsIf?.let { c.setInterface(it) } }       // as [maybeRecover] does
            say("size ${pick.label}: ${probeText(pr)}")
            if (pr == null) continue
            val t0 = streamTemps
            newFrames(1500)
            sayFrame()
            if (streamTemps == t0 && !isTempOnlyVideo(fr.w, fr.h, px)) {
                prefs?.edit()?.putString(KEY_RESTORE_2038, hex(orig, orig.size, ""))?.apply()
                liveOrig = orig
                setCalibrated(orig)
                newFrames(1000)
                nv12Temps = isNv12Frame(lastFrameHead, lastFrameLen, px) && rtType(lastFrameHead) == RT_TEMPS
                sayFrame()
                if (nv12Temps) newFrames(500)
            }
            if (streamTemps != t0 && awaitTemps(t0)) {
                val coding = if (liveOrig != null) CODING_CALIB else null
                liveLabel = "coding=${coding ?: "–"} ${pick.label}"
                liveNow = Live(coding, pick, 0f)
                lastStreamNs = System.nanoTime()
                streamLive = true
                say("LIVE stream: $liveLabel · $lastFrameLen B")
                return true
            }
            if (liveOrig != null) { restore2038(orig, "after this size"); liveOrig = null }
        }
        commit(defaultPick())
        conn?.let { c -> vsIf?.let { c.setInterface(it) } }
        return false
    }

    /** Wait [ms], or less once temperatures come: the first frames may still be the old size's. */
    private fun newFrames(ms: Long) {
        lastFrameLen = 0; lastFrameKind = "no frame"; lastFrameHead = ByteArray(0)
        val t0 = streamTemps
        val until = System.currentTimeMillis() + ms
        while (streamTemps - t0 < 3 && running.get() && System.currentTimeMillis() < until) Thread.sleep(50)
    }

    private fun sayFrame() = say("  $lastFrameLen B · $lastFrameKind · ${hex(lastFrameHead, 72)}")

    private fun setCalibrated(orig: ByteArray) = setCoding(orig, CODING_CALIB)

    private fun setCoding(orig: ByteArray, coding: Int) {
        val err = runCatching {
            simpleSet(3, 5, orig.copyOf().also { it[0] = 1; it[1] = coding.toByte() })
        }.getOrDefault(-1)
        say("coding $coding set err=$err")
    }

    /** After [goLive]: up to [RESUME_WAIT_MS] for 3 s worth of temperature frames. */
    private fun awaitTemps(t0: Long): Boolean {
        val since = System.currentTimeMillis()
        while (streamTemps - t0 < LIVE_MIN_FPS * 3 && running.get() &&
               System.currentTimeMillis() - since < RESUME_WAIT_MS) Thread.sleep(100)
        val n = streamTemps - t0
        val ok = n >= LIVE_MIN_FPS * 3
        say("  $n temperature frames in %.1f s".format((System.currentTimeMillis() - since) / 1000f) +
            if (ok) " — live" else "")
        return ok
    }

    private fun restore2038(o: ByteArray, why: String) {
        val err = runCatching { simpleSet(3, 5, o.copyOf().also { it[0] = 1 }) }.getOrDefault(-1)
        val back = read2038(2000)
        val same = back != null && back.size == o.size && (1 until o.size).all { back[it] == o[it] }
        if (same) prefs?.edit()?.remove(KEY_RESTORE_2038)?.apply()
        say("2038 restored $why: err=$err, now ${back?.let { hex(it) } ?: "?"}" +
            if (same) "" else " — NOT the original, kept for the next connect")
    }

    /** A test that died mid-way (crash, unplug) left its original in prefs. */
    private fun restorePending2038() {
        val s = prefs?.getString(KEY_RESTORE_2038, null) ?: return
        val o = unhex(s)
        if (o == null) { prefs?.edit()?.remove(KEY_RESTORE_2038)?.apply(); return }
        restore2038(o, "from an interrupted test")
    }

    /** 2038, read again every 250 ms for up to [waitMs] while the firmware answers GET_LEN 0. */
    private fun read2038(waitMs: Long): ByteArray? {
        val until = System.currentTimeMillis() + waitMs
        while (true) {
            runCatching { simpleGet(3, 5) }.getOrNull()?.takeIf { it.size >= 2 }?.let { return it }
            if (!running.get() || System.currentTimeMillis() >= until) return null
            Thread.sleep(250)
        }
    }

    /** Wait for the command channel before the first query (see [COMMANDS_WAIT_MS]). */
    private fun waitCommands() {
        val t0 = System.currentTimeMillis()
        val ok = read2038(COMMANDS_WAIT_MS) != null
        val secs = (System.currentTimeMillis() - t0) / 1000f
        if (!ok) say("commands: no answer in %.0f s — going on".format(secs))
        else if (secs >= 0.2f) say("commands answer after %.1f s".format(secs))
    }

    private fun unhex(s: String?): ByteArray? = s?.takeIf { it.length >= 4 && it.length % 2 == 0 }
        ?.let { t -> runCatching { ByteArray(t.length / 2) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull() }

    private class Sample(val frames: Long, val fps: Float, val kbps: Float, val len: Int,
                         val kind: String, val head: String, val bad: Long, val full: Long,
                         val tps: Float) {
        override fun toString(): String {
            val extra = (if (bad > 0 || full > 0) " bad=$bad full=$full" else "") +
                (if (tps > 0f) " · TEMPS %.1f/s".format(tps) else "")
            return if (frames == 0L) "no frames (%.0f KB/s$extra)".format(kbps)
            else "%.1f fps · %d B · %s · %.0f KB/s%s · %s".format(fps, len, kind, kbps, extra, head)
        }
    }

    private fun measure(ms: Long): Sample {
        val f0 = videoFrames; val b0 = bytesIn; val bad0 = badHeaders; val full0 = fullReads
        val t0s = streamTemps
        val t0 = System.nanoTime()
        Thread.sleep(ms)
        val dt = (System.nanoTime() - t0) / 1e9f
        val n = videoFrames - f0
        return Sample(n, n / dt, (bytesIn - b0) / 1024f / dt, lastFrameLen, lastFrameKind,
                      hex(lastFrameHead, 12), badHeaders - bad0, fullReads - full0,
                      (streamTemps - t0s) / dt)
    }

    // ---- start-up reads ---------------------------------------------------------------

    /**
     * GET_LEN + GET_CUR on selector 4, the SDK's DetectDeviceVersion. "2.0" unlocks the
     * selector-5 protocol (SDK ProtocolStrategyUvc20). Any other answer is older firmware:
     * the SDK then sends {00 05} to selector 3 and speaks ProtocolStrategyUvc10 ([legacy]).
     */
    private fun versionProbe(): Boolean {
        legacy = false
        repeat(3) { attempt ->
            val (len, v) = ep0.withLock { xuLen(4) to xuGet(4, 4) }
            val ok = v != null && v.size >= 3 && v[0] == '2'.code.toByte() && v[1] == '.'.code.toByte()
            say("XU $xuUnit version probe: GET_LEN=$len → ${v?.let { "'${ascii(it)}' ${hex(it)}" } ?: "failed"}")
            if (ok) return true
            if (v != null && v.size >= 4) {
                val sent = ep0.withLock { xuSet(3, byteArrayOf(0, 5)) }
                legacy = true
                say("not \"2.0\" → legacy protocol (SDK Uvc10): sel3 {00 05} ${if (sent) "sent" else "FAILED"}")
                return true
            }
            if (attempt < 2) Thread.sleep(300)
        }
        say("FAIL command channel locked — no temperature without it")
        return false
    }

    /** Read-only queries for the report: what the firmware is and how it is set. */
    private fun readInfo() {
        val queries = listOf(
            Triple("2011 device info", 1, 1), Triple("2036 alg version", 3, 4),
            Triple("4051 capabilities", 1, 14), Triple("2030 basic param", 3, 1),
            Triple("2032 mode", 3, 2), Triple("2038 stream param", 3, 5),
            Triple("2048 p2p param", 3, 11),
        )
        for ((name, g, s) in queries) {
            runCatching { simpleGet(g, s) }.fold(
                onSuccess = { b ->
                    val text = strings(b).let { if (g == 1 && s == 1) maskSerial(it) else it }
                    val basic = readOnly && !legacy && g == 3 && s == 1
                    say("$name: ${b.size} B ${hex(b, if (basic) 80 else if (legacy) 40 else 24)}" + if (text.isNotEmpty()) " | $text" else "")
                    if (basic && b.size > RANGE_AT) {
                        rangeNow = b[RANGE_AT].toInt() and 0xff
                        rangeAtConnect = rangeNow
                        autoAtConnect = if (b.size > AUTO_RANGE_AT) b[AUTO_RANGE_AT].toInt() else 0
                        basicAtConnect = b
                        say("  measuring range: ${rangeState(b)}")
                    }
                    if (!legacy && g == 3 && s == 1 && b.size >= 25) {
                        devEmissivity = "%.2f".format(le32(b, 16) / 100f)
                        if (readOnly) ownEmissivity = basicEmissivity(b)
                        say("  emissivity ${le32(b, 16)}/100 · distance ${le32(b, 21)}")
                    }
                },
                onFailure = { say("$name: ${it.message}") })
        }
        if (readOnly && !legacy) readRanges()
    }

    /** Surface temperature, not the screening curve's estimated core temperature. */
    private fun compensationOff() {
        runCatching {
            val c = simpleGet(3, 8)
            say("2044 body-temp compensation: ${hex(c)}")
            if (!readOnly && c.size >= 2 && c[1].toInt() != 0) {
                val off = c.copyOf().also { it[0] = 1; it[1] = 0 }
                val err = simpleSet(3, 8, off)
                if (err == 0) compRestore = c.copyOf().also { it[0] = 1 }
                say("  turned off for this session (err=$err), restored on disconnect")
            }
        }.onFailure { say("2044: ${it.message}") }
    }

    // ---- 2046 snapshots ---------------------------------------------------------------

    private fun snapLoop() {
        var fails = 0
        while (snapping.get()) {
            if (codingAgain) {
                codingAgain = false
                Thread.sleep(300)                       // the video first, then the coding
                liveOrig?.let { setCoding(it, if (rawScale != null) CODING_RAW else CODING_CALIB) }
            }
            if (testing || (streamLive && !streamStalled()) || System.nanoTime() < quietUntilNs) {
                Thread.sleep(50); continue
            }
            val t0 = System.nanoTime()
            try {
                val m = capture2046()
                snapMs = (System.nanoTime() - t0) / 1e6f
                if (streamLive && !streamStalled()) continue      // the stream came back meanwhile
                tempLock.withLock { latestTemp = m }
                if (streamLive) fillIns++
                frameCount++
                frameSignal.post()
                fails = 0
                if (frameCount == 1L) {
                    say("2046 first frame: %.0f ms · %.2f..%.2f °C".format(snapMs,
                        m.min() / 1000f, m.max() / 1000f))
                }
            } catch (t: Throwable) {
                snapErrors++
                snapError = t.message
                if (snapErrors <= 3) say("2046 failed: ${t.message}")
                if (frameCount == 0L && snapErrors == VIDEO_ONLY_AFTER.toLong() && !tempsDead) {
                    tempsDead = true
                    say("showing the module's own video (no temperature)")
                }
                fails++
                Thread.sleep(if (fails > 3) 1000L else 200L)
            }
        }
    }

    private fun streamStalled(): Boolean = System.nanoTime() - lastStreamNs > STALL_NS

    /** One radiometric capture → the [width]×[height] matrix in milli-°C. */
    private fun capture2046(): IntArray {
        val req = ByteArray(13)
        req[0] = 1                                         // byChannelID (2 stalls the pipe)
        val year = Calendar.getInstance().get(Calendar.YEAR)
        req[8] = year.toByte(); req[9] = (year shr 8).toByte()
        val b = if (!legacy) doubleGet(3, 9, req) else {
            if (!legacy2046Fixed && snapErrors > 0) legacy2046 = (snapErrors % LEGACY_2046.size).toInt()
            legacyDoubleGet(3, 9, if (legacy2046 == 0) null else req)
        }
        // the layout as on "2.0" firmware ({01, jpegLen, w, h, bytes, 10 reserved, JPEG,
        // f32 °C}); on legacy firmware where it starts is unknown, so find w, h, bytes
        val base = if (!legacy) 0 else findSizes(b)?.minus(5)
            ?: error("legacy 2046: ${b.size} B, no ${width}×$height sizes · ${hex(b, 32)}")
        check(base >= 0 && b.size >= base + 27) { "2046: ${b.size} B" }
        val jl = le32(b, base + 1); val w = le32(b, base + 5); val h = le32(b, base + 9)
        val tb = le32(b, base + 13)
        check(((w == width && h == height) || (w == height && h == width)) && tb == width * height * 4) {
            "2046: ${w}x$h, $tb B of temperature" }
        if (legacy && frameCount == 0L) {
            legacy2046Fixed = true
            say("legacy 2046 (${LEGACY_2046[legacy2046]}): $base B before the head · ${hex(b, 32)}")
        }
        val o = base + 27 + jl
        check(jl >= 0 && b.size >= o + tb) { "2046 truncated: ${b.size} < ${o + tb}" }
        val bb = ByteBuffer.wrap(b, o, tb).order(ByteOrder.LITTLE_ENDIAN)
        val c = FloatArray(width * height) { bb.float }
        // legacy firmware (issue #4, 2.9-alpha9) says 160×120: the row length the data
        // is smoother along decides, and a landscape matrix is turned clockwise to portrait
        val d160 = rowDelta(c, height); val d120 = rowDelta(c, width)
        val landscape = w == height && d160 <= d120
        matrixInfo = "${w}x$h · rowΔ 160:%.2f 120:%.2f → %s".format(d160, d120,
            if (landscape) "landscape, turned" else "portrait")
        return IntArray(width * height) { i ->
            val f = if (!landscape) c[i] else c[(width - 1 - i % width) * height + i / width]
            (f * 1000f).roundToInt()
        }
    }

    /** Mean |Δ| between pixels [w] apart (vertical neighbours if rows are [w] long). */
    private fun rowDelta(a: FloatArray, w: Int): Float {
        var d = 0.0
        for (i in 0 until a.size - w) d += abs(a[i] - a[i + w])
        return (d / (a.size - w)).toFloat()
    }

    /** Offset of LE u32 {width, height, width·height·4} (or {height, width, …}) in the first 64 bytes, or null. */
    private fun findSizes(b: ByteArray): Int? =
        (0..minOf(64, b.size - 12)).firstOrNull {
            val a = le32(b, it); val c = le32(b, it + 4)
            ((a == width && c == height) || (a == height && c == width)) && le32(b, it + 8) == width * height * 4
        }

    // ---- XU transactions --------------------------------------------------------------

    private fun ctl(type: Int, req: Int, value: Int, index: Int, buf: ByteArray, len: Int = buf.size): Int =
        conn?.controlTransfer(type, req, value, index, buf, len, TIMEOUT_MS) ?: -1

    private val xuIndex: Int get() = (xuUnit shl 8) or (vcIf?.id ?: 0)

    private fun xuGet(sel: Int, len: Int): ByteArray? {
        val b = ByteArray(len)
        val n = ctl(REQ_IN, GET_CUR, sel shl 8, xuIndex, b)
        return if (n < 0) null else b.copyOf(n)
    }

    private fun xuSet(sel: Int, data: ByteArray): Boolean =
        ctl(REQ_OUT, SET_CUR, sel shl 8, xuIndex, data) >= 0

    /** GET_LEN; this firmware answers in 4 bytes (u32), the UVC spec in 2. */
    private fun xuLen(sel: Int): Int {
        val b = ByteArray(4)
        val n = ctl(REQ_IN, GET_LEN, sel shl 8, xuIndex, b)
        return when {
            n >= 4 -> le32(b, 0)
            n >= 2 -> le16(b, 0)
            else -> -1
        }
    }

    /** Selector 6: the last command's error code (0 = OK), −1 if unreadable. */
    private fun lastError(): Int = xuGet(6, 1)?.takeIf { it.isNotEmpty() }?.let { it[0].toInt() and 0xff } ?: -1

    private fun select(group: Int, sub: Int) =
        check(xuSet(5, byteArrayOf(group.toByte(), sub.toByte()))) { "select $group/$sub failed" }

    private fun simpleGet(group: Int, sub: Int): ByteArray = ep0.withLock {
        if (legacy) return legacyGet(group, sub)
        select(group, sub)
        val len = xuLen(group)
        check(len in 1..CHUNK) { "GET_LEN $len (err ${lastError()})" }
        xuGet(group, len) ?: error("GET_CUR failed (err ${lastError()})")
    }

    /** SET with a payload whose byte 0 is the channel (1); returns selector 6 (0 = OK),
     *  or −1 when the transfer itself failed. */
    private fun simpleSet(group: Int, sub: Int, payload: ByteArray): Int = ep0.withLock {
        check(!legacy) { LEGACY_NO_WRITE }
        select(group, sub)
        if (!xuSet(group, payload)) -1 else lastError()
    }

    /** Request → 5-byte head with the total length → chunks of ≤512 B, each prefixed
     *  {0x02, u32 sequence}. Never re-SET in phase B: it restarts the transaction. */
    private fun doubleGet(group: Int, sub: Int, req: ByteArray): ByteArray = ep0.withLock {
        select(group, sub)
        check(xuSet(group, req)) { "request SET failed (err ${lastError()})" }
        val hl = xuLen(group)
        check(hl in 5..CHUNK) { "head GET_LEN $hl (err ${lastError()})" }
        val head = xuGet(group, hl) ?: error("head GET failed")
        check(head.size >= 5) { "head ${hex(head)}" }
        val total = le32(head, 1)
        check(total in 1..MAX_DOUBLE_GET) { "length $total" }
        val out = ByteArray(total)
        val chunk = ByteArray(CHUNK)
        var have = 0
        while (have < total) {
            val n = ctl(REQ_IN, GET_CUR, group shl 8, xuIndex, chunk, CHUNK)
            check(n > 0) { "truncated at $have/$total" }
            val off = if (n > 5 && chunk[0].toInt() == 2) 5 else 0
            val m = minOf(n - off, total - have)
            System.arraycopy(chunk, off, out, have, m)
            have += m
        }
        out
    }

    // Legacy firmware (SDK ProtocolStrategyUvc10, from libHCUSBSDK 2.4.0.3 disassembly;
    // untested on hardware). No selector 5, no GET_LEN: each read is an OUT on the group's
    // selector carrying {group, sub, 0, channel}, then an IN on the same selector — both
    // with the request code of the phase (0x81, or 0x85 for a DoubleGet's length), the
    // OUT one included. Each IN starts with a 3-byte head.

    /** The command the SDK sends ahead of every legacy IN, framed as [way] says. */
    private fun legacyCmdBytes(group: Int, sub: Int, request: ByteArray? = null): ByteArray {
        val w = way
        val head = if (w.sdkOrder) byteArrayOf(group.toByte(), 0, sub.toByte())
                   else byteArrayOf(group.toByte(), sub.toByte(), 0)
        // a request struct starts with the channel byte itself
        return when {
            request != null -> head + request
            w.channel -> head + 1.toByte()
            else -> head
        }
    }

    private fun legacyCmd(group: Int, sub: Int, req: Int, request: ByteArray? = null): Boolean {
        val ok = ctl(REQ_OUT, req, group shl 8, xuIndex, legacyCmdBytes(group, sub, request)) >= 0
        if (way.gapMs > 0) Thread.sleep(way.gapMs)
        return ok
    }

    /** One IN on the group's selector ([way].twice: a second one, which is kept). */
    private fun legacyIn(group: Int, req: Int, b: ByteArray, len: Int): Int {
        var n = ctl(REQ_IN, req, group shl 8, xuIndex, b, len)
        if (way.twice && n > 0) n = ctl(REQ_IN, req, group shl 8, xuIndex, b, len)
        return n
    }

    /** Raw answer, 3-byte head included (its meaning is one of the things to learn). */
    private fun legacyGet(group: Int, sub: Int): ByteArray = ep0.withLock {
        var b = legacyGetOnce(group, sub)
        if (allZero(b) && legacyResync("$group/$sub")) b = legacyGetOnce(group, sub)
        b
    }

    private fun legacyGetOnce(group: Int, sub: Int): ByteArray {
        check(legacyCmd(group, sub, GET_CUR)) { "legacy cmd $group/$sub failed" }
        val b = ByteArray(CHUNK)
        val n = legacyIn(group, GET_CUR, b, CHUNK)
        check(n > 0) { "legacy GET $group/$sub: $n" }
        return b.copyOf(n)
    }

    private fun allZero(b: ByteArray): Boolean = b.all { it.toInt() == 0 }

    /** An all-zero answer: send the SDK's switch to this protocol (sel3 {00 05}) again,
     *  as after the version probe; the caller asks once more. Call with [ep0] held. */
    private fun legacyResync(what: String): Boolean {
        val ok = xuSet(3, byteArrayOf(0, 5))
        resyncs++
        if (resyncs <= RESYNC_REPORTED) say("legacy $what: zeros → sel3 {00 05} ${if (ok) "re-sent" else "FAILED"}")
        return ok
    }

    /** The answer is our own command back, zero-padded: the module did not run it. */
    private fun isEcho(b: ByteArray, sent: ByteArray): Boolean =
        b.size >= sent.size && sent.indices.all { b[it] == sent[it] } &&
            (sent.size until b.size).all { b[it].toInt() == 0 }

    /**
     * 2.9-alpha2's legacy reads came back as an echo of the command. Try 2011 (device
     * info) in each [LEGACY_WAYS] framing, report each answer, keep the first that is not
     * an echo (or the SDK's own framing if all are).
     */
    private fun legacyProbe() {
        var pick: LegacyWay? = null
        for (w in LEGACY_WAYS) {
            way = w
            val sent = legacyCmdBytes(1, 1)
            runCatching { legacyGet(1, 1) }.fold(
                onSuccess = { b ->
                    val echo = isEcho(b, sent)
                    say("legacy try ${w.label}: ${b.size} B ${hex(b, 24)}${if (echo) " · echo" else ""}")
                    if (!echo && pick == null) pick = w
                },
                onFailure = { say("legacy try ${w.label}: ${it.message}") })
        }
        way = pick ?: LEGACY_WAYS[0]
        say(if (pick != null) "legacy framing: ${way.label}" else "legacy: every framing echoed — using ${way.label}")
    }

    /** Phase A (0x85): 3-byte head + big-endian u32 total. Phase B (0x81): command + IN
     *  per chunk, each 3-byte head + ≤509 B, until total − 3 bytes. Returns the joined
     *  data; a module that ends early gives what arrived (the parser checks the size). */
    private fun legacyDoubleGet(group: Int, sub: Int, request: ByteArray? = null): ByteArray = ep0.withLock {
        val head = ByteArray(7)
        var hn = legacyLength(group, sub, request, head)
        if (hn >= 7 && allZero(head) && legacyResync("$group/$sub length")) {
            hn = legacyLength(group, sub, request, head)
        }
        check(hn >= 7) { "legacy head $hn B ${hex(head.copyOf(maxOf(hn, 0)))}" }
        val total = be32(head, 3)
        check(total in 4..MAX_DOUBLE_GET) { "legacy length $total, head ${hex(head)}" }
        if (frameCount == 0L && snapErrors < 4) say("legacy 2046 head ${hex(head)} → $total B")
        val out = ByteArray(total - 3)
        val chunk = ByteArray(CHUNK)
        var have = 0
        while (have < out.size) {
            check(legacyCmd(group, sub, GET_CUR, request)) { "legacy chunk cmd failed at $have" }
            val want = minOf(CHUNK, out.size - have + 3)
            val n = legacyIn(group, GET_CUR, chunk, want)
            if (n <= 3 && have > 0) {
                if (frameCount == 0L && snapErrors < 4) say("legacy 2046 ended at $have/${out.size} (n=$n)")
                return@withLock out.copyOf(have)
            }
            check(n > 3) { "legacy truncated at $have/${out.size} (n=$n)" }
            if (have == 0 && frameCount == 0L && snapErrors < 4) say("legacy 2046 chunk head ${hex(chunk, 8)}")
            val m = minOf(n - 3, out.size - have)
            System.arraycopy(chunk, 3, out, have, m)
            have += m
        }
        out
    }

    private fun legacyLength(group: Int, sub: Int, request: ByteArray?, head: ByteArray): Int {
        check(legacyCmd(group, sub, GET_LEN, request)) { "legacy length cmd failed" }
        head.fill(0)
        return legacyIn(group, GET_LEN, head, 7)
    }

    // ---- UVC stream -------------------------------------------------------------------

    /** The module's own 240×320 MJPEG: what hik-tb4117 commits (format 2, frame 2). */
    private fun defaultPick(): Pick {
        val mj = formats.firstOrNull { it.kind == "MJPEG" } ?: formats.firstOrNull() ?: return Pick(2, 2, DEFAULT_INTERVAL, "fmt2/2")
        return pickOf(mj) ?: Pick(mj.index, 1, DEFAULT_INTERVAL, "MJPEG")
    }

    private fun pickOf(f: UvcFormat): Pick? {
        val fr = f.frames.firstOrNull { it.w == 240 && it.h == 320 } ?: f.frames.firstOrNull() ?: return null
        return Pick(f.index, fr.index, fr.interval.takeIf { it > 0 } ?: DEFAULT_INTERVAL,
                    "${f.kind} ${fr.w}x${fr.h}")
    }

    /** PROBE → device's answer → COMMIT; sizes the bulk reads from its payload limit. */
    private fun commit(p: Pick): ByteArray? = ep0.withLock {
        val vs = vsIf?.id ?: return@withLock null
        val size = if (readOnly) 34 else 26             // the 0102 is UVC 1.1+
        val probe = ByteArray(size)
        if (readOnly) probe[0] = 1                      // bmHint: keep the interval
        probe[2] = p.fmt.toByte(); probe[3] = p.frame.toByte()
        put32(probe, 4, p.interval)
        if (ctl(REQ_OUT, SET_CUR, VS_PROBE, vs, probe) < 0) return@withLock null
        val cur = ByteArray(size)
        if (ctl(REQ_IN, GET_CUR, VS_PROBE, vs, cur) < 0) return@withLock null
        if (ctl(REQ_OUT, SET_CUR, VS_COMMIT, vs, cur) < 0) return@withLock null
        // one bulk read must hold a whole payload, or the next read starts mid-payload
        // (whole 512-byte packets: a payload filling the read exactly would run into the next)
        bufSize = ((le32(cur, 22) + 1023) / 512 * 512).coerceIn(1 shl 16, 1 shl 20)
        maxFrame = le32(cur, 18)
        cur
    }

    private fun probeText(p: ByteArray?): String = if (p == null) "commit failed" else
        "fmt=${p[2].toInt() and 0xff} frame=${p[3].toInt() and 0xff} interval=${le32(p, 4)} " +
            "maxFrame=${le32(p, 18)} maxPayload=${le32(p, 22)}"

    /**
     * Reads the stream with [BULK_QUEUE] requests always queued (issue #80: one blocking read
     * at a time left the camera nowhere to send while a payload was parsed or the thread
     * paused, and its stream then stopped for seconds to minutes, while the vendor's app,
     * reading ahead, kept 30 fps). Payloads still come back in order, one per request.
     */
    private fun readLoop() {
        val c = conn ?: return
        val ep = epIn ?: return
        val reqs = ArrayList<UsbRequest>()
        val idle = ArrayList<UsbRequest>()
        var arr = ByteArray(bufSize)
        fun queue(r: UsbRequest): Boolean {
            var b = r.clientData as ByteBuffer
            if (b.capacity() != bufSize) { b = ByteBuffer.allocateDirect(bufSize); r.clientData = b }
            b.clear()
            return r.queue(b)
        }
        try {
            repeat(BULK_QUEUE) {
                val r = UsbRequest()
                if (r.initialize(c, ep)) {
                    r.clientData = ByteBuffer.allocateDirect(bufSize)
                    reqs += r
                    if (!queue(r)) idle += r
                } else r.close()
            }
            if (reqs.isEmpty()) { say("bulk: no request queue — one read at a time"); readLoopSync(c, ep); return }
            var fastRun = 0
            while (running.get()) {
                maybeRecover(c)
                if (idle.isNotEmpty()) idle.removeAll { queue(it) }
                if (idle.size == reqs.size) { Thread.sleep(20); continue }
                val r = try { c.requestWait(500) } catch (_: TimeoutException) {
                    bulkErrors++; timeoutErrors++; fastRun = 0; continue
                }
                if (r == null || r.clientData !is ByteBuffer) {
                    bulkErrors++; fastErrors++
                    if (++fastRun >= FAST_FAILS_REST) Thread.sleep(20)
                    continue
                }
                val b = r.clientData as ByteBuffer
                val n = b.position()
                if (n > 0) {
                    if (arr.size < n) arr = ByteArray(maxOf(n, bufSize))
                    b.flip(); b.get(arr, 0, n)
                }
                if (!queue(r)) idle += r           // back in the queue before parsing
                if (n <= 0) {
                    // a failed request comes back empty at once: rest only when they keep coming
                    // (an unplugged device), so a single failure mid-stream loses no time
                    bulkErrors++; fastErrors++
                    if (++fastRun >= FAST_FAILS_REST) Thread.sleep(20)
                    continue
                }
                fastRun = 0
                payloads++; bytesIn += n
                if (n == b.capacity()) fullReads++
                onPayload(arr, n)
            }
        } finally {
            for (r in reqs) r.cancel()
            // collect the cancelled requests before freeing them
            var left = reqs.size - idle.size
            while (left > 0) {
                val r = try { c.requestWait(100) } catch (_: TimeoutException) { null } ?: break
                if (r in reqs) left--
            }
            for (r in reqs) r.close()
        }
    }

    /** One blocking read at a time: only when no request could be set up. */
    private fun readLoopSync(c: UsbDeviceConnection, ep: UsbEndpoint) {
        var buf = ByteArray(bufSize)
        var fastRun = 0
        while (running.get()) {
            maybeRecover(c)
            if (buf.size != bufSize) buf = ByteArray(bufSize)
            val t0 = System.nanoTime()
            val n = c.bulkTransfer(ep, buf, buf.size, 500)
            if (n < 0) {
                bulkErrors++
                val ns = System.nanoTime() - t0
                if (ns < 5_000_000L) {
                    fastErrors++
                    if (++fastRun >= FAST_FAILS_REST) Thread.sleep(20)
                } else {
                    if (ns >= 450_000_000L) timeoutErrors++
                    fastRun = 0
                }
                continue
            }
            fastRun = 0
            if (n == 0) continue
            payloads++; bytesIn += n
            if (n == buf.size) fullReads++
            onPayload(buf, n)
        }
    }

    /**
     * The live stream has stopped (issues #78/#79: gaps of seconds to minutes with every bulk
     * read failing at once, while the vendor's app keeps 30 fps on the same phone): commit the
     * stream again and reset the streaming interface — what tb4117-uvc-android's watchdog does
     * — rather than living on 2046 snapshots. 2046 stays off the control pipe meanwhile.
     */
    private fun maybeRecover(c: UsbDeviceConnection) {
        val l = liveNow ?: return
        val now = System.nanoTime()
        if (!streamLive || testing || lastStreamNs == 0L || now - lastStreamNs < RECOVER_AFTER_NS ||
            now - lastRecoverNs < RECOVER_EVERY_NS) return
        lastRecoverNs = now
        quietUntilNs = now + RECOVER_QUIET_NS
        recovers++
        recoverPending = true
        val pr = commit(l.pick)
        val vs = vsIf
        val reset = vs != null && c.setInterface(vs)
        if (readOnly) codingAgain = true
        if (recovers <= 3) say("stream stalled %.1f s → recommit %s, interface %s".format(
            (now - lastStreamNs) / 1e9f, if (pr != null) "ok" else "failed", if (reset) "reset" else "not reset"))
    }

    /**
     * UVC payload header: [0] length, [1] FID (bit 0) / EOF (bit 1). A frame ends on EOF,
     * a FID toggle, a JPEG EOI / next SOI (hik-tb4117 splits the MJPEG that way, so the
     * flags may not be set), or at the probe's maxFrame (a raw frame without flags).
     */
    private fun onPayload(b: ByteArray, n: Int) {
        val hl = b[0].toInt() and 0xff
        if (hl < 2 || hl > n || hl > 64) { badHeaders++; return }
        val flags = b[1].toInt() and 0xff
        val fid = flags and 1
        val m = n - hl
        val soi = m >= 2 && b[hl] == 0xFF.toByte() && b[hl + 1] == 0xD8.toByte()
        if (frameLen > 0 && (fid != frameFid || (soi && frameIsJpeg()))) endFrame()
        frameFid = fid
        if (frameLen + m > frame.size) {
            if (frameLen + m > 8 shl 20) { frameLen = 0; return }   // runaway: drop it
            frame = frame.copyOf(maxOf(frame.size * 2, frameLen + m))
        }
        System.arraycopy(b, hl, frame, frameLen, m)
        frameLen += m
        val eoi = frameIsJpeg() && frame[frameLen - 2] == 0xFF.toByte() &&
            frame[frameLen - 1] == 0xD9.toByte()
        // the 0102's temperature frame is longer than maxFrame: cut there, it would lose its end
        val limit = (if (readOnly) tempOnlySize(frame, frameLen, width * height).let { if (it > 0) it else calibratedSize(frame, frameLen, width * height) } else 0).let { if (it > 0) it else maxFrame }
        if (flags and 2 != 0 || eoi || (!frameIsJpeg() && limit in 1..frameLen)) endFrame()
    }

    private fun frameIsJpeg(): Boolean =
        frameLen >= 4 && frame[0] == 0xFF.toByte() && frame[1] == 0xD8.toByte()

    private fun endFrame() {
        val n = frameLen
        frameLen = 0
        if (n == 0) return
        lastFrameLen = n
        lastFrameHead = frame.copyOf(minOf(FRAME_HEAD, n))
        val scaled = rawScale?.temps(frame, n)
        lastFrameKind = if (scaled != null) "raw values, converted" else classify(frame, n)
        if (lastFrameKind == "JPEG") { lastJpeg = frame.copyOf(n); jpegSeq++; frameSignal.post() }
        videoFrames++
        val now = System.nanoTime()
        lastVideoNs = now
        val temps = if (scaled != null) scaled
            else if (!lastFrameKind.startsWith("FRMI")) null
            else (if (readOnly) tempOnlyTemps(frame, n, width, height) ?: calibratedTemps(frame, n, width, height, nv12Temps) else null)
                ?: frmiTemps(frame, n, findFrmi(frame, n), width, height)
        temps?.let { m ->
            if (streamLive && !testing && lastStreamNs != 0L) {
                val gap = (now - lastStreamNs) / 1_000_000L
                if (gap > longestGapMs) longestGapMs = gap
                if (gap * 1_000_000L > STALL_NS) stalls++
            }
            lastStreamNs = now
            if (recoverPending) { recoverPending = false; recoversBack++ }
            tempLock.withLock { latestTemp = m }
            frameCount++; streamTemps++
            frameSignal.post()
            if (tfStart == 0L) tfStart = now
            tfFrames++
            if (now - tfStart >= 1_000_000_000L) {
                streamFps = tfFrames * 1e9f / (now - tfStart)
                tfStart = now; tfFrames = 0
            }
        }
        if (fpsStart == 0L) fpsStart = now
        fpsFrames++
        if (now - fpsStart >= 1_000_000_000L) {
            videoFps = fpsFrames * 1e9f / (now - fpsStart)
            fpsStart = now; fpsFrames = 0
        }
    }

    /** JPEG, H.264, a "FRMI" thermal stream frame, or raw with its 16-bit and (if
     *  plausible) float value ranges. */
    private fun classify(b: ByteArray, n: Int): String {
        val jpeg = n >= 4 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()
        if (jpeg && b[n - 2] == 0xFF.toByte() && b[n - 1] == 0xD9.toByte()) return "JPEG"
        findFrmi(b, n).takeIf { it >= 0 }?.let { return frmi(b, n, it) }
        if (jpeg) return "JPEG(no EOI)"
        if (n >= 4 && b[0].toInt() == 0 && b[1].toInt() == 0 &&
            (b[2].toInt() == 1 || (b[2].toInt() == 0 && b[3].toInt() == 1))) return "H264?"
        return "raw" + u16Range(b, 0, n) + f32Range(b, 0, n)
    }

    /** Where the magic starts, followed by a plausible head length (not a chance match in
     *  image data); −1 if nowhere. */
    private fun findFrmi(b: ByteArray, n: Int): Int {
        for (i in 0..n - 8) {
            for (m in FRMI_MAGICS) {
                if (b[i] == m[0] && b[i + 1] == m[1] && b[i + 2] == m[2] && b[i + 3] == m[3] &&
                    le32(b, i + 4) in 16..65536) return i
            }
        }
        return -1
    }

    /**
     * A thermal stream frame at [k] (HCUsbSDK.h): USB_THERMAL_STREAM_TEMP_S — magic, head
     * length, type, data length, STREAM_RT_DATA_INFO_S, STREAM_FS_SUPPLE_INFO_TEMP — or the
     * longer USB_THERMAL_STREAM_TEMP_HOT with a JPEG flag before the RT info and the JPEG's
     * info after it. Then the temperature data's range: f32 (mode 0) or u16 (mode 1).
     */
    private fun frmi(b: ByteArray, n: Int, k: Int): String {
        if (k + 16 > n) return "FRMI at $k (cut)"
        val head = le32(b, k + 4)
        val len = le32(b, k + 12)
        val hot = head > FRMI_TEMP_HEAD
        val sb = StringBuilder("FRMI at $k head $head type ${le32(b, k + 8)} data $len")
        if (hot && k + 20 <= n) sb.append(" jpg ${le32(b, k + 16)}")
        val rt = k + if (hot) 20 else 16
        var mode = -1
        if (rt + 64 <= n) {
            sb.append(" · rt ${le32(b, rt)} ${le32(b, rt + 28)}×${le32(b, rt + 32)} len ${le32(b, rt + 36)}")
            sb.append(" fps ${le32(b, rt + 40)} #${le32(b, rt + 4)}")
            mode = le32(b, rt + 48)
            sb.append(" · mode $mode scale ${le32(b, rt + 52)} off ${le32(b, rt + 56)} frz ${le32(b, rt + 60)}")
        }
        if (hot && k + 100 <= n) sb.append(" · jpeg ${le32(b, k + 88)}×${le32(b, k + 92)} ${le32(b, k + 96)} B")
        val d = k + head
        if (head < 16 || d >= n || len <= 0) return sb.append(" · ${hex(b.copyOfRange(k, minOf(n, k + 64)), 64)}").toString()
        val dl = minOf(len, n - d)
        sb.append(" ·").append(if (mode == 1) u16Range(b, d, dl) else u16Range(b, d, dl) + f32Range(b, d, dl))
        return sb.toString()
    }

    private fun u16Range(b: ByteArray, off: Int, len: Int): String {
        var lo = 0xffff; var hi = 0
        var i = off
        while (i + 1 < off + len) {
            val v = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
            if (v < lo) lo = v
            if (v > hi) hi = v
            i += 2
        }
        return " u16 $lo..$hi"
    }

    /** " f32 lo..hi" when nearly every float of the data reads as a °C value, else "". */
    private fun f32Range(b: ByteArray, off: Int, len: Int): String {
        if (len < 4 || len % 4 != 0) return ""
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val count = len / 4
        val step = maxOf(1, count / 20000)
        var ok = 0; var seen = 0
        var flo = Float.MAX_VALUE; var fhi = -Float.MAX_VALUE
        var k = 0
        while (k < count) {
            val f = bb.getFloat(off + k * 4)
            seen++
            // °C-like: in range, and not the denormal crumbs 16-bit data reads as
            if (f.isFinite() && f > -60f && f < 1000f && (f == 0f || abs(f) >= 1e-3f)) {
                ok++
                if (f < flo) flo = f
                if (f > fhi) fhi = f
            }
            k += step
        }
        return if (ok * 100 >= seen * 99) " f32 %.1f..%.1f".format(flo, fhi) else ""
    }

    // ---- descriptors ------------------------------------------------------------------

    /** USB version, endpoints, extension units and the VS formats/frames, for the report. */
    private fun parseDescriptors(raw: ByteArray?) {
        if (raw == null) { say("descriptors: unavailable"); return }
        var i = 0
        var ifNum = -1; var ifAlt = -1; var ifClass = -1; var ifSub = -1
        var fmt: UvcFormat? = null
        val eps = mutableListOf<String>()
        var bcd = 0
        while (i + 2 <= raw.size) {
            val len = raw[i].toInt() and 0xff
            if (len < 2 || i + len > raw.size) break
            val type = raw[i + 1].toInt() and 0xff
            if (type == 1 && len >= 4) {
                bcd = le16(raw, i + 2)
            } else if (type == 4 && len >= 9) {
                ifNum = u8(raw, i + 2); ifAlt = u8(raw, i + 3)
                ifClass = u8(raw, i + 5); ifSub = u8(raw, i + 6)
            } else if (type == 5 && len >= 7) {
                val xfer = when (u8(raw, i + 3) and 3) { 0 -> "ctl"; 1 -> "iso"; 2 -> "bulk"; else -> "int" }
                eps += "if$ifNum.$ifAlt ep%02x $xfer %d".format(u8(raw, i + 2), le16(raw, i + 4) and 0x7ff)
            } else if (type == 0x24 && ifClass == UsbConstants.USB_CLASS_VIDEO && len >= 4) {
                val sub = u8(raw, i + 2)
                if (ifSub == 1 && sub == 0x06 && len >= 21) {
                    xuUnits += u8(raw, i + 3)                    // VC extension unit
                } else if (ifSub == 2) {
                    var f: UvcFormat? = null
                    var fr: UvcFrame? = null
                    when (sub) {
                        0x04, 0x10 -> if (len >= 21) f = UvcFormat(u8(raw, i + 3), fourcc(raw, i + 5))
                        0x06 -> f = UvcFormat(u8(raw, i + 3), "MJPEG")
                        0x05, 0x07 -> if (len >= 25) fr = UvcFrame(u8(raw, i + 3), le16(raw, i + 5),
                                                                   le16(raw, i + 7), le32(raw, i + 21))
                        0x11 -> if (len >= 21) fr = UvcFrame(u8(raw, i + 3), le16(raw, i + 5),
                                                             le16(raw, i + 7), le32(raw, i + 17))
                    }
                    if (f != null) { formats += f; fmt = f }
                    if (fr != null) fmt?.frames?.add(fr)
                }
            }
            i += len
        }
        say("bcdUSB %x.%02x · endpoints: %s".format(bcd shr 8, bcd and 0xff, eps.joinToString(", ")))
        say("extension units: ${xuUnits.joinToString().ifEmpty { "none" }}")
        say("formats: " + formats.joinToString(" · ") { f ->
            "${f.index} ${f.kind} [" + f.frames.joinToString(" ") { fr ->
                "${fr.index}:${fr.w}x${fr.h}/" + (if (fr.interval > 0) "%.0f".format(1e7 / fr.interval) else "?")
            } + "]"
        }.ifEmpty { "none" })
    }
}

private fun u8(b: ByteArray, o: Int): Int = b[o].toInt() and 0xff

private fun le16(b: ByteArray, o: Int): Int = u8(b, o) or (u8(b, o + 1) shl 8)

private fun le32(b: ByteArray, o: Int): Int =
    u8(b, o) or (u8(b, o + 1) shl 8) or (u8(b, o + 2) shl 16) or (u8(b, o + 3) shl 24)

private fun be32(b: ByteArray, o: Int): Int =
    (u8(b, o) shl 24) or (u8(b, o + 1) shl 16) or (u8(b, o + 2) shl 8) or u8(b, o + 3)

private fun put32(b: ByteArray, o: Int, v: Int) {
    for (k in 0..3) b[o + k] = (v shr (8 * k)).toByte()
}

private fun hex(b: ByteArray, max: Int = 48, sep: String = " "): String {
    val s = b.take(max).joinToString(sep) { "%02x".format(it) }
    return if (b.size > max) "$s…" else s
}

/** A GUID's first 4 bytes as a FourCC ("YUY2", "H264"), or hex when not printable. */
private fun fourcc(b: ByteArray, o: Int): String {
    val s = (0..3).map { b[o + it].toInt() and 0xff }
    return if (s.all { it in 0x20..0x7e }) s.joinToString("") { it.toChar().toString() }.trim()
    else s.joinToString("") { "%02x".format(it) }
}

private fun ascii(b: ByteArray): String =
    b.map { val c = it.toInt() and 0xff; if (c in 0x20..0x7e) c.toChar() else '.' }.joinToString("")

/** Printable runs of 3+ characters — the strings inside a device-info struct. */
private fun strings(b: ByteArray): String {
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    for (x in b) {
        val c = x.toInt() and 0xff
        if (c in 0x20..0x7e) cur.append(c.toChar())
        else { if (cur.length >= 3) out += cur.toString(); cur.setLength(0) }
    }
    if (cur.length >= 3) out += cur.toString()
    return out.joinToString(" | ")
}
