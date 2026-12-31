package tw.tcri.speedcam

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 一筆 GPS 定位。heading 為 null 代表車速太低、方向不可信。 */
data class Fix(val timeMs: Long, val lat: Double, val lon: Double, val kmh: Double, val heading: Double?)

sealed class Alert {
    /** 接近固定式測速、區間起點或避車彎（每點一次） */
    data class Approach(val cam: Cam, val meters: Int) : Alert()
    /** 第二段提醒：更靠近測速點時再提醒一次（每點一次，避車彎不提醒） */
    data class Near(val cam: Cam, val meters: Int) : Alert()
    /** 瞬時超速（重複提醒） */
    data class Overspeed(val speed: Int, val limit: Int) : Alert()
    /** 已通過固定測速點 */
    data class Passed(val cam: Cam) : Alert()
    data class SectionEnter(val cam: Cam) : Alert()
    /** 區間平均已超過速限；keepBelow = 剩餘路段需維持的時速，null 表示已來不及拉回 */
    data class SectionOver(val avg: Int, val limit: Int, val keepBelow: Int?) : Alert()
    data class SectionExit(val avg: Int, val limit: Int?) : Alert()
}

data class SectionState(
    val cam: Cam,
    val avg: Double,
    val traveled: Double,
    val total: Double,
    val keepBelow: Int?
) {
    val remaining get() = max(0.0, total - traveled)
    val over get() = cam.limit != null && avg > cam.limit
}

data class DriveState(
    val speed: Int = 0,
    val cam: Cam? = null,
    val meters: Int = 0,
    val warnMeters: Int = 1,
    val over: Boolean = false,
    val limit: Int? = null,
    val section: SectionState? = null,
    /** 剛通過的測速點，顯示幾秒 */
    val passed: Cam? = null,
    /** 自動判斷目前在國道還是平面；null = 尚無線形資料 */
    val on: RoadSense.On? = null,
    /** 確定在國道、快速道路或高架上（走過匝道、位置明顯、導航寫明，或高速開了一陣子），不只是靠時速猜 */
    val sure: Boolean = false,
    /** 已進入第二段距離：提示音重複響到通過 */
    val near: Boolean = false
)

/**
 * 告警判斷核心。不依賴 Android，可直接跑單元測試。
 * near：回傳目前位置附近的測速點。
 */
class AlertEngine(private val near: (Double, Double) -> List<Cam>) {

    companion object {
        /** 超速容許值：吸收 GPS 誤差 */
        const val TOLERANCE_KMH = 3
        const val OVERSPEED_REPEAT_MS = 8_000L
        const val SECTION_REPEAT_MS = 20_000L
        const val MIN_WARN_M = 250.0
        const val MAX_WARN_M = 1000.0
        private const val ENTER_RADIUS_M = 45.0
        const val PASSED_SHOW_MS = 4_000L
        private const val HOLD_MS = 3_000L
        private const val ALONG_MS = 3_000L
        /** 首次出現時，容許偏離車頭方向的橫向距離：45 公尺＋距離的 6% */
        private const val SIDE_A = 45.0
        private const val SIDE_B = 0.06
        /** 很近時放寬：官方座標有些標在路旁幾十公尺外 */
        private const val NEAR_M = 160.0
        private const val NEAR_SIDE = 80.0
    }

    /** ALL：不分高架平面，前方有測速就提醒 */
    enum class Level(val label: String) { AUTO("自動"), UP("高架"), GROUND("平面"), ALL("全部") }

    var bayEnabled = true

    /** 提前幾公尺提醒；null = 依車速自動 */
    var warnFixed: Int? = null

    /** 第二段提醒的距離；null = 只提醒一段 */
    var nearFixed: Int? = null
    private val nearDone = HashSet<String>()
    private val firstAt = HashMap<String, Long>()

    /** 目前走高架還是平面；AUTO 由車速判斷 */
    var level = Level.AUTO
    private var fastSince = 0L

    /** 國道與快速道路線形；null = 尚未載入 */
    var net: RoadNet? = null
    /** 每支測速點來車方向的道路線形；null = 尚未載入，只看車頭方向 */
    var roads: Approach? = null
    /** 停紅燈時 GPS 沒有方向，沿用停下來之前的方向，已經顯示的測速點才不會消失 */
    private var held: Fix? = null
    /** 沿路還有幾公尺；短暫對不上線形時，用上一次的距離扣掉已走的路 */
    private class Along(var left: Double, var at: Long)
    private val along = HashMap<String, Along>()
    /** Google 導航文字推得的位置；null = 沒導航或看不出來 */
    var nav: RoadSense.On? = null
    private val sense = RoadSense()
    private val onNet = HashMap<String, Boolean>()

