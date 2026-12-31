package tw.tcri.speedcam

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.cos

class AlertEngineTest {

    private fun assets(): List<Cam> =
        CameraRepo.parse(File("src/main/assets/cameras.csv").readText().removePrefix("\uFEFF"))

    /** 沿折線以定速行駛，每秒一筆定位 */
    private fun drive(e: AlertEngine, pts: List<Pair<Double, Double>>, kmh: (Double) -> Double, t0: Long = 0L)
            : List<Triple<Double, DriveState, List<Alert>>> {
        val out = ArrayList<Triple<Double, DriveState, List<Alert>>>()
        var t = t0; var done = 0.0
        for ((a, b) in pts.zipWithNext()) {
            val len = Geo.distance(a.first, a.second, b.first, b.second)
            val h = Geo.bearing(a.first, a.second, b.first, b.second)
            var x = 0.0
            while (x < len) {
                val v = kmh(done + x)
                val f = Fix(t, a.first + (b.first - a.first) * x / len, a.second + (b.second - a.second) * x / len, v, h)
                val (s, al) = e.update(f)
                out.add(Triple(done + x, s, al))
                x += v / 3.6; t += 1000
            }
            done += len
        }
        return out
    }

    private fun move(p: Pair<Double, Double>, bearing: Double, m: Double): Pair<Double, Double> {
        val r = Math.toRadians(bearing)
        return p.first + m * cos(r) / 111195.0 to
                p.second + m * Math.sin(r) / (111195.0 * cos(Math.toRadians(p.first)))
    }

    private fun cam(kind: Kind, lat: Double, lon: Double, limit: Int?, b: Float?, id: String = "x",
                    end: Pair<Double, Double>? = null, len: Int? = null) =
        Cam(id, kind, "測試", lat, lon, limit, b, 65.0, end?.first, end?.second, len)

    @Test fun realDataLoads() {
        val c = assets()
        val n = c.groupingBy { it.kind }.eachCount()
        assertTrue("固定 $n", (n[Kind.FIXED] ?: 0) > 1500)
        assertTrue("區間 $n", (n[Kind.SECTION] ?: 0) > 60)
        assertTrue(c.none { it.name.contains("示範") })
        assertEquals(c.size, c.map { it.id }.toSet().size)
    }

    /** 對每一個真實測速點，從行進方向開過去都必須告警一次；反向開過去不可告警 */
    @Test fun everyRealCameraAlertsOnceInItsDirection() {
        val missed = ArrayList<String>(); val wrong = ArrayList<String>()
        for (c in assets()) {
            val h = (c.bearing ?: 0f).toDouble()
            val p = c.lat to c.lon
            val e = AlertEngine { _, _ -> listOf(c) }
            val v = (c.limit ?: 100).toDouble()
            val n = drive(e, listOf(move(p, h + 180, 1500.0), move(p, h, 300.0)), { v })
                .sumOf { r -> r.third.count { it is Alert.Approach } }
            if (n != 1) missed.add("${c.id} ${c.name} n=$n")
            if (c.bearing != null) {
                val back = AlertEngine { _, _ -> listOf(c) }
                val k = drive(back, listOf(move(p, h, 1500.0), move(p, h + 180, 300.0)), { v }).sumOf { it.third.size }
                if (k != 0) wrong.add(c.id)
            }
        }
        assertTrue("漏報 $missed", missed.isEmpty())
        assertTrue("對向誤報 $wrong", wrong.isEmpty())
    }

    @Test fun overspeedRepeatsUntilSlowDown() {
        val c = cam(Kind.FIXED, 24.0, 121.0, 60, 0f)
        val e = AlertEngine { _, _ -> listOf(c) }
        val start = move(24.0 to 121.0, 180.0, 1000.0)
        val r = drive(e, listOf(start, 24.0 to 121.0), { if (it < 850) 90.0 else 55.0 })
        val at = r.filter { it.third.any { a -> a is Alert.Overspeed } }.map { it.first }
        assertTrue(at.size >= 2)
        assertTrue(at.all { it < 850 })
        assertFalse(r.last().second.over)
    }

