package tw.tcri.speedcam

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** 車機卡片的樣式。平常、測速可以各選一種；交流道固定用會動箭頭的道路圖 */
enum class CardStyle(val label: String) { PLAIN("原本"), RING("環形"), SIGN("路牌") }

/** 可以各自選樣式的狀況。測速包含超速、區間、已通過 */
enum class CardPart(val label: String) { IDLE("平常"), CAM("測速") }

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
    /** 停止提醒、尚未開始：底色較暗 */
    val dim: Boolean = false
) {
    enum class Kind { IDLE, ALERT, PASSED }

    companion object {
        fun km(m: Int) = if (m >= 1000) "%.1f".format(Locale.US, m / 1000.0).removeSuffix(".0") + " km" else "$m m"

        fun of(s: DriveState): CardModel {
            val sec = s.section
            return when {
                s.cam != null -> CardModel(Kind.ALERT, s.speed, s.meters, s.meters.toDouble() / max(s.meters, max(1, s.warnMeters)), s.limit, s.over, s.near)
                sec != null -> CardModel(Kind.ALERT, s.speed, null, sec.remaining / max(1.0, sec.total), s.limit, s.over, average = sec.avg.toInt(),
                    remain = "剩 ${"%.1f".format(Locale.US, sec.remaining / 1000)} km")
                s.passed != null -> CardModel(Kind.PASSED, s.speed, word = "已通過")
                else -> idle(s.speed, "沒有測速")
            }
        }

        fun idle(speed: Int?, word: String, dim: Boolean = false) = CardModel(Kind.IDLE, speed, word = word, dim = dim)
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
        m.over -> red
        else -> 0xFFB84F14.toInt()
    }
    private val alert = m.kind == CardModel.Kind.ALERT
    private val speed = m.speed?.toString() ?: "--"
    private val dist = m.meters?.let { CardModel.km(it) } ?: ""

    fun build(): List<Op> {
        ops.add(Op.Box(0f, 0f, 320f, 320f, 0f, Ink(back)))
        if (style == CardStyle.SIGN) sign() else ring()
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
        num(speed, 160f, 112f, 272f, 176f)
        ops.add(Op.Box(12f, 208f, 296f, 78f, 0f, Ink(white))); ops.add(Op.Box(12f, 250f, 296f, 58f, 21f, Ink(white)))
        if (alert) {
            ops.add(Op.Box(14f, 198f, 292f, 10f, 0f, Ink(fade(.32))))
            ops.add(Op.Box(14f, 198f, (292 * (1 - m.left.coerceIn(0.0, 1.0))).toFloat(), 10f, 0f, Ink(yellow)))
        }
        when {
            m.average != null -> { limit(68f, 258f, 41f); num("均 ${m.average}", 208f, 238f, 178f, 46f, if (m.over) red else dark); num(m.remain, 208f, 283f, 178f, 34f, if (m.over) red else dark) }
            alert && m.limit != null -> { limit(68f, 258f, 41f); num(dist, 208f, 258f, 180f, 60f, if (m.over) red else dark) }
            alert -> num(dist, 160f, 258f, 270f, 64f, if (m.over) red else dark)
            else -> num(m.word.ifEmpty { "km/h" }, 160f, 258f, 270f, 50f, dark)
        }
    }
}
