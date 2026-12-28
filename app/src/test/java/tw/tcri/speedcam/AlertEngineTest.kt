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

    @Test fun parseBearingText() {
        assertNull(CameraRepo.parseBearing("南北雙向"))
        assertEquals(180f, CameraRepo.parseBearing("北向南"))
        assertEquals(0f, CameraRepo.parseBearing("南往北"))
        assertEquals(90f, CameraRepo.parseBearing("往東"))
        assertEquals(0f, CameraRepo.parseBearing("北向"))
        assertNull(CameraRepo.parseBearing("往台北市"))
    }
}