    @Test fun overspeedFollowsApproachWithinFiveSeconds() {
        val c = cam(Kind.FIXED, 24.0, 121.0, 110, 0f)
        val e = AlertEngine { _, _ -> listOf(c) }.apply { warnFixed = 500 }
        val r = drive(e, listOf(move(24.0 to 121.0, 180.0, 1500.0), 24.0 to 121.0), { 122.0 })
        val i = r.indexOfFirst { it.third.any { a -> a is Alert.Approach } }
        val j = r.indexOfFirst { it.third.any { a -> a is Alert.Overspeed } }
        assertTrue("$i $j", j - i in 3..5)
    }

    @Test fun parallelRoadIsIgnored() {
        val c = cam(Kind.FIXED, 24.0, 121.004, 60, null)   // 東側約 400 m 的平行道路
        val e = AlertEngine { _, _ -> listOf(c) }
        val r = drive(e, listOf(23.98 to 121.0, 24.02 to 121.0), { 50.0 })
        assertEquals(0, r.sumOf { it.third.size })
    }

    /** 旁邊或橫向道路的測速（偏離 150～350 公尺）不可以跳出來又消失 */
    @Test fun neighbourRoadCameraNeverFlashes() {
        for (side in listOf(150, 200, 280, 350)) for (s in listOf(-1, 1)) {
            val p = move(24.0 to 121.0, 90.0 * s, side.toDouble())
            val c = cam(Kind.FIXED, p.first, p.second, 50, null)
            val r = drive(AlertEngine { _, _ -> listOf(c) }.apply { warnFixed = 500 }, listOf(23.985 to 121.0, 24.015 to 121.0), { 55.0 })
            assertEquals("偏離 $side", 0, r.count { it.second.cam != null })
        }
    }

    /** GPS 飄移、方位亂跳、偶爾差很多時，同一支測速點只能出現一次，中間不可消失 */
    @Test fun noisyGpsDoesNotBlink() {
        val c = cam(Kind.FIXED, 24.0, 121.0, 60, 0f)
        for (seed in 1..40) {
            val rnd = java.util.Random(seed.toLong())
            val e = AlertEngine { _, _ -> listOf(c) }.apply { warnFixed = 500 }
            var t = 0L; var x = 0.0; var shows = 0; var on = false; var said = 0; var ex = 0.0
            val a = move(24.0 to 121.0, 180.0, 900.0)
            while (x < 890) {
                ex = ex * 0.9 + rnd.nextGaussian() * 4
                val p = move(move(a, 0.0, x), 90.0, ex)
                val h = (rnd.nextGaussian() * 8 + (if (rnd.nextInt(12) == 0) 75 else 0) + 360) % 360      // 偶爾整個偏掉
                val (s, al) = e.update(Fix(t, p.first, p.second, 60.0, h))
                said += al.count { it is Alert.Approach }
                if (s.cam != null && !on) shows++
                on = s.cam != null
                t += 1000; x += 60 / 3.6
            }
            assertEquals("seed $seed", 1, shows); assertEquals(1, said)
        }
    }

