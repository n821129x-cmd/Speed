package tw.tcri.speedcam

import android.content.Context
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 國道、快速公路、市區高架的線形（由 tools/build_express.py 產生） */
class RoadNet(text: String) {

    class Near(val dist: Double, val bridge: Boolean, val freeway: Boolean)

    // 每段四個整數（起訖點，1e-5 度）與一個旗標
    private var seg = IntArray(4 * 24_000)
    private var flag = IntArray(24_000)
    private var n = 0
    private val grid = HashMap<Long, IntArray>()

    init {
        val cells = HashMap<Long, ArrayList<Int>>()
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val v = line.trim().split(' ')
            val f = v[0].toInt()
            var la = v[1].toInt(); var lo = v[2].toInt()
            var i = 3
            while (i + 1 < v.size) {
                val la2 = la + v[i].toInt(); val lo2 = lo + v[i + 1].toInt()
                if (n == flag.size) { flag = flag.copyOf(n * 2); seg = seg.copyOf(n * 8) }
                seg[n * 4] = la; seg[n * 4 + 1] = lo; seg[n * 4 + 2] = la2; seg[n * 4 + 3] = lo2; flag[n] = f
                // 長線段經過的每一格都登記
                val steps = max(1, max(kotlin.math.abs(la2 - la), kotlin.math.abs(lo2 - lo)) / 400 + 1)
                var prev = Long.MIN_VALUE
                for (s in 0..steps) {
                    val k = key(la + (la2 - la).toLong() * s / steps, lo + (lo2 - lo).toLong() * s / steps)
                    if (k != prev) { cells.getOrPut(k) { ArrayList() }.add(n); prev = k }
                }
                n++; la = la2; lo = lo2; i += 2
            }
        }
        for ((k, l) in cells) grid[k] = l.toIntArray()
    }

    val size get() = n

    private fun key(la: Long, lo: Long) = Math.floorDiv(la, 500L) * 1_000_000L + Math.floorDiv(lo, 500L)

    /** 最近的線段；heading 有值時只看走向一致（30 度內）的 */
    fun near(lat: Double, lon: Double, heading: Double?): Near? {
        val la0 = lat * 1e5; val lo0 = lon * 1e5
        val ky = 1.1132; val kx = 1.1132 * cos(Math.toRadians(lat))       // 1e-5 度 -> 公尺
        val cy = floor(la0).toLong(); val cx = floor(lo0).toLong()
        var best = 150.0; var bf = -1
        for (dy in -1..1) for (dx in -1..1) {
            val ids = grid[key(cy + dy * 500, cx + dx * 500)] ?: continue
            for (i in ids) {
                val ay = (seg[i * 4] - la0) * ky; val ax = (seg[i * 4 + 1] - lo0) * kx
                val by = (seg[i * 4 + 2] - la0) * ky; val bx = (seg[i * 4 + 3] - lo0) * kx
                val ex = bx - ax; val ey = by - ay
                val l2 = ex * ex + ey * ey
                if (l2 < 0.01) continue
                val t = min(1.0, max(0.0, -(ax * ex + ay * ey) / l2))
                val d = hypot(ax + t * ex, ay + t * ey)
                if (d >= best) continue
                if (heading != null) {
                    val h = (Math.toDegrees(kotlin.math.atan2(ex, ey)) + 360) % 360
                    var diff = Geo.angleDiff(h, heading)
                    if (flag[i] and 4 != 0) diff = min(diff, 180 - diff)
                    if (diff > 30) continue
                }
                best = d; bf = flag[i]
            }
        }
        return if (bf < 0) null else Near(best, bf and 1 != 0, bf and 2 != 0)
    }

    companion object {
        @Volatile private var one: RoadNet? = null
        private var loading = false
        /** 載入完成前回傳 null，此時只用車速判斷 */
        fun get(ctx: Context): RoadNet? {
            if (one == null && !loading) {
                loading = true
                val app = ctx.applicationContext
                thread { one = try { RoadNet(app.assets.open("express.txt").use { it.readBytes() }.toString(Charsets.UTF_8)) } catch (e: Exception) { null } }
            }
            return one
        }
    }
}

/**
 * 判斷現在在國道／快速道路，還是平面道路。
 * 用位置＋走向＋車速一起看，而且有記憶：
 *   貼著國道線形又開得夠快，就認定上了國道；之後塞車變慢也不會誤判成平面。
 *   離開線形一段時間，才認定回到平面。
 */
class RoadSense {
    enum class On(val label: String) { UNKNOWN("判斷中"), EXPRESS("國道／快速道路"), GROUND("平面道路") }

    var on = On.UNKNOWN; private set
    /** 目前貼著國道或快速道路的線形（可能在上面，也可能在下方或旁邊） */
    var beside = false; private set

    private var last = 0L
    private var fast = 0.0
    private var far = 0.0
    private var mean = 99.0

    fun reset() { on = On.UNKNOWN; beside = false; last = 0; fast = 0.0; far = 0.0; mean = 99.0 }

    fun update(f: Fix, net: RoadNet) {
        val dt = if (last == 0L) 0.0 else min(3.0, (f.timeMs - last) / 1000.0)
        last = f.timeMs
        val h = f.heading ?: return                 // 停等時維持原判斷
        val n = net.near(f.lat, f.lon, h)
        beside = n != null && n.dist <= 35
        if (n != null && n.dist <= 30) {
            mean = if (mean > 90) n.dist else mean * 0.75 + n.dist * 0.25
            // 平地上的國道旁不會有這麼近的平面道路，門檻可低；高架橋下、側車道容易混淆，要開得更快才算
            val need = if (n.freeway && !n.bridge && mean <= 15) 62.0 else 78.0
            fast = if (f.kmh >= need) fast + dt else max(0.0, fast - dt)
        } else { fast = 0.0; mean = 99.0 }
        far = if (n == null || n.dist > 60) far + dt else 0.0
        if (fast >= 5) on = On.EXPRESS
        else if (far >= 5) on = On.GROUND
    }
}