    // 通過測速點
    private var ahead: Cam? = null
    private var aheadMin = 0.0
    private var passed: Cam? = null
    private var passedAt = 0L

    private val alerted = HashMap<String, Cam>()
    private var lastOver = 0L
    private var overActive = false
    private var last: Fix? = null

    // 區間測速
    private var sec: Cam? = null
    private var secStart = 0L
    private var secDist = 0.0
    private var secOff = 0
    private var secLastWarn = 0L
    private val prevStartDist = HashMap<String, Double>()

    fun reset() {
        alerted.clear(); prevStartDist.clear(); nearDone.clear(); firstAt.clear()
        sec = null; last = null; overActive = false
        ahead = null; passed = null; sense.reset(); onNet.clear()
        tracks.clear(); shown = null; held = null; along.clear()
    }

    fun warnDistance(kmh: Double) = warnFixed?.toDouble() ?: min(MAX_WARN_M, max(MIN_WARN_M, kmh * 8.0))

    fun update(f: Fix): Pair<DriveState, List<Alert>> {
        val out = ArrayList<Alert>()
        val prev = last
        last = f
        val step = if (prev == null) 0.0 else Geo.distance(prev.lat, prev.lon, f.lat, f.lon)
        val speed = f.kmh.roundToInt()
        val warn = warnDistance(f.kmh)
        if (f.heading != null) held = f
        else if (held?.let { Geo.distance(it.lat, it.lon, f.lat, f.lon) > 40 } == true) held = null
        val h = f.heading ?: held?.heading

        if (f.kmh < 75) fastSince = f.timeMs
        net?.let { sense.update(f, it, nav) }

        val section = updateSection(f, prev, step, out)

        // 離開後重置，下次經過會再提醒
        alerted.entries.removeAll { (_, c) -> Geo.distance(f.lat, f.lon, c.lat, c.lon) > warn * 1.8 }
        nearDone.retainAll(alerted.keys); firstAt.keys.retainAll(alerted.keys)

        var best: Cam? = null
        var bestD = Double.MAX_VALUE
        val seen = HashSet<String>()
        for (c in near(f.lat, f.lon)) {
            if (c.kind == Kind.BAY && !bayEnabled) continue
            if (c.id == sec?.id) continue
            val level = levelOk(c, f)
            val direct = Geo.distance(f.lat, f.lon, c.lat, c.lon)
            if (level && c.kind == Kind.SECTION && sec == null) tryEnter(c, direct, f, out)
            if (direct > warn * 1.3) continue
            val road = along(c, f, h, step)
            if (!steady(c, direct, f, h, level, warn, road)) continue
            val d = road ?: direct
            seen.add(c.id)
            // 固定式與區間優先於避車彎；距離差不多時維持原本那一支，不跳來跳去
            val better = when {
                best == null -> true
                (best.kind == Kind.BAY) != (c.kind == Kind.BAY) -> best.kind == Kind.BAY
                else -> d - (if (c.id == shown) 30 else 0) < bestD - (if (best.id == shown) 30 else 0)
            }
            if (better) { best = c; bestD = d }
        }
        along.keys.retainAll { f.timeMs - along.getValue(it).at <= ALONG_MS }
        tracks.keys.retainAll { it in seen || f.timeMs - tracks.getValue(it).okAt <= HOLD_MS }
        shown = best?.id

        // 通過固定測速點：最近時在 45 公尺內，而且已經落到車尾後方
        ahead?.let { a ->
            val d = Geo.distance(f.lat, f.lon, a.lat, a.lon)
            aheadMin = min(aheadMin, d)
            val behind = f.heading != null && Geo.angleDiff(f.heading, Geo.bearing(f.lat, f.lon, a.lat, a.lon)) > 100
            if (behind && aheadMin <= 45 && d <= 150) {
                out.add(Alert.Passed(a)); passed = a; passedAt = f.timeMs; ahead = null
            } else if (behind || d > warn * 1.3) ahead = null      // 轉走了，沒有經過
        }
        if (best != null && best.kind == Kind.FIXED && best.id != ahead?.id && best.id != passed?.id) { ahead = best; aheadMin = bestD }
        if (passed != null && f.timeMs - passedAt >= PASSED_SHOW_MS) passed = null
        if (best != null && best.id == passed?.id) best = null       // 已經過了，不再提醒同一點

        // 車速太低（停等、GPS 漂移）不主動出聲
        var announced = false
        if (best != null && f.kmh > 15 && !alerted.containsKey(best.id)) {
            alerted[best.id] = best
            announced = true
            firstAt[best.id] = f.timeMs
            // 一出現就已經在第二段距離內（例如剛轉彎），只提醒這一次
            if (best.kind != Kind.BAY && nearFixed.let { it != null && bestD <= it }) nearDone.add(best.id)
            out.add(Alert.Approach(best, bestD.roundToInt()))
        } else if (best != null && f.kmh > 15 && best.kind != Kind.BAY && nearFixed.let { it != null && bestD <= it } && best.id !in nearDone) {
            nearDone.add(best.id)
            // 和第一段隔不到 4 秒就不重複
            if (f.timeMs - (firstAt[best.id] ?: 0L) >= 4000) {
                announced = true
                out.add(Alert.Near(best, bestD.roundToInt()))
            }
        }

        val activeSection = section ?: sec?.let { sectionState(f) }
        val limit = best?.limit ?: activeSection?.cam?.limit
        val instOver = limit != null && speed > limit + TOLERANCE_KMH
        if (instOver) {
            val repeat = if (best == null) SECTION_REPEAT_MS else OVERSPEED_REPEAT_MS
            if (announced) {
                lastOver = f.timeMs - repeat + 4000   // 先講完測速點，4 秒後接著警告超速
            } else if (!overActive || f.timeMs - lastOver >= repeat) {
                lastOver = f.timeMs
                out.add(Alert.Overspeed(speed, limit!!))
            }
        }
        overActive = instOver

        return DriveState(
            speed = speed,
            cam = best,
            meters = if (best == null) 0 else bestD.roundToInt(),
            warnMeters = warn.roundToInt(),
            over = instOver || activeSection?.over == true,
            limit = limit,
            section = activeSection,
            passed = if (best == null) passed else null,
            on = if (net == null) null else sense.on,
            sure = net != null && sense.on == RoadSense.On.EXPRESS && !sense.bySpeed,
            near = best != null && best.id in nearDone && f.kmh > 15
        ) to out
    }