    /** 兩段提醒：第一段、第二段各一次；第二段可關閉；剛轉彎就很近時只提醒一次 */
    @Test fun twoStageWarning() {
        val c = cam(Kind.FIXED, 24.0, 121.0, 60, 0f)
        fun run(far: Int, near: Int?, from: Double) = drive(AlertEngine { _, _ -> listOf(c) }.apply { warnFixed = far; nearFixed = near },
            listOf(move(24.0 to 121.0, 180.0, from), 24.002 to 121.0), { 55.0 }).flatMap { it.third }.filter { it is Alert.Approach || it is Alert.Near }
        for ((far, near) in listOf(500 to 100, 500 to 300, 800 to 200, 1000 to 300)) {
            val a = run(far, near, far + 200.0)
            assertEquals(2, a.size)
            assertEquals(far.toDouble(), (a[0] as Alert.Approach).meters.toDouble(), 20.0)
            assertEquals(near.toDouble(), (a[1] as Alert.Near).meters.toDouble(), 20.0)
        }
        assertEquals(1, run(500, null, 700.0).size)
        // 第二段距離內 near 一直成立，通過就停；避車彎和停等時不成立
        val r = drive(AlertEngine { _, _ -> listOf(c) }.apply { warnFixed = 500; nearFixed = 200 }, listOf(move(24.0 to 121.0, 180.0, 700.0), 24.002 to 121.0), { 55.0 })
        assertTrue(r.filter { it.first in 505.0..695.0 }.all { it.second.near }); assertTrue(r.filter { it.first < 495 || it.first > 725 }.none { it.second.near })
        assertEquals("只有連續一段", 1, r.zipWithNext().count { (a, b) -> !a.second.near && b.second.near })
        val bay = c.copy(kind = Kind.BAY)
        assertTrue(drive(AlertEngine { _, _ -> listOf(bay) }.apply { nearFixed = 200 }, listOf(move(24.0 to 121.0, 180.0, 700.0), 24.0 to 121.0), { 55.0 }).none { it.second.near })
        assertTrue(drive(AlertEngine { _, _ -> listOf(c) }.apply { nearFixed = 200 }, listOf(move(24.0 to 121.0, 180.0, 700.0), 24.0 to 121.0), { if (it > 550) 8.0 else 55.0 }).filter { it.first > 556 }.none { it.second.near })
        assertEquals(1, run(500, 200, 150.0).size)
    }

    @Test fun sectionAverageAndAdvice() {
        val a = 24.0 to 120.5; val b = move(a, 0.0, 6000.0)
        val c = cam(Kind.SECTION, a.first, a.second, 90, 0f, end = b, len = 6000)
        val e = AlertEngine { _, _ -> listOf(c) }
        // 前半 110、後半 70：平均約 85.6，不超過 90
        val r = drive(e, listOf(move(a, 180.0, 1200.0), a, b, move(b, 0.0, 400.0)),
            { if (it < 1200 + 3000) 110.0 else 70.0 })
        val al = r.flatMap { it.third }
        assertEquals(1, al.count { it is Alert.SectionEnter })
        assertTrue(al.any { it is Alert.SectionOver })
        val exit = al.filterIsInstance<Alert.SectionExit>().single()
        assertTrue("avg ${exit.avg}", exit.avg in 83..88)
        val mid = r.last { it.first < 1200 + 2900 }.second.section!!
        assertTrue(mid.over)
        assertTrue("keep ${mid.keepBelow}", mid.keepBelow!! in 70..80)   // 理論值約 76
        assertNull(r.last().second.section)
    }

    /** 隧道內沒有 GPS：出隧道後仍以進出點計算平均 */
    @Test fun sectionSurvivesTunnelGap() {
        val a = 24.0 to 121.7; val b = move(a, 0.0, 4000.0)
        val c = cam(Kind.SECTION, a.first, a.second, 70, 0f, end = b, len = 4000)
        val e = AlertEngine { _, _ -> listOf(c) }
        drive(e, listOf(move(a, 180.0, 900.0), move(a, 0.0, 60.0)), { 80.0 })
        val t = ((900 + 60) / (80 / 3.6)).toLong() * 1000
        val gap = (3700 / (80 / 3.6)).toLong() * 1000        // 3.7 km 無訊號，時速 80
        val r = drive(e, listOf(move(a, 0.0, 3760.0), move(b, 0.0, 300.0)), { 80.0 }, t + gap)
        val exit = r.flatMap { it.third }.filterIsInstance<Alert.SectionExit>().single()
        assertTrue("avg ${exit.avg}", exit.avg in 77..83)
    }

