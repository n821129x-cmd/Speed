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

    class Near(val dist: Double, private val flag: Int) {
        val bridge get() = flag and 1 != 0
        val freeway get() = flag and 2 != 0
        val rampUp get() = flag and 32 != 0
        val rampDown get() = flag and 64 != 0
    }

    /** 主線（國道、快速道路、市區高架）、匝道、旁邊或下方的平面道路 */
    enum class Kind { MAIN, RAMP, GROUND }
    private fun kind(f: Int) = if (f and 8 != 0) Kind.RAMP else if (f and 16 != 0) Kind.GROUND else Kind.MAIN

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
    fun near(lat: Double, lon: Double, heading: Double?, want: Kind = Kind.MAIN): Near? {
        val la0 = lat * 1e5; val lo0 = lon * 1e5
        val ky = 1.1132; val kx = 1.1132 * cos(Math.toRadians(lat))       // 1e-5 度 -> 公尺
        val cy = floor(la0).toLong(); val cx = floor(lo0).toLong()
        var best = 150.0; var bf = -1
        for (dy in -1..1) for (dx in -1..1) {
            val ids = grid[key(cy + dy * 500, cx + dx * 500)] ?: continue
            for (i in ids) {
                if (kind(flag[i]) != want) continue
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
        return if (bf < 0) null else Near(best, bf)
    }

    /** 走向一致、但和 (la, lo) 這個點相距 7 公尺以上的另一條主線或匝道，離目前位置多遠；沒有就回傳 999 */
    fun beside(lat: Double, lon: Double, heading: Double, la: Double, lo: Double): Double {
        val la0 = lat * 1e5; val lo0 = lon * 1e5
        val ky = 1.1132; val kx = 1.1132 * cos(Math.toRadians(lat))
        val mx = (lo * 1e5 - lo0) * kx; val my = (la * 1e5 - la0) * ky
        val cy = floor(la0).toLong(); val cx = floor(lo0).toLong()
        var best = 999.0
        for (dy in -1..1) for (dx in -1..1) for (i in grid[key(cy + dy * 500, cx + dx * 500)] ?: continue) {
            if (kind(flag[i]) == Kind.GROUND) continue
            val ay = (seg[i * 4] - la0) * ky; val ax = (seg[i * 4 + 1] - lo0) * kx
            val ey = (seg[i * 4 + 2] - la0) * ky - ay; val ex = (seg[i * 4 + 3] - lo0) * kx - ax
            val l2 = ex * ex + ey * ey
            if (l2 < 0.01) continue
            val t = min(1.0, max(0.0, -(ax * ex + ay * ey) / l2))
            val qx = ax + t * ex; val qy = ay + t * ey
            val d = hypot(qx, qy)
            if (d >= best || hypot(qx - mx, qy - my) < 7) continue
            var diff = Geo.angleDiff((Math.toDegrees(kotlin.math.atan2(ex, ey)) + 360) % 360, heading)
            if (flag[i] and 4 != 0) diff = min(diff, 180 - diff)
            if (diff <= 30) best = d
        }
        return best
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
 * 判斷現在在國道／快速道路／高架上，還是平面道路。以時速為主：
 *   附近有國道、快速道路或高架，而且開到 65 以上持續 4 秒 → 在上面；慢下來 → 平面。
 *   附近沒有這些路 → 不管多快都是平面。
 * 另外三種情況比時速更確定，用來修正：Google 導航寫明了、走過上下匝道、位置明顯偏向其中一條。
 * 確認在上面之後（靠這三種，或 68 以上開了 20 秒，平面道路有紅綠燈很難做到），塞車變慢也不會改判；
 * 還沒確認就慢下來 15 秒，改回平面。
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
    private var closer = 0.0        // 位置持續偏向高架的秒數
    private var lower = 0.0         // 位置持續偏向平面道路的秒數
    private var up = 0.0            // 沿上匝道走了幾公尺
    private var down = 0.0
    private var upAt = 0L           // 走完上匝道的時間
    private var navUp = 0.0
    private var navDown = 0.0
    private var stopped = 0.0
    private var slow = 0.0          // 時速 45 以下持續幾秒
    private var cruise = 0.0        // 在上面、68 以上累計幾秒
    private var ground = 0.0        // 位置偏向平面道路的累計秒數，消退得慢，不受一兩次飄移影響
    private var lean = 0.0          // 平面與高架的距離差，取約 8 秒平均；負的代表比較靠近平面道路
    /** 在上面是只靠時速判斷的，沒有匝道、導航或位置佐證 */
    var bySpeed = false; private set
    private var mixed = false       // 高架正下方就有平面道路，位置分不出來

    fun reset() {
        on = On.UNKNOWN; beside = false; last = 0; fast = 0.0; far = 0.0; mean = 99.0
        closer = 0.0; lower = 0.0; up = 0.0; down = 0.0; upAt = 0; navUp = 0.0; navDown = 0.0; stopped = 0.0; mixed = false; slow = 0.0; cruise = 0.0; ground = 0.0; lean = 0.0; bySpeed = false
    }

    /** nav：導航文字推得的位置；null = 沒導航或看不出來 */
    fun update(f: Fix, net: RoadNet, nav: On? = null) {
        val dt = if (last == 0L) 0.0 else min(3.0, (f.timeMs - last) / 1000.0)
        last = f.timeMs
        // 高架正下方停很久，多半是紅綠燈：放棄原判斷，改成兩層都提醒
        stopped = if (f.kmh < 3) stopped + dt else 0.0
        if (stopped >= 25 && mixed && on == On.EXPRESS && nav != On.EXPRESS) on = On.UNKNOWN
        slow = if (f.kmh < 45) slow + dt else 0.0
        if (nav != On.EXPRESS && ((on == On.EXPRESS && bySpeed && slow >= 15) || (on == On.UNKNOWN && slow >= 10))) { on = On.GROUND; fast = 0.0 }
        val h = f.heading ?: return                 // 停等時維持原判斷
        val n = net.near(f.lat, f.lon, h)
        val ramp = net.near(f.lat, f.lon, h, RoadNet.Kind.RAMP)
        val dm = n?.dist ?: 99.0
        val dr = ramp?.dist ?: 99.0
        val dg = net.near(f.lat, f.lon, h, RoadNet.Kind.GROUND)?.dist ?: 99.0
        val meters = f.kmh / 3.6 * dt
        beside = dm <= 35
        mixed = n != null && !n.freeway && dg <= dm + 10

        // 車速
        if (n != null && dm <= 30 && nav != On.GROUND) {
            mean = if (mean > 90) dm else mean * 0.75 + dm * 0.25
            // 位置明顯偏向旁邊的平面道路時，要開得更快才算在上面
            val need = if (ground >= 8) 999.0 else if (ground >= 3 || dg + 8 < dm) 78.0 else if (n.freeway && !n.bridge && mean <= 15) 62.0 else 65.0
            fast = if (f.kmh >= need) min(6.0, fast + dt) else max(0.0, fast - dt)
        } else { fast = 0.0; mean = 99.0 }

        // 位置：差距小於 GPS 誤差時不採計
        val lead = dg - dm
        val rate = when {
            dm > 15 || f.kmh < 30 -> -1.0
            lead >= 25 -> 1.0
            lead >= 18 -> 0.5
            lead >= 12 && f.kmh >= 58 -> 0.25
            lead >= 5 -> 0.0
            else -> -1.0
        }
        closer = (closer + rate * dt).coerceIn(0.0, 8.0)
        lower = if (dg <= 12 && lead <= -14) lower + dt else 0.0
        lean += ((dg - dm).coerceIn(-30.0, 30.0) - lean) * min(1.0, dt / 8)
        ground = (ground + when { dg <= 20 && lean <= -7 -> dt; dm + 5 <= dg -> -dt * 2; else -> -dt * 0.3 }).coerceIn(0.0, 14.0)
        cruise = if (on == On.EXPRESS && dm <= 30 && f.kmh >= 68 && ground < 3) cruise + dt else if (on != On.EXPRESS) 0.0 else cruise
        if (cruise >= 20) bySpeed = false

        // 匝道：要明顯比旁邊的平面道路和主線都近
        val onRamp = dr <= 12 && dr + 6 <= dg && dr + 5 <= dm
        if (onRamp && ramp!!.rampUp) { up += meters; if (up >= 60) upAt = f.timeMs } else if (!onRamp || ramp!!.rampDown) up = 0.0
        if (onRamp && ramp!!.rampDown) down += meters else if (!onRamp || ramp!!.rampUp) down = 0.0

        navUp = if (nav == On.EXPRESS && min(dm, dr) <= 45) navUp + dt else 0.0
        navDown = if (nav == On.GROUND && !(dm <= 15 && lead >= 14)) navDown + dt else 0.0

        far = if (n == null || dm > 60) far + dt else 0.0
        when {
            navUp >= 2 -> { on = On.EXPRESS; bySpeed = false; closer = 0.0 }
            navDown >= 3 && (dg <= 30 || dm > 30) -> { on = On.GROUND; fast = 0.0; closer = 0.0 }
            down >= 60 -> { if (on == On.EXPRESS) on = On.UNKNOWN; fast = 0.0; closer = 0.0; upAt = 0 }
            upAt != 0L && f.timeMs - upAt <= 15_000 && dm <= 15 -> { on = On.EXPRESS; bySpeed = false; upAt = 0 }
            far >= 5 -> { on = On.GROUND; closer = 0.0 }
            closer >= 8 -> { on = On.EXPRESS; bySpeed = false }
            ground >= 10 -> { on = On.GROUND; fast = 0.0 }
            fast >= 4 -> { if (on != On.EXPRESS) bySpeed = true; on = On.EXPRESS }
            lower >= 5 -> { on = On.GROUND; closer = 0.0 }
        }
    }
}
