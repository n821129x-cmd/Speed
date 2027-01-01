package tw.tcri.speedcam

import android.content.Context
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 全台國道、快速道路、市區高架與匝道的分岔（由 tools/build_forks.py 產生）。
 * 只描述前方的路長什麼樣、各通往哪裡，不說該走哪一條。
 */
class Fork(line: String) {
    /** xy：以分岔為原點、來路方向為正前方的公尺數（x 右、y 前） */
    class Branch(val main: Boolean, val name: String, val alts: List<String>, val exit: String, val xy: List<DoubleArray>) {
        val known get() = name != LOOK
        /** 路名牌上的字；主線出口把編號寫在前面，例如「10 大湳」 */
        val label get() = if (known && exit.isNotEmpty()) "$exit $name" else name
    }

    val id: String
    val lat: Double
    val lon: Double
    val heading: Double
    val freeway: Boolean
    /** 來路是匝道 */
    val ramp: Boolean
    val road: String
    /** 路面車道標記，由左到右；沒有資料時為空，不可自行假造 */
    val lanes: List<String>
    val branches: List<Branch>
    /** 來路：東、北方向的公尺數（相對分岔），由遠到近 */
    val ax: DoubleArray
    val ay: DoubleArray
    /** 每個點沿路到分岔的距離 */
    val togo: DoubleArray
    /** 150 公尺內還有別的分岔：Google 說的是哪一個分不清，不比對 */
    var crowded = false; internal set

    init {
        val v = line.split('\t')
        id = v[0]
        val c = v[0].split(',').map { it.toInt() }
        lat = c[0] / 1e5; lon = c[1] / 1e5; heading = c[2].toDouble()
        val f = v[1].toInt()
        freeway = f and 1 != 0; ramp = f and 4 != 0
        road = v[2]
        lanes = if (v[3].isEmpty()) emptyList() else v[3].split('|')
        val a = points(v[4])
        ax = DoubleArray(a.size) { a[it][0] }; ay = DoubleArray(a.size) { a[it][1] }
        togo = DoubleArray(a.size)
        for (i in a.size - 2 downTo 0) togo[i] = togo[i + 1] + hypot(ax[i + 1] - ax[i], ay[i + 1] - ay[i])
        val h = Math.toRadians(heading)
        branches = v.drop(5).map { b ->
            val q = b.split(';')
            Branch(q[0] == "M", q[1], q[2].split('/').filter { it.isNotEmpty() }, q[3],
                points(q[4]).map { (e, n) -> doubleArrayOf(e * cos(h) - n * sin(h), e * sin(h) + n * cos(h)) })
        }
    }

    private fun points(s: String): List<DoubleArray> {
        var y = 0; var x = 0
        val kx = 1.1132 * cos(Math.toRadians(lat))
        return s.split(' ').mapIndexed { i, p ->
            val k = p.indexOf(','); val a = p.substring(0, k).toInt(); val b = p.substring(k + 1).toInt()
            if (i == 0) { y = a; x = b } else { y += a; x += b }
            doubleArrayOf((x - lon * 1e5) * kx, (y - lat * 1e5) * 1.1132)
        }
    }

    /** 在來路上的位置 */
    class At(val fork: Fork, /** 離來路線形幾公尺 */ val off: Double, /** 沿路到分岔幾公尺 */ val left: Double, val lat: Double, val lon: Double, val heading: Double)

    /** 最近且走向一致的位置；heading 為 null 時不看走向 */
    fun locate(la: Double, lo: Double, h: Double?): At? {
        val kx = 111320 * cos(Math.toRadians(lat))
        val px = (lo - lon) * kx; val py = (la - lat) * 111320
        var best: At? = null
        for (i in 0 until ax.size - 1) {
            val ex = ax[i + 1] - ax[i]; val ey = ay[i + 1] - ay[i]
            val l2 = ex * ex + ey * ey
            if (l2 < 0.01) continue
            val t = min(1.0, max(0.0, ((px - ax[i]) * ex + (py - ay[i]) * ey) / l2))
            val qx = ax[i] + t * ex; val qy = ay[i] + t * ey
            val d = hypot(px - qx, py - qy)
            if (best != null && d >= best.off) continue
            val b = (Math.toDegrees(kotlin.math.atan2(ex, ey)) + 360) % 360
            if (h != null && Geo.angleDiff(b, h) > 30) continue
            best = At(this, d, togo[i] - t * (togo[i] - togo[i + 1]), lat + qy / 111320, lon + qx / kx, b)
        }
        return best
    }