    @Test fun leavingSectionEarlyCancelsIt() {
        val a = 24.0 to 120.5; val b = move(a, 0.0, 6000.0)
        val c = cam(Kind.SECTION, a.first, a.second, 90, 0f, end = b, len = 6000)
        val e = AlertEngine { _, _ -> listOf(c) }
        val mid = move(a, 0.0, 2000.0)
        val r = drive(e, listOf(move(a, 180.0, 500.0), mid, move(mid, 90.0, 3000.0)), { 60.0 })
        assertNull(r.last().second.section)
        assertEquals(0, r.flatMap { it.third }.count { it is Alert.SectionExit })
    }

    @Test fun baySwitchAndPriority() {
        val bay = cam(Kind.BAY, 24.0, 121.0, 110, 0f, "b")
        val fix = cam(Kind.FIXED, 24.001, 121.0, 110, 0f, "f")
        val off = AlertEngine { _, _ -> listOf(bay) }.apply { bayEnabled = false }
        val path = listOf(move(24.0 to 121.0, 180.0, 1500.0), 24.0 to 121.0)
        assertEquals(0, drive(off, path, { 100.0 }).sumOf { it.third.size })
        val both = drive(AlertEngine { _, _ -> listOf(bay, fix) }, path, { 100.0 })
        assertTrue(both.flatMap { it.third }.filterIsInstance<Alert.Approach>().first().cam.id in listOf("f", "b"))
        assertEquals(Kind.FIXED, both.last().second.cam!!.kind)
    }

    /** 全部區間以速限 +15 行駛：必須進入、警告、並在終點結束 */
    @Test fun everyRealSectionTracksToTheEnd() {
        val bad = ArrayList<String>()
        for (c in assets().filter { it.lengthM != null }) {
            val a = c.lat to c.lon; val b = c.endLat!! to c.endLon!!
            val straight = Geo.distance(a.first, a.second, b.first, b.second)
            if (c.lengthM!! / straight > 1.15) continue      // 山路無法用直線模擬
            val e = AlertEngine { _, _ -> listOf(c) }
            val h = c.bearing!!.toDouble()
            val v = c.limit!! + 15.0
            val r = drive(e, listOf(move(a, h + 180, 1200.0), a, b, move(b, Geo.bearing(a.first, a.second, b.first, b.second), 900.0)), { v })
            val al = r.flatMap { it.third }
            if (al.none { it is Alert.SectionEnter } || al.none { it is Alert.SectionExit }) bad.add("${c.id} ${c.name}")
        }
        assertTrue("$bad", bad.isEmpty())
    }

    @Test fun fixedWarnDistance() {
        val c = cam(Kind.FIXED, 24.0, 121.0, 100, 0f)
        for (m in listOf(300, 500, 1000)) {
            val e = AlertEngine { _, _ -> listOf(c) }.apply { warnFixed = m }
            val a = drive(e, listOf(move(24.0 to 121.0, 180.0, 1500.0), 24.0 to 121.0), { 95.0 })
                .flatMap { it.third }.filterIsInstance<Alert.Approach>().single()
            assertTrue("$m -> ${a.meters}", a.meters in (m - 30)..m)
        }
    }