    /**
     * 只提醒「自己這一層」的測速點。
     * 自動：有線形資料時由 RoadSense 判斷；在國道上略過所有平面道路的測速，在平面則略過國道的。
     *       沒有線形資料時退回只看車速。判斷不出來時兩層都提醒，寧可多提醒也不漏。
     */
    private fun levelOk(c: Cam, f: Fix): Boolean {
        val known = net != null
        val mapped = known && c.road != Road.GROUND && onNet.getOrPut(c.id) { (net!!.near(c.lat, c.lon, null)?.dist ?: 999.0) <= 40 }
        val express = known && sense.on == RoadSense.On.EXPRESS
        /** 國道、快速道路上的測速點：已在上面，或貼著線形且車速夠快 */
        fun expressOk() = if (mapped) express || (sense.beside && f.kmh >= min(65.0, (c.limit ?: 100) * 0.75)) else (c.limit ?: 100) < 80 || f.kmh >= 50
        return when (level) {
            Level.ALL -> true
            Level.UP -> c.road == Road.UP || (c.road == Road.EXPRESS && !c.stacked)
            Level.GROUND -> c.road == Road.GROUND || (c.road == Road.EXPRESS && expressOk())
            Level.AUTO -> when {
                c.road != Road.GROUND -> expressOk()
                // 只靠時速判斷在上面時，時速要比這支平面測速的速限快 10 以上才略過；已經顯示的再放寬，不會忽隱忽現
                express -> sense.bySpeed && f.kmh <= (c.limit ?: 50) + (if (tracks[c.id]?.on == true) 18 else 10)
                else -> known || !(c.stacked && (c.limit ?: 50) <= 60 && f.timeMs - fastSince >= 8000)
            }
        }
    }

    private class Track(val since: Long, var okAt: Long, var on: Boolean = false)
    private val tracks = HashMap<String, Track>()
    private var shown: String? = null

    /**
     * 要不要顯示這個測速點。分兩段，避免跳出來一下又消失：
     *   出現：要確定在自己這條路上（偏離車頭方向不多），而且連續兩次定位都成立。
     *   維持：放寬條件；短暫不成立（GPS 飄移、轉彎）先保留 3 秒，確定不是才收掉。
     */
    private fun steady(c: Cam, direct: Double, f: Fix, h: Double?, level: Boolean, warn: Double, road: Double?): Boolean {
        val t = tracks[c.id]
        val d = road ?: direct
        if (t != null && t.on) {
            if (level && (road != null || isAhead(c, d, f, h, loose = true))) { t.okAt = f.timeMs; return true }
            val behind = f.heading != null && Geo.angleDiff(f.heading, Geo.bearing(f.lat, f.lon, c.lat, c.lon)) > 100
            return !behind && f.timeMs - t.okAt <= HOLD_MS
        }
        // 進入提醒距離前兩秒就先開始確認，才不會因為要確認而晚提醒
        if (d > warn + f.kmh / 3.6 * 2.2 || !level || !(road != null || isAhead(c, d, f, h, loose = false))) { tracks.remove(c.id); return false }
        if (t == null) tracks[c.id] = Track(f.timeMs, f.timeMs) else t.okAt = f.timeMs
        val k = tracks.getValue(c.id)
        // 已經很近才看到（轉彎後）就不等第二次
        if (d > warn || (k.since == f.timeMs && d > 200)) return false
        k.on = true
        return true
    }

