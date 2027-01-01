package tw.tcri.speedcam

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/** 顏色：單色，或由上到下的漸層（stops 為 位置,ARGB） */
class Ink(val y0: Float, val y1: Float, val stops: List<Pair<Float, Int>>) {
    constructor(c: Int) : this(0f, 0f, listOf(0f to c))
    val solid get() = stops.size == 1
}

/** 畫面指令。算好幾何之後交給 Android 的 Canvas 畫；不依賴 Android，方便測試 */
sealed class Op {
    class Poly(val pts: FloatArray, val ink: Ink) : Op()
    class Box(val x: Float, val y: Float, val w: Float, val h: Float, val r: Float, val ink: Ink, val line: Int? = null, val lineW: Float = 0f) : Op()
    /** 車機卡片的字：數字用該樣式的字型，中文用系統字型。cy 是數字的正中間；align 0 置中、1 靠左、2 靠右；放不下就縮小 */
    class Num(val s: String, val x: Float, val cy: Float, val maxW: Float, val size: Float, val color: Int, val style: CardStyle, val align: Int) : Op()
    /** 同上，後面墊一塊底色 */
    class Chip(val s: String, val x: Float, val cy: Float, val maxW: Float, val size: Float, val color: Int, val style: CardStyle, val align: Int, val back: Int) : Op()
    class Disc(val cx: Float, val cy: Float, val r: Float, val color: Int) : Op()
    /** 圓弧，角度從三點鐘方向順時針，兩端圓頭 */
    class Arc(val cx: Float, val cy: Float, val r: Float, val from: Float, val sweep: Float, val w: Float, val color: Int) : Op()
    /** 只有框線的圓角方塊，座標是線的正中間 */
    class Frame(val x: Float, val y: Float, val w: Float, val h: Float, val r: Float, val line: Float, val color: Int) : Op()
    /** 白色膠囊，寬度依文字 */
    class Pill(val s: String, val cx: Float, val y: Float, val h: Float, val size: Float) : Op()
}

/**
 * 前方道路圖：把分岔畫成 3D 透視的路。
 * 真實比例下岔路只差十幾公尺會疊在一起，所以橫向刻意誇張分開；左右順序與彎向來自圖資。
 */
class ForkScene(private val f: Fork, private val w: Int, private val h: Int, private val mark: Int = -1, private val sign: NavSign = NavSign(), private val action: String = "", private val road: String = "") {

    private val cy: Double; private val foc: Double
    init {
        // 320x320 與 360x600 為規劃的兩種尺寸，中間的比例用內插
        val k = ((h.toDouble() / w - 1.0) / (600.0 / 360 - 1.0)).coerceIn(0.0, 1.0)
        cy = h * (178.0 / 320 + (312.0 / 600 - 178.0 / 320) * k)
        foc = w * (345.0 / 320 + (470.0 / 360 - 345.0 / 320) * k)
    }
    private val s = w / 320f

    private class P(val x: Double, val y: Double)

    private fun pj(x: Double, y: Double, z: Double = 0.0): P {
        val vy = y - CAM_Y; val vz = z - CAM_Z
        val d = max(0.5, vy * FY + vz * FZ)
        return P(w / 2 + foc * x / d, cy - foc * (vy * -FZ + vz * FY) / d)
    }

    private val ops = ArrayList<Op>()
    private fun poly(p: List<P>, ink: Ink) {
        val a = FloatArray(p.size * 2)
        for ((i, q) in p.withIndex()) { a[i * 2] = q.x.toFloat(); a[i * 2 + 1] = q.y.toFloat() }
        ops.add(Op.Poly(a, ink))
    }

    private val n = f.branches.size
    /** 每個車道屬於哪一條岔路；標記不完整或對不起來就不用 */
    private val lane: List<Int>? = run {
        val t = f.lanes
        if (t.size < 2 || n != 2 || t.none { "left" in it || "right" in it }) return@run null
        val hasR = t.any { "right" in it }
        val g = t.map { x -> if ("right" in x && "through" !in x) 1 else if ("left" in x && "through" !in x) 0 else if (hasR) 0 else 1 }
        if (g != g.sorted() || g.toSet().size < 2) null else g
    }
    private val laneN = lane?.size ?: if (n == 2) 4 else if (n == 1) 3 else n
    private val per = if (lane != null) List(n) { i -> lane.count { it == i } } else List(n) { laneN / n }
    private val lw = min(1.7, 7.4 / laneN)
    private val total = laneN * lw
    private val center = DoubleArray(n)
    private val wide = DoubleArray(n)

    private class Curve(val x: DoubleArray, val y: DoubleArray)