    /** 換成以這個分岔為原點的座標（x 右、y 前） */
    private fun local(la: Double, lo: Double): DoubleArray {
        val e = (lo - lon) * 111320 * cos(Math.toRadians(lat)); val n = (la - lat) * 111320; val h = Math.toRadians(heading)
        return doubleArrayOf(e * cos(h) - n * sin(h), e * sin(h) + n * cos(h))
    }

    /** 這個點離每條岔路各幾公尺 */
    fun toBranches(la: Double, lo: Double): List<Double> {
        val p = local(la, lo)
        return branches.map { b -> b.xy.zipWithNext().minOf { (a, c) ->
            val ex = c[0] - a[0]; val ey = c[1] - a[1]
            val t = (((p[0] - a[0]) * ex + (p[1] - a[1]) * ey) / max(0.01, ex * ex + ey * ey)).coerceIn(0.0, 1.0)
            hypot(p[0] - a[0] - t * ex, p[1] - a[1] - t * ey)
        } }
    }

    /** 來路上，離分岔還有 d 公尺的那個點 */
    fun pointAt(d: Double): Pair<Double, Double> {
        val i = (0 until togo.size - 1).lastOrNull { togo[it] >= d } ?: 0
        val t = ((togo[i] - d) / max(0.01, togo[i] - togo[i + 1])).coerceIn(0.0, 1.0)
        return lat + (ay[i] + (ay[i + 1] - ay[i]) * t) / 111320 to lon + (ax[i] + (ax[i + 1] - ax[i]) * t) / (111320 * cos(Math.toRadians(lat)))
    }

    companion object {
        const val LOOK = "請看路標"
        /**
         * 圖資沒有這個路口時用的示意圖：直走的路，加一條往左或往右岔出去的路；左右不明就只畫一條直路。
         * 要走的是 branches 裡的 sketchMark
         */
        fun sketch(road: String, side: NavStep.Side?): Fork {
            val main = "M;$LOOK;;;0,0 400,0"
            fun out(k: Int) = "R;$LOOK;;;0,0 50,${3 * k} 45,${10 * k} 40,${24 * k} 40,${40 * k} 40,${60 * k} 60,${120 * k}"
            val b = when (side) { null -> listOf(main); NavStep.Side.LEFT -> listOf(out(-1), main); NavStep.Side.RIGHT -> listOf(main, out(1)) }
            return Fork("0,0,0\t0\t$road\t\t-900,0 900,0\t" + b.joinToString("\t"))
        }
        fun sketchMark(side: NavStep.Side?) = if (side == NavStep.Side.RIGHT) 1 else 0
    }
}

class ForkNet(text: String) {
    val forks: List<Fork> = text.lineSequence().filter { it.isNotBlank() }.map { Fork(it) }.toList()
    private val grid = HashMap<Long, LinkedHashSet<Int>>()

    init {
        for ((k, f) in forks.withIndex()) {
            val kx = 111320 * cos(Math.toRadians(f.lat))
            for (i in 0 until f.ax.size - 1) {
                val n = (hypot(f.ax[i + 1] - f.ax[i], f.ay[i + 1] - f.ay[i]) / 200).toInt() + 1
                for (s in 0..n) grid.getOrPut(key(f.lat + (f.ay[i] + (f.ay[i + 1] - f.ay[i]) * s / n) / 111320, f.lon + (f.ax[i] + (f.ax[i + 1] - f.ax[i]) * s / n) / kx, 0, 0)) { LinkedHashSet() }.add(k)
            }
        }
        for (f in forks) f.crowded = at(f.lat, f.lon).any { it !== f && it.id != f.id && Geo.distance(f.lat, f.lon, it.lat, it.lon) < 150 && Geo.angleDiff(f.heading, it.heading) < 60 }
    }

    private fun key(la: Double, lo: Double, dy: Int, dx: Int) = (Math.floor(la * 200).toLong() + dy) * 1_000_000L + Math.floor(lo * 200).toLong() + dx

    fun at(la: Double, lo: Double): List<Fork> {
        val out = LinkedHashSet<Int>()
        for (dy in -1..1) for (dx in -1..1) grid[key(la, lo, dy, dx)]?.let { out.addAll(it) }
        return out.map { forks[it] }
    }