    @Test fun elevatedOrGround() {
        val up = cam(Kind.FIXED, 24.0, 121.0, 100, 0f, "up").copy(road = Road.UP)
        val main = cam(Kind.FIXED, 24.0, 121.0, 100, 0f, "main").copy(road = Road.EXPRESS, stacked = true)
        val gnd = cam(Kind.FIXED, 24.0, 121.0, 50, 0f, "gnd").copy(road = Road.GROUND, stacked = true)
        fun heard(l: AlertEngine.Level, v: Double): Set<String> {
            val r = HashSet<String>()
            for (c in listOf(up, main, gnd)) {
                val e = AlertEngine { _, _ -> listOf(c) }.apply { level = l }
                if (drive(e, listOf(move(24.0 to 121.0, 180.0, 2000.0), 24.0 to 121.0), { v })
                        .flatMap { it.third }.any { it is Alert.Approach }) r.add(c.id)
            }
            return r
        }
        assertEquals(setOf("up", "main"), heard(AlertEngine.Level.AUTO, 95.0))
        assertEquals(setOf("gnd"), heard(AlertEngine.Level.AUTO, 45.0))
        assertEquals(setOf("up", "main", "gnd"), heard(AlertEngine.Level.AUTO, 65.0))   // 分不出來就都提醒
        assertEquals(setOf("up"), heard(AlertEngine.Level.UP, 95.0))
        for (v in listOf(45.0, 65.0, 95.0)) assertEquals(setOf("up", "main", "gnd"), heard(AlertEngine.Level.ALL, v))      // 全部：不管多快都提醒
        assertEquals(setOf("main", "gnd"), heard(AlertEngine.Level.GROUND, 95.0))
    }

    /** GPS 方位固定回報 0、或完全沒有方位時，仍要能提醒 */
    @Test fun badGpsBearingStillAlerts() {
        val c = cam(Kind.FIXED, 24.0, 121.0, 100, 180f)
        val a = move(24.0 to 121.0, 0.0, 1500.0)
        for (gps in listOf<Double?>(0.0, null, 180.0)) {
            val e = AlertEngine { _, _ -> listOf(c) }.apply { warnFixed = 500 }
            val h = HeadingFilter(); val v = 95.0; var n = 0; var t = 1000L; var x = 0.0
            while (x < 1500) {
                val p = move(a, 180.0, x)
                n += e.update(Fix(t, p.first, p.second, v, h.update(t, p.first, p.second, v, gps))).second.count { it is Alert.Approach }
                x += v / 3.6; t += 1000
            }
            assertEquals("gps=$gps", 1, n)
        }
    }

    private val roads by lazy { Approach(File("src/main/assets/approach.txt").readText()) }
    private val real by lazy { CameraRepo.parse(File("src/main/assets/cameras.csv").readText()) }

    /** 沿真實來車路線開到測速點；stopAt：剩幾公尺時停紅燈 40 秒。回傳 (第一次出現時沿路還有幾公尺, 停著時有沒有消失, 提醒次數) */
    private fun approach(id: String, line: Int, v: Double, stopAt: Double = -1.0): Triple<Int, Boolean, Int> {
        val c = real.first { it.id == id }; val a = roads.of(c)!![line]
        val p = (0 until a.size / 2).map { a[it * 2] / 1e5 to a[it * 2 + 1] / 1e5 }
        val total = p.zipWithNext().sumOf { (q, r) -> Geo.distance(q.first, q.second, r.first, r.second) }
        val e = AlertEngine { la, lo -> real.filter { kotlin.math.abs(it.lat - la) < .015 && kotlin.math.abs(it.lon - lo) < .015 } }.also { it.roads = roads; it.warnFixed = 500; it.nearFixed = 200; it.level = AlertEngine.Level.ALL }
        val h = HeadingFilter(); var t = 1000L; var m = 0.0; var first = -1; var lost = false; var n = 0; var stopped = false
        for ((q, r) in p.zipWithNext()) {
            val len = Geo.distance(q.first, q.second, r.first, r.second); var x = 0.0
            while (x < len) {
                val la = q.first + (r.first - q.first) * x / len; val lo = q.second + (r.second - q.second) * x / len
                fun fix(kmh: Double) = e.update(Fix(t, la, lo, kmh, h.update(t, la, lo, kmh, if (kmh > 0) Geo.bearing(q.first, q.second, r.first, r.second) else null))).also { t += 1000 }
                val (s, al) = fix(v); n += al.count { it is Alert.Approach && it.cam.id == id }
                if (s.cam?.id == id && first < 0) first = (total - m).toInt()
                if (!stopped && total - m < stopAt) { stopped = true; repeat(40) { if (fix(0.0).first.cam?.id != id) lost = true } }
                x += v / 3.6; m += v / 3.6
            }
        }
        return Triple(first, lost, n)
    }