    private fun curve(i: Int): Curve {
        val px = ArrayList<Double>(); val py = ArrayList<Double>()
        var y = Y0
        while (y < 0) { px.add(center[i]); py.add(y); y += 0.35 }
        var last = 0.0
        val g = f.branches[i].xy
        out@ for ((a, b) in g.zipWithNext()) {
            val m = max(1, (hypot(b[0] - a[0], b[1] - a[1]) / 2).toInt())
            for (k in 0..m) {
                val x = a[0] + (b[0] - a[0]) * k / m; val v = (a[1] + (b[1] - a[1]) * k / m) * 0.085
                if (v > Y1) break@out
                if (v < last) continue
                last = v
                val u = min(1.0, v / 9); val sm = u * u * (3 - 2 * u)
                px.add(center[i] + (if (x == 0.0) 1.0 else sign(x)) * 2.6 * (1 - exp(-abs(x) / 60)) * sm + (i - (n - 1) / 2.0) * (if (n == 2) 4.6 else 3.6) * sm)
                py.add(v)
            }
        }
        if (py.last() < Y1 - 1) {                       // 線形不夠長時順著最後的方向延伸
            val k = max(0, px.size - 8)
            var ex = px.last() - px[k]; var ey = py.last() - py[k]; val l = max(1e-6, hypot(ex, ey)); ex /= l; ey = max(ey / l, 0.5)
            val x0 = px.last(); val y0 = py.last(); var t = 0.4
            while (y0 + ey * t < Y1) { px.add(x0 + ex * t); py.add(y0 + ey * t); t += 0.4 }
        }
        val m = ((Y1 - Y0) / STEP).toInt()
        val yy = DoubleArray(m) { Y0 + it * STEP }
        val xx = DoubleArray(m); var j = 0
        for (k in 0 until m) {
            while (j < py.size - 2 && py[j + 1] < yy[k]) j++
            val d = py[j + 1] - py[j]
            val t = if (d < 1e-9) 0.0 else ((yy[k] - py[j]) / d).coerceIn(0.0, 1.0)
            xx[k] = px[j] + (px[j + 1] - px[j]) * t
        }
        val ker = DoubleArray(23) { 0.5 - 0.5 * cos(2 * PI * it / 22) }; val sum = ker.sum()
        return Curve(DoubleArray(m) { k -> var a = 0.0; for (q in ker.indices) a += ker[q] * xx[(k + q - 11).coerceIn(0, m - 1)]; a / sum }, yy)
    }

    /** 沿曲線往右偏移 o */
    private fun off(c: Curve, o: Double, z: Double, a: Int = 0, b: Int = c.x.size, mx: Double = 0.0, my: Double = 0.0): List<P> = (a until min(b, c.x.size)).map { i ->
        val p = max(0, i - 1); val q = min(c.x.size - 1, i + 1)
        val tx = c.x[q] - c.x[p]; val ty = c.y[q] - c.y[p]; val l = hypot(tx, ty)
        pj(c.x[i] + ty / l * o + mx, c.y[i] - tx / l * o + my, z)
    }

    private fun band(c: Curve, o0: Double, o1: Double, ink: Ink, z: Double = 0.0, a: Int = 0, b: Int = c.x.size, mx: Double = 0.0, my: Double = 0.0) =
        poly(off(c, o0, z, a, b, mx, my) + off(c, o1, z, a, b, mx, my).asReversed(), ink)

