package tw.tcri.speedcam

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** 車機卡片的樣式。三種狀況（平常、測速、交流道）可以各選一種，自由混搭 */
enum class CardStyle(val label: String) { PLAIN("原本"), RING("環形"), SIGN("路牌"), ROAD("道路") }

/** 可以各自選樣式的三種狀況。測速包含超速、區間、已通過 */
enum class CardPart(val label: String) { IDLE("平常"), CAM("測速"), NAV("交流道") }

/** 卡片要顯示的內容，和樣式無關 */
class CardModel(
    val kind: Kind,
    val speed: Int?,
    /** 沿路還有幾公尺；沒有就是 null */
    val meters: Int? = null,
    /** 剩餘比例 1→0：距離、區間剩餘路段 */
    val left: Double = 1.0,
    val limit: Int? = null,
    val over: Boolean = false,
    /** 已進入第二段 */
    val near: Boolean = false,
    /** 區間平均、剩餘公里 */
    val average: Int? = null,
    val remain: String = "",
    /** 沒有測速、已通過、等待 GPS…… */
    val word: String = "",
    /** 交流道：出口編號、要去的地方、動作 */
    val exitNo: String = "",
    val place: String = "",
    val action: String = "",
    val side: NavStep.Side? = null,
    /** 停止提醒、尚未開始：底色較暗 */
    val dim: Boolean = false,
    /** 動畫格，0～ */
    val tick: Int = 0
) {
    enum class Kind { IDLE, ALERT, PASSED, NAV }

    companion object {
        fun km(m: Int) = if (m >= 1000) "%.1f".format(Locale.US, m / 1000.0).removeSuffix(".0") + " km" else "$m m"

        fun of(s: DriveState, tick: Int = 0): CardModel {
            val sec = s.section
            return when {
                s.cam != null -> CardModel(Kind.ALERT, s.speed, s.meters, s.meters.toDouble() / max(s.meters, max(1, s.warnMeters)), s.limit, s.over, s.near, tick = tick)
                sec != null -> CardModel(Kind.ALERT, s.speed, null, sec.remaining / max(1.0, sec.total), s.limit, s.over, average = sec.avg.toInt(),
                    remain = "剩 ${"%.1f".format(Locale.US, sec.remaining / 1000)} km", tick = tick)
                s.passed != null -> CardModel(Kind.PASSED, s.speed, word = "已通過", tick = tick)
                else -> idle(s.speed, "沒有測速", tick)
            }
        }

        fun idle(speed: Int?, word: String, tick: Int = 0, dim: Boolean = false) = CardModel(Kind.IDLE, speed, word = word, dim = dim, tick = tick)

        fun of(n: NavStep, speed: Int?, tick: Int = 0): CardModel {
            val ex = NavParser.EXIT_NO.find(n.place) ?: NavParser.EXIT_NO.find(n.raw)
            // 「18 號平鎮系統出口 國道1號、新竹」→ 平鎮系統；「324 號出口 大灣、臺南」→ 大灣
            val inside = Regex("號(.{1,8}?)出口").find(n.place)?.groupValues?.get(1).orEmpty()
            val names = n.place.substringAfter("出口").split('、', '/').map { it.trim() }.filter { it.isNotEmpty() && !it.matches(Regex("[\\d甲乙]+")) }
            val what = n.instruction.replace(Regex("^靠[左右] ?"), "")
            val place = inside.ifEmpty { names.firstOrNull() ?: NavParser.upTarget(n.raw) ?: "" }
            return CardModel(Kind.NAV, speed, n.meters, min(1.0, (n.meters ?: 0) / 2000.0), near = (n.meters ?: 9999) <= 300,
                exitNo = ex?.groupValues?.get(1).orEmpty(), place = if (n.action == NavStep.Action.RAMP && what.isNotEmpty()) what else place, action = n.instruction, side = n.side, tick = tick)
        }
    }
}

/** 把內容排成畫面指令，320×320。不依賴 Android，方便測試與預覽 */
class CardScene(private val m: CardModel, private val style: CardStyle) {
    private val ops = ArrayList<Op>()
    private val white = 0xFFFFFFFF.toInt()
    private val dark = 0xFF14181F.toInt()
    private val yellow = 0xFFFFD23F.toInt()
    private val red = 0xFFB81A3E.toInt()
    private fun fade(a: Double) = ForkScene.argb(a, 0xFFFFFF)

    private val back = when {
        m.dim -> 0xFF22385F.toInt()
        m.kind == CardModel.Kind.IDLE -> 0xFF1A57BD.toInt()
        m.kind == CardModel.Kind.PASSED -> 0xFF1F7A47.toInt()
        m.kind == CardModel.Kind.NAV -> 0xFF0F6B38.toInt()
        m.over -> red
        else -> 0xFFB84F14.toInt()
    }
    private val alert = m.kind == CardModel.Kind.ALERT
    private val nav = m.kind == CardModel.Kind.NAV
    private val speed = m.speed?.toString() ?: "--"
    private val dist = m.meters?.let { CardModel.km(it) } ?: ""