    /** 正開在通往這支測速點的路上時，沿路還有幾公尺；不在上面（或沒有線形）回傳 null，改看車頭方向 */
    private fun along(c: Cam, f: Fix, h: Double?, step: Double): Double? {
        val now = h?.let { roads?.left(c, f.lat, f.lon, it) }
        val a = along[c.id]
        if (now != null) { if (a == null) along[c.id] = Along(now, f.timeMs) else { a.left = now; a.at = f.timeMs }; return now }
        if (a == null || f.timeMs - a.at > ALONG_MS || tracks[c.id]?.on != true) return null
        a.left = max(0.0, a.left - step)
        return if (a.left > 0) a.left else null
    }

    /** 測速點在車頭前方，且取締方向與行進方向一致 */
    private fun isAhead(c: Cam, d: Double, f: Fix, heading: Double?, loose: Boolean): Boolean {
        val h = heading ?: return d < 150
        if (!directionOk(c, h)) return false
        if (d <= 30) return true
        val off = Geo.angleDiff(h, Geo.bearing(f.lat, f.lon, c.lat, c.lon))
        if (off > 60) return false
        // 橫向偏移大的是旁邊的平行道路或橫向道路
        return d * sin(Math.toRadians(off)) <=
                if (loose) 60 + 0.45 * d else max(SIDE_A + SIDE_B * d, if (d <= NEAR_M) NEAR_SIDE else 0.0)
    }

    private fun directionOk(c: Cam, h: Double) =
        c.bearing == null || Geo.angleDiff(h, c.bearing.toDouble()) <= c.tolerance

    // ---------- 區間平均速率 ----------

    private fun tryEnter(c: Cam, d: Double, f: Fix, out: MutableList<Alert>) {
        val before = prevStartDist.put(c.id, d)
        if (c.lengthM == null || f.kmh < 10) return
        val h = f.heading ?: return
        if (!directionOk(c, h)) return
        val passed = before != null && before <= 150 && d > before && d <= 200
        if (d <= ENTER_RADIUS_M || passed) {
            sec = c
            secStart = f.timeMs
            secDist = 0.0
            secOff = 0
            secLastWarn = f.timeMs
            prevStartDist.clear()
            out.add(Alert.SectionEnter(c))
        }
    }

    private fun sectionState(f: Fix): SectionState? {
        val c = sec ?: return null
        val total = c.lengthM!!.toDouble()
        val hours = (f.timeMs - secStart) / 3_600_000.0
        val avg = if (hours <= 0 || secDist < 50) f.kmh else secDist / 1000.0 / hours
        return SectionState(c, avg, min(secDist, total), total, keepBelow(c, hours, total))
    }

    /** 剩餘路段要維持多少時速以下，全程平均才不會超過速限 */
    private fun keepBelow(c: Cam, hours: Double, total: Double): Int? {
        val lim = c.limit ?: return null
        val remainKm = (total - secDist) / 1000.0
        if (remainKm <= 0.05) return null
        val remainH = total / 1000.0 / lim - hours
        if (remainH <= 0) return null
        val v = (remainKm / remainH).toInt()
        return if (v < 10) null else min(v, lim)
    }

    private fun updateSection(f: Fix, prev: Fix?, step: Double, out: MutableList<Alert>): SectionState? {
        val c = sec ?: return null
        if (prev == null) return null
        secDist += step
        val total = c.lengthM!!.toDouble()
        val st = sectionState(f)!!

        // 走完全長，或已到終點附近
        val toEnd = if (c.endLat != null && c.endLon != null) Geo.distance(f.lat, f.lon, c.endLat, c.endLon) else null
        val done = secDist >= total + 100 || (toEnd != null && toEnd <= 50 && secDist >= total * 0.8) ||
                (toEnd == null && secDist >= total)
        if (done) {
            sec = null
            out.add(Alert.SectionExit(st.avg.roundToInt(), c.limit))
            return null
        }
        // 中途離開：到終點的直線距離不可能大於剩餘路程
        val strayed = toEnd != null && toEnd > (total - secDist) + 350
        secOff = if (strayed) secOff + 1 else 0
        if (secOff >= 3 || f.timeMs - secStart > 3_600_000L) {
            sec = null
            return null
        }
        if (st.over && secDist > 200 && f.timeMs - secLastWarn >= SECTION_REPEAT_MS) {
            secLastWarn = f.timeMs
            out.add(Alert.SectionOver(st.avg.roundToInt(), c.limit!!, st.keepBelow))
        }
        return st
    }
}