    fun build(): List<Op> {
        val W = w.toFloat(); val H = h.toFloat()
        val hz = pj(0.0, Y1).y.toFloat()
        ops.add(Op.Box(0f, 0f, W, H, 0f, Ink(0f, hz - 8, listOf(0f to rgb(0xA9C6E8), 1f to rgb(0xE4EDF7)))))
        ops.add(Op.Box(0f, hz, W, H - hz, 0f, Ink(hz, H, listOf(0f to rgb(0xE4EDF7), .25f to rgb(0xDDE4EC), 1f to rgb(0xCFD8E2)))))

        var a = -total / 2
        for (i in 0 until n) { center[i] = a + per[i] * lw / 2; wide[i] = per[i] * lw; a += wide[i] }
        val cs = List(n) { curve(it) }

        // 影子、路的側面
        for (i in 0 until n) for ((g, al) in listOf(1.0 to .05, .7 to .07, .4 to .09, .2 to .10))
            band(cs[i], -wide[i] / 2 - g, wide[i] / 2 + g, Ink((al * 255).toInt() shl 24), -1.1, mx = .35, my = -.25)
        for (i in 0 until n) for (o in listOf(-wide[i] / 2 - .18, wide[i] / 2 + .18))
            poly(off(cs[i], o, 0.0) + off(cs[i], o, -.95).asReversed(), Ink(rgb(0x9AA6B4)))

        // 路面與邊線
        val tar = Ink(hz, H, listOf(0f to rgb(0x77859A), .35f to rgb(0x4A5669), 1f to rgb(0x38424F)))
        for (i in 0 until n) {
            band(cs[i], -wide[i] / 2 - .18, wide[i] / 2 + .18, Ink(rgb(if (f.branches[i].main) 0xFFFFFF else 0xFF9A1F)))
            band(cs[i], -wide[i] / 2, wide[i] / 2, tar)
        }
        // 分岔前是同一片路面：蓋掉中間的邊線，改畫粗虛線
        for (i in 0 until n - 1) {
            val x = center[i] + wide[i] / 2
            poly(listOf(pj(x - .2, Y0), pj(x - .2, -1.0), pj(x + .2, -1.0), pj(x + .2, Y0)), tar)
            if (lane != null) {
                var y = Y0
                while (y < -1.4) { poly(listOf(pj(x - .09, y), pj(x + .09, y), pj(x + .09, y + .5), pj(x - .09, y + .5)), Ink(argb(.95, 0xFFFFFF))); y += .85 }
            }
        }
        if (mark in 0 until n) { guide(cs[mark], wide[mark], hz); way = cs[mark]; wayW = wide[mark] }
        if (lane != null) lanes(cs)

        // 遠處霧化
        ops.add(Op.Box(0f, hz - 8, W, 90 * s, 0f, Ink(hz - 6, hz + 40 * s, listOf(0f to argb(.9, 0xE4EDF7), 1f to argb(0.0, 0xE4EDF7)))))
        sign(cs)
        return ops
    }

    /** 綠色導引：只在和 Google 說法一致時鋪 */
    private fun guide(c: Curve, wd: Double, hz: Float) {
        val q0 = wd * .40
        band(c, -q0, q0, Ink(hz, h.toFloat(), listOf(0f to argb(.95, 0x4FE08F), 1f to argb(.95, 0x12B85C))))
    }

    private var way: Curve? = null
    private var wayW = 0.0
    /** 有綠色導引時才有會動的箭頭；build() 之後才知道 */
    val moving get() = way != null

    /**
     * 導引上會動的箭頭：一道亮光從近處往要走的方向跑。p 為 0～1，跑完一趟。
     * 疊在 build() 的圖上面，整張圖不必重畫。
     */
    fun arrows(p: Float): List<Op> {
        val c = way ?: return emptyList()
        val q0 = min(wayW * .40 * .66, .86); val from = if (lane != null) 1.2 else -2.4; val gap = 1.75; val m = ((Y1 - 8 - from) / gap).toInt()
        val at = p * ((13.0 - from) / gap + .6) - .3                      // 只跑到還看得清楚的地方，車機每一格都看得到亮光
        val out = ArrayList<Op>()
        for (k in 0 until m) {
            val y = from + k * gap; val i = ((y - Y0) / STEP).toInt()
            val b = exp(-(k - at) * (k - at) / 1.7)                       // 亮光經過時變亮、變大
            val far = 1 - ((y - 11) / 9).coerceIn(0.0, 1.0)               // 越遠越淡，融進遠處的霧
            val q = min(q0 * (.86 + .6 * b), wayW * .40); val d = q / q0
            val tx = c.x[i + 1] - c.x[i]; val ty = c.y[i + 1] - c.y[i]; val l = hypot(tx, ty)
            fun pt(u: Double, v: Double) = pj(c.x[i] + ty / l * u + tx / l * v, c.y[i] - tx / l * u + ty / l * v)
            val pts = listOf(pt(-q, 0.0), pt(0.0, .85 * d), pt(q, 0.0), pt(q, .62 * d), pt(0.0, 1.47 * d), pt(-q, .62 * d))
            val a = FloatArray(12); for ((j, z) in pts.withIndex()) { a[j * 2] = z.x.toFloat(); a[j * 2 + 1] = z.y.toFloat() }
            out.add(Op.Poly(a, Ink(argb((.26 + .74 * b) * far, 0xFFFFFF))))
        }
        return out
    }