    fun build(): List<Op> {
        ops.add(Op.Box(0f, 0f, 320f, 320f, 0f, Ink(back)))
        when (style) { CardStyle.SIGN -> sign(); CardStyle.ROAD -> road(); else -> ring() }
        return ops
    }

    private fun num(s: String, x: Float, cy: Float, w: Float, size: Float, c: Int = white, align: Int = 0) {
        if (s.isNotEmpty()) ops.add(Op.Num(s, x, cy, w, size, c, style, align))
    }
    /** 速限牌 */
    private fun limit(cx: Float, cy: Float, r: Float) {
        val l = m.limit ?: return
        ops.add(Op.Disc(cx, cy, r, 0xFFD62828.toInt())); ops.add(Op.Disc(cx, cy, r * .76f, white))
        num("$l", cx, cy, r * 1.36f, r * if (l >= 100) .86f else 1.08f, dark)
    }

    // ---------- A 環形：外圈隨距離縮短 ----------

    private fun ring() {
        ops.add(Op.Arc(160f, 160f, 138f, 135f, 270f, 18f, fade(.24)))
        val part = when (m.kind) {
            CardModel.Kind.IDLE -> if (m.speed == null) 0.0 else min(1.0, m.speed / 130.0)
            CardModel.Kind.PASSED -> 1.0
            else -> m.left.coerceIn(0.0, 1.0)
        }
        if (part > 0) ops.add(Op.Arc(160f, 160f, 138f, 135f, max(1f, (270 * part).toFloat()), 18f, if (m.near) yellow else white))
        if (nav) {
            ops.add(Op.Arrow(92f, 26f, 136f, white))
            num(dist, 160f, 196f, 200f, 58f)
            num("${m.exitNo} ${m.place}".trim().ifEmpty { m.action }, 160f, 242f, 172f, 36f)
            num(speed, 160f, 288f, 90f, 40f)
            return
        }
        if (m.average != null) {
            num(speed, 160f, 104f, 210f, 112f)
            num("均 ${m.average}", 160f, 178f, 200f, 44f); num(m.remain, 160f, 217f, 180f, 30f)
            limit(160f, 275f, 34f)
            return
        }
        num(speed, 160f, 122f, 190f, 140f)
        num(when { m.kind != CardModel.Kind.ALERT -> m.word.ifEmpty { "km/h" }; m.over && m.speed != null && m.limit != null && m.speed > m.limit -> "超速 ${m.speed - m.limit}"; else -> dist }, 160f, 212f, 200f, 44f)
        if (alert) limit(160f, 273f, 37f)
    }

    // ---------- B 路牌：下半白底，像路邊的牌子 ----------

    private fun sign() {
        ops.add(Op.Frame(11.5f, 11.5f, 297f, 297f, 21f, 5f, white))
        if (nav) {
            val name = m.place.ifEmpty { m.action.ifEmpty { "交流道" } }
            if (m.exitNo.isNotEmpty()) {
                val w = 26f + 24f * m.exitNo.length
                ops.add(Op.Box(32f, 32f, w, 52f, 8f, Ink(white)))
                num(m.exitNo, 32f + w / 2, 58f, w - 14, 42f, back)
                num(name, 32f, 134f, 156f, 62f, align = 1)
            } else {
                // 路名長就分兩行，字才夠大：「辛亥路／二段」
                val cut = if (name.length < 5) 0 else if (Regex("^[上接].*\\d").containsMatchIn(name)) 1 else (Regex("[路街道線]").findAll(name).map { it.range.last + 1 }.firstOrNull { it in 2..name.length - 2 } ?: (name.length + 1) / 2)
                if (cut == 0) num(name, 32f, 106f, 158f, 60f, align = 1)
                else { num(name.take(cut).trim(), 32f, 74f, 158f, 54f, align = 1); num(name.drop(cut).trim(), 32f, 140f, 158f, 54f, align = 1) }
            }
            ops.add(Op.Arrow(184f, 46f, 124f, white))
        } else num(speed, 160f, 112f, 272f, 176f)
        ops.add(Op.Box(12f, 208f, 296f, 78f, 0f, Ink(white))); ops.add(Op.Box(12f, 250f, 296f, 58f, 21f, Ink(white)))
        if (alert || nav) {
            ops.add(Op.Box(14f, 198f, 292f, 10f, 0f, Ink(fade(.32))))
            ops.add(Op.Box(14f, 198f, (292 * (1 - m.left.coerceIn(0.0, 1.0))).toFloat(), 10f, 0f, Ink(yellow)))
        }
        when {
            nav -> { num(dist, 28f, 258f, 170f, 60f, dark, 1); ops.add(Op.Box(206f, 230f, 3f, 56f, 0f, Ink(0xFFB9C0CA.toInt()))); num(speed, 254f, 258f, 76f, 46f, 0xFF46505F.toInt()) }
            m.average != null -> { limit(68f, 258f, 41f); num("均 ${m.average}", 208f, 238f, 178f, 46f, if (m.over) red else dark); num(m.remain, 208f, 283f, 178f, 34f, if (m.over) red else dark) }
            alert && m.limit != null -> { limit(68f, 258f, 41f); num(dist, 208f, 258f, 180f, 60f, if (m.over) red else dark) }
            alert -> num(dist, 160f, 258f, 270f, 64f, if (m.over) red else dark)
            else -> num(m.word.ifEmpty { "km/h" }, 160f, 258f, 270f, 50f, dark)
        }
    }