    companion object {
        @Volatile private var one: ForkNet? = null
        private var loading = false
        fun get(ctx: Context): ForkNet? {
            if (one == null && !loading) {
                loading = true
                val app = ctx.applicationContext
                thread { val t0 = System.currentTimeMillis(); one = try { ForkNet(app.assets.open("forks.txt").use { it.readBytes() }.toString(Charsets.UTF_8)) } catch (e: Exception) { null }; android.util.Log.i("SpeedCam", "分岔圖資 ${one?.forks?.size} 個，${System.currentTimeMillis() - t0} 毫秒") }
            }
            return one
        }
    }
}

/**
 * 行車中決定現在要不要顯示交流道圖。只有 Google 導航要在這裡上、下交流道，匯入，靠左靠右，或在高架上轉彎時才顯示；
 * 沒開導航、或只是路過的交流道都不顯示。不確定時也不顯示：畫錯路比不畫更危險。
 */
class ForkTracker(private val forks: ForkNet, private val net: RoadNet) {
    var freewayFrom = 800
    var otherFrom = 400

    var fork: Fork? = null; private set
    /** 沿路到分岔的距離 */
    var left = 0; private set

    /** Google 導航要提示的下一步（已由 NavRoad.road 篩過）；seconds = 這則通知是幾秒前收到的 */
    var step: NavStep? = null
    var seconds = 0L

    private var want: String? = null
    private var last = 0L
    private var offSince = 0L

    fun reset() { fork = null; want = null; offSince = 0L; lostSince = 0L }

    /** Google 說的那個路口現在還有幾公尺；不是交流道或太久沒更新就回傳 null */
    private fun target(kmh: Double): Double? {
        val s = step ?: return null
        val d = s.meters ?: return null
        if (seconds > 60 || !s.important) return null
        return d - seconds * kmh / 3.6
    }
    private var lostSince = 0L

    /** Google 只寫路名，例如「辛亥路二段」：要和圖上的路名對得起來才算 */
    private fun roadOnly(s: NavStep) = (s.guess && s.place.isNotEmpty()) || s.action == NavStep.Action.AFTER

    fun update(f: Fix, on: RoadSense.On, level: AlertEngine.Level): Fork? {
        val gap = last != 0L && f.timeMs - last > 5000
        last = f.timeMs
        if (gap) reset()
        fork?.let { k ->
            val a = k.locate(f.lat, f.lon, null)
            if (a == null || a.off > 40) { if (offSince == 0L) offSince = f.timeMs } else offSince = 0L
            val beyond = a != null && a.left < 1 && Geo.distance(f.lat, f.lon, k.lat, k.lon) > 30
            // 導航關掉或改走別條：不留著舊圖。快到路口時 Google 會提早換成下一步，所以 150 公尺內照樣顯示到通過
            val goal = target(f.kmh)
            val gone = (a?.left ?: 0.0) > 150 && (goal == null || goal - a!!.left > (if (step?.guess == true) RAMP_M else SAME_M) + 100)
            if (gone) { if (lostSince == 0L) lostSince = f.timeMs } else lostSince = 0L
            if (beyond || (offSince != 0L && f.timeMs - offSince >= 3000) || (lostSince != 0L && f.timeMs - lostSince >= 5000)) reset()
            else { left = a?.left?.toInt() ?: left; return k }
        }
        val h = f.heading ?: return null
        val goal = target(f.kmh)
        val c = if (goal == null) null else find(f, h, on, level, goal)
        if (c == null) { want = null; return null }
        if (c.fork.id != want) { want = c.fork.id; return null }      // 連續兩次成立才顯示
        want = null; offSince = 0L
        fork = c.fork; left = c.left.toInt()
        return fork
    }