    /** 車道虛線與路面箭頭：只在圖資有標記時畫 */
    private fun lanes(cs: List<Curve>) {
        val soft = Ink(argb(.8, 0xFFFFFF))
        for (i in 0 until n) for (j in 1 until per[i]) {
            val o = -wide[i] / 2 + j * lw
            for (k in 0 until cs[i].x.size - 6 step 12) band(cs[i], o - .055, o + .055, soft, 0.0, k, k + 6)
        }
        val white = Ink(rgb(0xFFFFFF)); val k = if (h > w * 1.3) 1.25 else 1.0; val q = min(1.0, lw / 1.5); val e = .15 * q
        for ((j, v) in f.lanes.withIndex()) {
            val x = -total / 2 + (j + .5) * lw; val y = if (h > w * 1.3) -2.6 else -2.3
            val d = if ("right" in v) 1.0 else if ("left" in v) -1.0 else 0.0
            val pts = if (d == 0.0) listOf(0.0 to -1.5 * k, 0.0 to 1.0 * k) else listOf(-.22 * q * d to -1.5 * k, -.22 * q * d to -.35 * k, .20 * q * d to .75 * k)
            for ((m, z) in pts.zipWithNext().withIndex()) {
                val (p0, p1) = z; val more = if (m < pts.size - 2) .12 else 0.0
                poly(listOf(pj(x + p0.first - e, y + p0.second), pj(x + p0.first + e, y + p0.second), pj(x + p1.first + e, y + p1.second + more), pj(x + p1.first - e, y + p1.second + more)), white)
            }
            val (tx, ty) = pts.last()
            val head = if (d == 0.0) listOf(-.44 * q to 0.0, .44 * q to 0.0, 0.0 to 1.35) else listOf(-.40 * q * d to .35, .36 * q * d to -.45, .36 * q * d to 1.15)
            poly(head.map { pj(x + tx + it.first, y + ty + it.second) }, white)
        }
    }

    /** 最上面一整塊綠色路牌：要走哪條路。尖角指著要走的那條路 */
    private fun sign(cs: List<Curve>) {
        val two = sign.toward.isNotEmpty(); val bh = (if (two) 96 else 70) * s; val x = 6 * s; val y = 6 * s; val sw = w - 12 * s
        val green = rgb(0x0F6B38); val white = rgb(0xFFFFFF)
        if (mark in 0 until n) {
            val c = cs[mark]; val e = c.x.size - 20
            val px = pj(c.x[e], c.y[e]).x.toFloat().coerceIn(x + 34 * s, x + sw - 34 * s)
            ops.add(Op.Poly(floatArrayOf(px - 17 * s, y + bh - 2 * s, px + 17 * s, y + bh - 2 * s, px, y + bh + 17 * s), Ink(white)))
            ops.add(Op.Poly(floatArrayOf(px - 12 * s, y + bh - 3 * s, px + 12 * s, y + bh - 3 * s, px, y + bh + 11 * s), Ink(green)))
        }
        ops.add(Op.Box(x, y, sw, bh, 14 * s, Ink(green), white, 3.4f * s))
        val cy = y + (if (two) 36 else 35) * s; val name = sign.name.ifEmpty { action.ifEmpty { "看路標" } }
        var at = x + 16 * s
        if (sign.no.isNotEmpty()) {
            val bw = (22 + 23 * sign.no.length) * s
            ops.add(Op.Box(at, cy - 24 * s, bw, 48 * s, 8 * s, Ink(white)))
            ops.add(Op.Num(sign.no, at + bw / 2, cy, bw - 12 * s, 40 * s, green, CardStyle.SIGN, 0)); at += bw + 12 * s
        }
        ops.add(Op.Num(name, at, cy, x + sw - 12 * s - at, 50 * s, white, CardStyle.SIGN, 1))
        if (two) ops.add(Op.Num("往 " + sign.toward, x + 16 * s, y + 77 * s, sw - 28 * s, 29 * s, white, CardStyle.SIGN, 1))
        // 目前這條路
        if (road.isNotEmpty() && lane == null) ops.add(Op.Pill(road, w / 2f, h - 42 * s, 36 * s, 23 * s))
    }

    /** 車機圖下緣：左邊還有幾公尺，右邊時速。每秒會變，疊在底圖上 */
    fun figures(meters: Int, speed: Int?): List<Op> {
        val back = rgb(0x141C28)
        return listOf(Op.Chip(CardModel.km(meters), 8 * s, h - 38 * s, 200 * s, 54 * s, if (meters <= 300) rgb(0xFFD23F) else rgb(0xFFFFFF), CardStyle.SIGN, 1, back),
            Op.Chip(speed?.toString() ?: "--", w - 8 * s, h - 33 * s, 92 * s, 40 * s, rgb(0xFFFFFF), CardStyle.SIGN, 2, back))
    }

    companion object {
        private const val CAM_Y = -14.2
        private const val CAM_Z = 9.0
        private const val Y0 = -10.5
        private const val Y1 = 27.0
        private const val STEP = 0.25
        private val LEN = sqrt((3.0 - CAM_Y) * (3.0 - CAM_Y) + CAM_Z * CAM_Z)
        private val FY = (3.0 - CAM_Y) / LEN
        private val FZ = -CAM_Z / LEN
        fun rgb(c: Int) = 0xFF000000.toInt() or c
        fun argb(a: Double, c: Int) = ((a * 255).toInt() shl 24) or c
    }
}