    // ---------- C 前方道路：測速點沿著路靠近 ----------

    private fun road() {
        val cx = if (!nav) 160f else if (m.side == NavStep.Side.LEFT) 202f else if (m.side == null) 160f else 118f
        fun y(u: Double) = (158 + 162 * u).toFloat()
        fun x(u: Double, s: Double) = (cx + s * (24 + 126 * u)).toFloat()
        fun quad(a: Double, b: Double, s: Double, t: Double, c: Int) = ops.add(Op.Poly(floatArrayOf(x(a, s), y(a), x(a, t), y(a), x(b, t), y(b), x(b, s), y(b)), Ink(c)))
        ops.add(Op.Box(0f, 158f, 320f, 162f, 0f, Ink(0xFF141C28.toInt())))
        quad(0.0, 1.0, -1.0, 1.0, 0xFF36445A.toInt())
        for (s in listOf(-1.0, 1.0)) quad(0.0, 1.0, s * .955, s * .925, white)
        for (k in listOf(.02, .14, .36, .72)) { val a = k * (1 + (m.tick % 3) / 6.0); quad(a, min(1.0, a * 1.2 + .05), -.03, .03, white) }

        if (nav) {
            if (m.side == null) ops.add(Op.Arrow(170f, 166f, 146f, white))      // 左右不明時用 Google 的箭頭，不自己猜
            else fork(m.side == NavStep.Side.LEFT)
            num("${m.exitNo} ${m.place.ifEmpty { m.action }}".trim(), 16f, 44f, 290f, 56f, align = 1)
            num(dist, 16f, 114f, 290f, 60f, align = 1)
            chip(speed, if (m.side == NavStep.Side.LEFT) 306f else 14f, if (m.side == NavStep.Side.LEFT) 2 else 1, 48f, 284f)
            return
        }
        num(speed, 160f, 80f, 290f, 156f)
        if (!alert) { chip(m.word.ifEmpty { "km/h" }, 160f, 0, 44f); return }
        if (m.average != null) {
            chip("均 ${m.average}", 14f, 1, 46f, 228f, if (m.over) 0xFFFF9DB0.toInt() else white); chip(m.remain, 14f, 1, 36f)
            limit(262f, 256f, 46f)
            return
        }
        val near = 1 - m.left.coerceIn(0.0, 1.0)
        val u = .05 + .72 * near.pow(1.7)
        quad(u, u + .03 + u * .07, -.925, .925, if (m.over) 0xFFFF5C7A.toInt() else yellow)
        val r = (25 + 25 * near).toFloat()
        limit(306 - r, min(306 - r, y(u) - r * .24f), r)
        chip(dist, 14f, 1, 54f)
    }

    /** 深色底的字，壓在路面上也看得清楚 */
    private fun chip(s: String, x: Float, align: Int, size: Float, cy: Float = 277f, c: Int = white) {
        ops.add(Op.Chip(s, x, cy, if (align == 0) 270f else 196f, size, c, style, align, 0xFF141C28.toInt()))
    }

    /** 岔出去的綠色匝道和會跑的箭頭 */
    private fun fork(left: Boolean) {
        fun f(vararg p: Float, c: Int) { val a = p.copyOf(); if (left) for (i in a.indices step 2) a[i] = 320 - a[i]; ops.add(Op.Poly(a, Ink(c))) }
        val edge = ArrayList<Float>()
        fun curve(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { for (i in 0..12) { val t = i / 12f; val n = 1 - t
            edge.add(n * n * n * x0 + 3 * n * n * t * x1 + 3 * n * t * t * x2 + t * t * t * x3); edge.add(n * n * n * y0 + 3 * n * n * t * y1 + 3 * n * t * t * y2 + t * t * t * y3) } }
        curve(176f, 320f, 184f, 262f, 196f, 232f, 234f, 206f); curve(234f, 206f, 262f, 188f, 276f, 176f, 284f, 158f)
        curve(304f, 158f, 300f, 184f, 288f, 204f, 268f, 220f); curve(268f, 220f, 250f, 236f, 262f, 262f, 300f, 320f)
        f(*edge.toFloatArray(), c = 0xFF18A558.toInt())
        fun lit(k: Int) = fade(if (m.tick % 3 == k) 1.0 else .4)
        f(200f, 300f, 229f, 282f, 258f, 300f, 258f, 314f, 229f, 296f, 200f, 314f, c = lit(0))
        f(203f, 262f, 228f, 246f, 250f, 262f, 250f, 274f, 227f, 259f, 203f, 274f, c = lit(1))
        f(220f, 226f, 247f, 216f, 262f, 230f, 258f, 239f, 245f, 227f, 222f, 237f, c = lit(2))
    }
}