    /** 路有彎時，不必等車頭轉正就要出現。這幾支以前要到 122～177 公尺才出現 */
    @Test fun curvedRoadIsNotLate() {
        for ((id, line) in listOf("F0038" to 0, "F0004" to 0, "F0022" to 0, "F0106" to 0)) {
            val (m, _, n) = approach(id, line, 50.0)
            assertTrue("$id 剩 $m 公尺才出現", m in 440..515); assertEquals(1, n)
        }
    }

    /** 興豐路 1176 號，兩個方向：設定 500 公尺就要在 500 公尺左右出現；停紅燈時不能消失，也不重複提醒 */
    @Test fun redLightKeepsCamera() {
        for (line in 0..1) {
            val (m, lost, n) = approach("F1643", line, 45.0, stopAt = 350.0)
            assertTrue("剩 $m 公尺才出現", m in 460..515); assertFalse("停紅燈時不能消失", lost); assertEquals(1, n)
        }
    }

    private val net by lazy { RoadNet(File("src/main/assets/express.txt").readText()) }

    /** 沿真實國道線形開：從 assets 的線段接出一條路 */
    private fun freeway(lat: Double, lon: Double, heading: Double, meters: Double): List<Pair<Double, Double>> {
        val segs = ArrayList<IntArray>()
        for (l in File("src/main/assets/express.txt").readLines()) {
            val v = l.split(' ').map { it.toInt() }
            if (v[0] and 2 == 0) continue
            var a = v[1]; var o = v[2]; var i = 3
            while (i + 1 < v.size) { segs.add(intArrayOf(a, o, a + v[i], o + v[i + 1])); a += v[i]; o += v[i + 1]; i += 2 }
        }
        fun h(s: IntArray) = Geo.bearing(s[0] / 1e5, s[1] / 1e5, s[2] / 1e5, s[3] / 1e5)
        var cur = segs.filter { Geo.angleDiff(h(it), heading) < 50 }
            .minByOrNull { Geo.distance(lat, lon, it[0] / 1e5, it[1] / 1e5) }!!
        val out = arrayListOf(cur[0] / 1e5 to cur[1] / 1e5, cur[2] / 1e5 to cur[3] / 1e5)
        var run = 0.0
        while (run < meters) {
            val nx = segs.filter { it[0] == cur[2] && it[1] == cur[3] }.minByOrNull { Geo.angleDiff(h(it), h(cur)) } ?: break
            cur = nx; out.add(cur[2] / 1e5 to cur[3] / 1e5)
            run += Geo.distance(cur[0] / 1e5, cur[1] / 1e5, cur[2] / 1e5, cur[3] / 1e5)
        }
        assertTrue("線形中斷 $run", run >= meters)
        return out
    }

    private fun grid(): (Double, Double) -> List<Cam> {
        val all = assets()
        return { la, lo -> all.filter { kotlin.math.abs(it.lat - la) < 0.011 && kotlin.math.abs(it.lon - lo) < 0.011 } }
    }

    /** 國3大溪交流道：在國道上不可提醒旁邊埔頂路、仁和路的 50 測速；塞車變慢也一樣 */
    @Test fun daxiFreewayIgnoresGroundCameras() {
        val near = grid()
        for (dir in listOf(222.0, 42.0)) {
            val start = if (dir > 180) 24.93 to 121.30 else 24.865 to 121.225
            val path = freeway(start.first, start.second, dir, 9000.0)
            val e = AlertEngine(near).apply { net = this@AlertEngineTest.net; warnFixed = 500 }
            val r = drive(e, path, { if (it in 4000.0..6500.0) 35.0 else 100.0 })
            val cams = r.flatMap { it.third }.filterIsInstance<Alert.Approach>().map { it.cam }
            assertTrue("$dir 國道測速應該要有 $cams", cams.any { it.road == Road.EXPRESS })
            assertTrue("$dir 不該出現平面 ${cams.filter { it.road == Road.GROUND }}", cams.none { it.road == Road.GROUND })
            assertEquals(RoadSense.On.EXPRESS, r.last().second.on)
        }
    }