    private fun find(f: Fix, h: Double, on: RoadSense.On, level: AlertEngine.Level, goal: Double): Fork.At? {
        val hits = forks.at(f.lat, f.lon).mapNotNull { it.locate(f.lat, f.lon, h) }.filter {
            it.off <= 25 && it.left > 5 && it.left <= (if (it.fork.freeway && !it.fork.ramp) freewayFrom else otherFrom)
        }
        if (hits.isEmpty()) return null
        val s = step!!
        fun agree(a: Fork.At) = NavMatch.match(a.fork, a.left.toInt(), s, 0, check = false).result
        // 路名、出口編號、距離都和 Google 對得上，而且只有一個：旁邊有並行的路也不會弄錯
        if (level == AlertEngine.Level.AUTO || level == AlertEngine.Level.ALL) hits.filter { it.off <= 15 && (abs(it.left - goal) <= 150 || (s.guess && goal - it.left in 0.0..RAMP_M)) && agree(it) == NavMatch.Result.SAME }.singleOrNull()?.let { return if (settled(it, f, h)) it else null }
        // 上面還是平面：主線要確定在上面；匝道要明顯離平面道路較遠
        val ground = net.near(f.lat, f.lon, h, RoadNet.Kind.GROUND)?.dist ?: 99.0
        fun levelOk(a: Fork.At) = when {
            level == AlertEngine.Level.UP || on == RoadSense.On.EXPRESS -> true
            a.fork.ramp || on != RoadSense.On.GROUND -> ground - a.off >= 8
            else -> false
        }
        var ok = hits.filter { levelOk(it) }
        if (ok.isEmpty()) return null
        // 旁邊還有另一條高架或國道，GPS 分不出來：手動切過高架／平面才顯示
        val near = ok.minByOrNull { it.off }!!
        val twin = net.beside(f.lat, f.lon, h, near.lat, near.lon)
        val split = ok.any { apart(it, near) }
        if (level == AlertEngine.Level.AUTO || level == AlertEngine.Level.ALL) { if (twin < near.off + MARGIN || split) return null }
        else if (twin < 35 || split) {
            val high = level == AlertEngine.Level.UP
            ok = ok.filter { it.fork.road.contains("高架") == high }
            if (ok.isEmpty()) return null
            val n = ok.minByOrNull { it.off }!!
            if (ok.any { apart(it, n) }) return null
        }
        // 同一條路上可能連續有好幾個，要挑 Google 說的那一個：路名對得上的優先，再看距離
        val same = ok.filter { abs(it.left - goal) <= SAME_M }.map { it to agree(it) }
            .filter { it.second != NavMatch.Result.DIFFERENT }
        val named = same.filter { it.second == NavMatch.Result.SAME }.map { it.first }
        // 只寫路名時，要和圖上的路名對得起來才算；剛下交流道、前面只有一個岔路而且距離相符的例外
        if (named.isEmpty() && roadOnly(s) && !(s.action == NavStep.Action.AFTER && same.size == 1 && abs(same[0].first.left - goal) <= 80)) return null
        val c = (if (named.isNotEmpty()) named else same.map { it.first }).sortedBy { abs(it.left - goal) }.let { l ->
            // 兩個都可能、距離又差不多：分不出來就不畫
            if (named.isEmpty() && l.size > 1 && abs(l[1].left - goal) - abs(l[0].left - goal) < 60) null else l.firstOrNull()
        } ?: return null
        return if (settled(c, f, h)) c else null
    }

    /** 剛過前一個分岔時兩條路還貼在一起：要看得出走的是通往 c 的那一條，才顯示 c */
    private fun settled(c: Fork.At, f: Fix, h: Double): Boolean {
        for (p in forks.at(f.lat, f.lon)) {
            if (p === c.fork || Geo.angleDiff(p.heading, h) > 90) continue
            val a = c.fork.locate(p.lat, p.lon, null) ?: continue
            val since = a.left - c.left
            if (a.off > 6 || since <= 0 || since > 300) continue
            val (la, lo) = c.fork.pointAt(max(0.0, a.left - 150))
            val need = p.toBranches(la, lo); val mine = p.toBranches(f.lat, f.lon)
            val want = need.indexOf(need.min())
            if (mine.withIndex().any { (i, d) -> i != want && d < mine[want] + 9 }) return false
        }
        return true
    }

    companion object {
        /** 另一條路要比自己這條遠這麼多公尺才算分得清楚 */
        private const val MARGIN = 14.0
        /** Google 報的距離和圖資距離差多少以內，算同一個路口。Google 一公里以上只報到 0.1 公里 */
        private const val SAME_M = 200.0
        /** 只寫路名的出口，Google 的距離是到匝道盡頭的那條路，比分岔處遠一段匝道 */
        private const val RAMP_M = 700.0
    }

    /** 兩個位置在不同的路上（線形相距 7 公尺以上） */
    private fun apart(a: Fork.At, b: Fork.At) = Geo.distance(a.lat, a.lon, b.lat, b.lon) > 7
}
