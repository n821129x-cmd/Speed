package tw.tcri.speedcam

import android.content.Context
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 每支測速點來車方向約 1.1 公里的實際道路線形（tools/build_approach.py 由開放街圖產生）。
 * 路有彎的時候，測速點會偏離車頭方向，只看「是不是在正前方」要等車頭轉正才知道；
 * 有了線形就能直接判斷「我正在通往這支測速點的路上」，以及沿著路還有幾公尺。
 */
class Approach(text: String) {
    /** 「緯度,經度」×1e5 → 多條線形，每條為 緯度、經度 交錯，依行車方向，最後一點在測速點旁 */
    private val lines = HashMap<Long, List<IntArray>>()

    init {
        for (l in text.lineSequence()) {
            val t = l.split('\t'); if (t.size < 2) continue
            val k = t[0].split(',').map { it.toInt() }
            lines[key(k[0], k[1])] = t.drop(1).map { s ->
                val v = s.split(' ', ','); var y = 0; var x = 0
                IntArray(v.size) { i -> if (i % 2 == 0) { y += v[i].toInt(); y } else { x += v[i].toInt(); x } }
            }
        }
    }

    val size get() = lines.size
    private fun key(la: Int, lo: Int) = la * 100_000_000L + lo
    fun of(c: Cam): List<IntArray>? = lines[key((c.lat * 1e5).roundToInt(), (c.lon * 1e5).roundToInt())]

    /** 正在這支測速點的來車路線上時，回傳沿路還有幾公尺；不在上面回傳 null */
    fun left(c: Cam, lat: Double, lon: Double, heading: Double): Double? {
        val all = of(c) ?: return null
        val kx = 111_320 * cos(Math.toRadians(lat)) / 1e5; val ky = 1.1132
        val px = lon * 1e5; val py = lat * 1e5
        var best: Double? = null; var bestOff = OFF_M
        for (p in all) {
            var after = 0.0          // 這一段終點之後還有多長
            for (i in p.size - 4 downTo 0 step 2) {
                val ax = (p[i + 1] - px) * kx; val ay = (p[i] - py) * ky
                val ex = (p[i + 3] - p[i + 1]) * kx; val ey = (p[i + 2] - p[i]) * ky
                val len = hypot(ex, ey)
                if (len < 0.5) { after += len; continue }
                val raw = -(ax * ex + ay * ey) / (len * len)
                val t = raw.coerceIn(0.0, 1.0)
                val off = hypot(ax + ex * t, ay + ey * t)
                val past = i == p.size - 4 && raw * len > len + 5          // 已經過了測速點
                if (off < bestOff && !past && Geo.angleDiff(heading, Math.toDegrees(kotlin.math.atan2(ex, ey))) <= TURN) {
                    bestOff = off; best = after + len * (1 - t)
                }
                after += len
            }
        }
        return best
    }

    companion object {
        /** 離線形多遠以內算在這條路上：GPS 誤差加上路寬 */
        private const val OFF_M = 28.0
        private const val TURN = 50.0

        @Volatile private var one: Approach? = null
        private var loading = false
        /** 載入完成前回傳 null，此時只看車頭方向 */
        fun get(ctx: Context): Approach? {
            if (one == null && !loading) {
                loading = true
                val app = ctx.applicationContext
                thread { one = try { Approach(app.assets.open("approach.txt").use { it.readBytes() }.toString(Charsets.UTF_8)) } catch (e: Exception) { null } }
            }
            return one
        }
    }
}