    /** 同一段改走平面：埔頂路要提醒，國道的不提醒 */
    @Test fun daxiGroundIgnoresFreewayCameras() {
        val near = grid()
        val cam = assets().first { it.name.contains("埔頂路二段72號") }
        for (h in listOf(0.0, 90.0, 180.0, 270.0)) {
            val p = cam.lat to cam.lon
            val e = AlertEngine(near).apply { net = this@AlertEngineTest.net; warnFixed = 500 }
            val cams = drive(e, listOf(move(p, h + 180, 1500.0), move(p, h, 500.0)), { 50.0 })
                .flatMap { it.third }.filterIsInstance<Alert.Approach>().map { it.cam }
            assertTrue("$h 要提醒埔頂路 $cams", cams.any { it.id == cam.id })
            assertTrue("$h 不該出現國道 $cams", cams.none { it.road != Road.GROUND })
        }
    }

    /** 全台國道測速點：沿線形以速限行駛，全部都要提醒到 */
    @Test fun everyFreewayCameraStillAlertsWithRoadSense() {
        val missed = ArrayList<String>(); var n = 0; var skipped = 0
        for (c in assets().filter { it.kind == Kind.FIXED && it.name.startsWith("國道") && it.bearing != null }) {
            val back = move(c.lat to c.lon, c.bearing!!.toDouble() + 180, 1600.0)
            val path = try { freeway(back.first, back.second, c.bearing!!.toDouble(), 2600.0) } catch (e: AssertionError) { skipped++; continue }
            if (path.minOf { Geo.distance(it.first, it.second, c.lat, c.lon) } > 400) { skipped++; continue }
            n++
            val e = AlertEngine { _, _ -> listOf(c) }.apply { net = this@AlertEngineTest.net; warnFixed = 500 }
            val r = drive(e, path, { (c.limit ?: 100).toDouble() - 8 })
            if (r.flatMap { it.third }.none { it is Alert.Approach }) missed.add("${c.id} ${c.name}")
        }
        println("國道測速點模擬 $n 個，略過 $skipped，漏報 ${missed.size} $missed")
        assertTrue("模擬數量 $n", n > 100)
        assertTrue("漏報 $missed", missed.size <= 2)
    }

    @Test fun passedIsAnnouncedOnce() {
        val c = cam(Kind.FIXED, 24.0, 121.0, 60, 0f)
        val go = drive(AlertEngine { _, _ -> listOf(c) }, listOf(move(24.0 to 121.0, 180.0, 1000.0), move(24.0 to 121.0, 0.0, 500.0)), { 60.0 })
        val at = go.filter { it.third.any { a -> a is Alert.Passed } }
        assertEquals(1, at.size)
        assertTrue("${at[0].first}", at[0].first in 990.0..1060.0)
        val shown = go.count { it.second.passed != null }
        assertTrue("$shown", shown in 3..5)
        // 還沒到就轉走，不算通過
        val turn = move(24.0 to 121.0, 180.0, 150.0)
        val away = drive(AlertEngine { _, _ -> listOf(c) }, listOf(move(24.0 to 121.0, 180.0, 1000.0), turn, move(turn, 90.0, 900.0)), { 60.0 })
        assertEquals(0, away.sumOf { it.third.count { a -> a is Alert.Passed } })
    }

    @Test fun parseBearingText() {
        assertNull(CameraRepo.parseBearing("南北雙向"))
        assertEquals(180f, CameraRepo.parseBearing("北向南"))
        assertEquals(0f, CameraRepo.parseBearing("南往北"))
        assertEquals(90f, CameraRepo.parseBearing("往東"))
        assertEquals(0f, CameraRepo.parseBearing("北向"))
        assertNull(CameraRepo.parseBearing("往台北市"))
    }
}
