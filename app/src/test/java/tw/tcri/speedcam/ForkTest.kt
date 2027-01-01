package tw.tcri.speedcam

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot

/** 前方道路圖。案例取自「前方道路圖：邏輯說明」第 10 節 */
class ForkTest {
    private companion object {
        val forks = ForkNet(File("src/main/assets/forks.txt").readText())
        val roads = RoadNet(File("src/main/assets/express.txt").readText())
        val UP = RoadSense.On.EXPRESS
        val AUTO = AlertEngine.Level.AUTO
    }

    private fun at(la: Double, lo: Double, h: Int) = forks.at(la, lo).filter { Geo.distance(la, lo, it.lat, it.lon) < 15 }.minByOrNull { Geo.angleDiff(it.heading, h.toDouble()) }!!

    /** 沿來路開到分岔，再走第 pick 條岔路 */
    private fun path(f: Fork, pick: Int, after: Double = 300.0): List<Pair<Double, Double>> {
        val kx = 111320 * cos(Math.toRadians(f.lat)); val h = Math.toRadians(f.heading)
        val a = f.ax.indices.map { f.lat + f.ay[it] / 111320 to f.lon + f.ax[it] / kx }
        var d = 0.0; val b = ArrayList<Pair<Double, Double>>()
        for ((p, q) in f.branches[pick].xy.zipWithNext()) {
            d += hypot(q[0] - p[0], q[1] - p[1]); if (d > after) break
            b.add(f.lat + (q[1] * cos(h) - q[0] * Math.sin(h)) / 111320 to f.lon + (q[0] * cos(h) + q[1] * Math.sin(h)) / kx)
        }
        return a + b
    }

    /** Google 通知的樣子：距離一公里以上到 0.1 公里，以下到 50 公尺 */
    private fun says(f: Fork, pick: Int, la: Double, lo: Double): NavStep {
        val b = f.branches[pick]; val left = f.locate(la, lo, null)?.left ?: 0.0
        val d = if (left >= 1000) "%.1f 公里".format(left / 1000) else "${(left / 50).toInt() * 50} 公尺"
        return NavParser.parse(d, if (b.exit.isNotEmpty()) "${b.exit} 號出口 ${b.name}" else (if (pick == 0) "靠左" else "靠右") + if (b.known) " / ${b.name}" else "")!!
    }

    private fun drive(p: List<Pair<Double, Double>>, kmh: Double, on: RoadSense.On, level: AlertEngine.Level = AUTO, noise: Double = 0.0, seed: Long = 1, goal: Fork? = null, pick: Int = 0, step: ((Double, Double) -> NavStep?)? = null,
                      each: (Fork?, ForkTracker, Double, Double) -> Unit) {
        val t = ForkTracker(forks, roads); var ms = 0L; val r = Random(seed); var nx = 0.0; var ny = 0.0; var x = 0.0
        for ((a, b) in p.zipWithNext()) {
            val l = Geo.distance(a.first, a.second, b.first, b.second); val h = Geo.bearing(a.first, a.second, b.first, b.second)
            while (x < l) {
                nx = nx * .95 + r.nextGaussian() * noise; ny = ny * .95 + r.nextGaussian() * noise
                val la = a.first + (b.first - a.first) * x / l; val lo = a.second + (b.second - a.second) * x / l
                t.step = (step?.invoke(la, lo) ?: goal?.let { says(it, pick, la, lo) })?.let { NavRoad().road(it, on) }
                each(t.update(Fix(ms, la + ny / 111320, lo + nx / 101000, kmh, h), on, level), t, la, lo)
                ms += 1000; x += kmh / 3.6
            }
            x -= l
        }
    }

    @Test fun planCases() {
        fun check(la: Double, lo: Double, h: Int, road: String, names: String, lanes: String) {
            val f = at(la, lo, h)
            assertEquals(road, f.road); assertEquals(names, f.branches.joinToString("｜") { it.name })
            assertEquals(lanes, f.lanes.joinToString("") { if ("right" in it) "↗" else if ("left" in it) "↖" else "↑" })
        }
        check(24.95830, 121.32509, 358, "國道2號", "國道2號｜大湳", "↑↑↑↗")
        check(25.00213, 121.28325, 170, "國道2號", "國道2號｜南桃園", "↑↑↗↗")
        check(25.02348, 121.27874, 226, "國道1號", "國道1號｜機場系統", "↑↑↑↗↗")
        check(24.93957, 121.33035, 281, "國道3號", "國道3號｜鶯歌系統", "↑↑↑↗")
        check(25.07756, 121.50339, 78, "國道1號 汐五高架", "國道1號｜環北", "↑↑↑↗")
        check(24.97754, 121.22544, 47, "國道1號", "中山高｜五楊高架", "")
        check(24.94254, 121.32371, 187, "國道2號", "請看路標｜請看路標", "↖↖↗↗")
        check(24.95917, 121.32517, 0, "大湳", "請看路標｜請看路標", "")       // 不可沿用主線車道
        assertTrue(forks.forks.size > 1200)
        // 同一張圖上不可有兩個相同的路名
        for (f in forks.forks) { val n = f.branches.filter { it.known }.map { it.name }; assertEquals(f.id, n.size, n.toSet().size); assertTrue(f.branches.all { it.name.isNotBlank() }) }
    }

    @Test fun showsOnceThenHides() {
        val f = at(24.95830, 121.32509, 358)
        for (pick in 0..1) {
            var first = 0; val seen = ArrayList<String>(); var gone = 999.0
            drive(path(f, pick), 95.0, UP, goal = f, pick = pick) { k, t, la, lo ->
                if (k != null && k.id == f.id && first == 0) first = t.left
                val id = k?.id ?: "-"; if (seen.lastOrNull() != id) seen.add(id)
                if (k?.id != f.id && first > 0 && gone > 900) gone = Geo.distance(la, lo, f.lat, f.lon)
            }
            assertTrue("首次 $first", first in 700..800)
            assertEquals("只出現一次", 1, seen.count { it == f.id })
            assertTrue("過了 $gone 公尺收起", gone in 25.0..90.0)
        }
    }

    @Test fun notShownWhenNotOnThisRoad() {
        val f = at(24.95830, 121.32509, 358)
        drive(path(f, 0).reversed(), 95.0, UP, step = { _, _ -> NavParser.parse("300 公尺", "18 號出口 大湳") }) { k, _, _, _ -> assertNotEquals("對向", f.id, k?.id) }
        // 平面道路從下方橫越
        drive(listOf(24.9555 to 121.3200, 24.9555 to 121.3300), 50.0, RoadSense.On.GROUND, step = { _, _ -> NavParser.parse("300 公尺", "右轉") }) { k, _, _, _ -> assertNull(k) }
    }

    /** 國1 與五楊高架並行：自動分不出來時不畫，手動切換後才畫 */
    @Test fun parallelElevatedNeedsManualSwitch() {
        val f = forks.forks.first { it.road == "國道1號" && it.branches.any { b -> b.name == "內壢" } }
        fun shown(level: AlertEngine.Level): Boolean { var s = false; drive(path(f, 1), 95.0, UP, level, goal = f, pick = 1) { k, _, _, _ -> if (k?.id == f.id) s = true }; return s }
        assertTrue(shown(AlertEngine.Level.GROUND))
        assertFalse(shown(AlertEngine.Level.UP))
    }

    /** 全台分岔都沿來路開一遍（GPS 誤差約 5 公尺）：不可以畫成別條路的分岔 */
    @Test fun wholeCountryNeverWrongRoad() {
        var shown = 0; var wrong = 0; var all = 0
        for ((i, f) in forks.forks.withIndex()) {
            all++; var ok = false; var bad = false
            drive(path(f, 0, 0.0), if (f.freeway) 95.0 else 60.0, UP, noise = 1.6, seed = i.toLong(), goal = f, pick = f.branches.size - 1) { k, _, la, lo ->
                if (k != null) { if (k.id == f.id) ok = true; val a = k.locate(la, lo, null); if (a == null || (a.left > 20 && a.off > 7)) bad = true }
            }
            if (ok) shown++; if (bad) wrong++
        }
        println("ForkTest all=$all shown=$shown wrong=$wrong")
        assertTrue("wrong $wrong", wrong <= all * 0.01); assertTrue("shown $shown", shown >= all * 0.75)
    }

    /** 只在 Google 要在這裡上下交流道時才顯示；沒開導航、直行路過、Google 要去的是更前面的交流道，都不顯示 */
    @Test fun onlyWhenGoogleSaysSo() {
        val f = at(24.95830, 121.32509, 358); val p = path(f, 0)
        fun ids(on: RoadSense.On = UP, step: (Double, Double) -> NavStep?): Set<String> { val s = HashSet<String>(); drive(p, 95.0, on, step = step) { k, _, _, _ -> k?.let { s.add(it.id) } }; return s }
        assertEquals("沒開導航", emptySet<String>(), ids { _, _ -> null })
        assertEquals("直行", emptySet<String>(), ids { la, lo -> NavParser.parse(says(f, 0, la, lo).meters.let { "$it 公尺" }, "沿著國道2號繼續行駛") })
        assertEquals("還要再開 3 公里才下", emptySet<String>(), ids { la, lo -> NavParser.parse("%.1f 公里".format((says(f, 1, la, lo).meters!! + 3000) / 1000.0), "20 號出口 鶯歌") })
        assertEquals("要下大湳", setOf(f.id), ids { la, lo -> says(f, 1, la, lo) })
        assertEquals("高架上右轉", setOf(f.id), ids { la, lo -> NavParser.parse("${says(f, 1, la, lo).meters} 公尺", "右轉") })
        assertEquals("平面右轉", emptySet<String>(), ids(RoadSense.On.GROUND) { la, lo -> NavParser.parse("${says(f, 1, la, lo).meters} 公尺", "右轉") })
        // 開到一半關掉導航：5 秒內收掉
        var n = 0; var left = 0
        drive(p, 95.0, UP, step = { la, lo -> says(f, 1, la, lo).takeIf { it.meters!! > 500 } }) { k, t, _, _ -> if (k != null) { n++; left = t.left } }
        assertTrue("關掉導航後 $left", n > 3 && left in 330..500)
    }

    @Test fun googleCrossCheck() {
        fun f(a: String, b: String, ex: String = "", altA: String = "", altB: String = "") =
            Fork("2500000,12100000,0\t1\t國道2號\t\t-900,0 900,0".replace("-900,0 900,0", "2499000,12100000 1000,0") + "\tM;$a;$altA;;2500000,12100000 300,0\tR;$b;$altB;$ex;2500000,12100000 300,50")
        fun m(k: Fork, d: String, t: String, left: Int = 500, sec: Long = 1) = NavMatch.match(k, left, NavParser.parse(d, t), sec)
        val yg = f("國道2號", "國道3號")
        assertEquals(1, m(yg, "500 公尺", "福爾摩沙高速公路").branch)
        assertEquals(NavMatch.Result.SAME, m(yg, "500 公尺", "國道3號 / 新竹").result)
        assertEquals(NavMatch.Result.NONE, m(f("中正北路", "大湳"), "500 公尺", "中正路").result)
        assertEquals("用詞不同不可跳警告", NavMatch.Result.NONE, m(f("國道2號", "鶯歌系統"), "500 公尺", "福爾摩沙高速公路").result)
        assertEquals(NavMatch.Result.NONE, m(yg, "500 公尺", "正在重新規劃路線…").result)
        assertEquals(NavMatch.Result.NONE, m(yg, "500 公尺", "沿著國道2號繼續行駛").result)
        assertEquals("距離差太多", NavMatch.Result.NONE, m(yg, "4.9 公里", "國道3號").result)
        assertEquals("通知太舊", NavMatch.Result.NONE, m(yg, "500 公尺", "國道3號", 500, 20).result)
        val ex = f("國道2號", "大湳", "18")
        assertEquals(1, m(ex, "500 公尺", "18 大湳 號出口 / 桃園").branch)
        assertEquals("出口編號不同", NavMatch.Result.DIFFERENT, m(ex, "500 公尺", "20 鶯歌 號出口 / 台北").result)
        assertEquals("左右相反", NavMatch.Result.DIFFERENT, m(ex, "500 公尺", "靠左走 18 號出口").result)
    }

    /** 每一張圖都畫得出來，路名牌不超出畫面 */
    @Test fun everySceneBuilds() {
        for (f in forks.forks) for ((w, h) in listOf(320 to 320, 360 to 440)) for (o in ForkScene(f, w, h, 0, NavSign("18", "平鎮系統", "國道1號")).build()) {
            if (o is Op.Poly) assertTrue(f.id, o.pts.all { it.isFinite() })
            if (o is Op.Num) assertTrue(f.id, o.x in 0f..w.toFloat() && o.cy in 0f..h.toFloat())
        }
    }

    /** 路名牌：出口編號、要走的路、再往哪裡 */
    @Test fun signSaysWhichRoad() {
        fun sign(a: String, b: String, on: RoadSense.On = UP) = NavRoad().road(NavParser.parse(a, b)!!, on)!!.sign
        assertEquals(NavSign("18", "大湳", "桃園"), sign("600 公尺", "18 大湳 號出口 / 桃園"))
        assertEquals(NavSign("324", "大灣", "臺南"), sign("800 公尺", "324 號出口 大灣 / 臺南 / 180"))
        assertEquals(NavSign("18", "平鎮系統", "國道1號・新竹"), sign("4.9 公里", "18 平鎮系統 號出口 國道1號  / 新竹"))
        assertEquals(NavSign("", "國道1號", "台北"), sign("900 公尺", "國道1號 / 台北", RoadSense.On.GROUND))
        assertEquals(NavSign("", "國道2號", "桃園機場・大園"), sign("250 公尺", "靠左 國道2號 / 桃園機場 / 大園"))
        assertEquals(NavSign("", "辛亥路二段", ""), sign("400 公尺", "辛亥路二段"))
    }

    /** 平面道路的轉彎、靠左靠右都不提示；只有國道、快速道路、高架 */
    @Test fun nothingOnOrdinaryRoads() {
        fun road(b: String, on: RoadSense.On?) = NavRoad().road(NavParser.parse("200 公尺", b)!!, on)
        for (b in listOf("右轉走 介壽路二段", "靠左行駛", "靠右走 中正路", "介壽路二段", "在圓環走第 2 個出口", "沿著興豐路繼續行駛", "目的地在右側")) for (on in listOf(RoadSense.On.GROUND, RoadSense.On.UNKNOWN, null)) assertNull("$b $on", road(b, on))
        for (b in listOf("國道1號 / 台北", "靠右上國道2號", "台66線", "建國高架道路")) assertNotNull(b, road(b, RoadSense.On.GROUND))
        for (b in listOf("靠左行駛", "辛亥路二段", "18 大湳 號出口 / 桃園")) assertNotNull(b, road(b, UP))
    }

    /** 示意圖：圖資沒有的路口也有綠色導引和會動的箭頭；左右不明就不畫岔路 */
    @Test fun sketchHasMovingArrow() {
        for (side in listOf(null, NavStep.Side.LEFT, NavStep.Side.RIGHT)) for ((w, h) in listOf(320 to 320, 360 to 440)) {
            val k = Fork.sketch("國道1號", side); val p = RoadPic(k, 300, Fork.sketchMark(side), NavSign("", "國道2號"), "", "國道1號")
            assertEquals(side, p.side)
            val s = ForkScene(k, w, h, p.mark, p.sign); s.build(); assertTrue(s.moving)
            val x = s.arrows(.5f).map { (it as Op.Poly).pts.filterIndexed { i, _ -> i % 2 == 0 }.average() }
            if (side == null) assertTrue(x.all { kotlin.math.abs(it - w / 2) < 8 }) else assertTrue("$side ${x.last()}", (x[5] < w / 2) == (side == NavStep.Side.LEFT))
        }
    }

    /** 車機卡片兩種樣式的每個狀況都排得出來，而且不超出畫面 */
    @Test fun carCardStyles() {
        val cam = Cam("c", Kind.FIXED, "x", 0.0, 0.0, 110, null); val sec = cam.copy(kind = Kind.SECTION, lengthM = 8300)
        assertEquals("一出現時是滿的", 1.0, CardModel.of(DriveState(60, cam, 520, 500)).left, 1e-9)
        assertEquals(.4, CardModel.of(DriveState(60, cam, 200, 500)).left, 1e-9)
        val all = listOf(CardModel.idle(null, "等待 GPS"), CardModel.idle(128, "沒有測速"), CardModel.idle(0, "已停止", dim = true), CardModel.of(DriveState(9, cam.copy(limit = null), 1000, 1000)), CardModel.of(DriveState(188, cam, 1, 500, true, 110, near = true)),
            CardModel.of(DriveState(108, null, 0, 1, true, 90, SectionState(sec, 104.0, 100.0, 8300.0, null))), CardModel.of(DriveState(96, passed = cam)))
        for (st in CardStyle.values()) for (m in all) for (o in CardScene(m, st).build())
            if (o is Op.Num) { val x0 = if (o.align == 0) o.x - o.maxW / 2 else if (o.align == 1) o.x else o.x - o.maxW; assertTrue("${st.label} ${o.s}", x0 >= 8 && x0 + o.maxW <= 312 && o.cy - o.size / 2 >= 0 && o.cy + o.size / 2 <= 322) }
    }

    /** 箭頭圖看左右：自己畫的簡單箭頭（直線加箭尖），半透明的是不走的那條 */
    @Test fun arrowSide() {
        fun draw(vararg l: DoubleArray): FloatArray { val n = 40; val a = FloatArray(n * n)
            for (s in l) for (t in 0..200) { val x = s[0] + (s[2] - s[0]) * t / 200; val y = s[1] + (s[3] - s[1]) * t / 200
                for (dy in -2..2) for (dx in -2..2) { val k = (y * n + dy).toInt() * n + (x * n + dx).toInt(); if (k in a.indices) a[k] = maxOf(a[k], s[4].toFloat()) } }
            return a }
        fun l(vararg v: Double) = v
        val stem = l(.5, .9, .5, .55, 1.0)
        val right = arrayOf(l(.5, .55, .8, .2, 1.0), l(.6, .2, .8, .2, 1.0), l(.8, .2, .8, .4, 1.0)); val left = right.map { l(1 - it[0], it[1], 1 - it[2], it[3], 1.0) }.toTypedArray()
        assertEquals(NavStep.Side.RIGHT, ArrowShape.side(draw(stem, *right), 40)); assertEquals(NavStep.Side.LEFT, ArrowShape.side(draw(stem, *left), 40))
        assertEquals("不走的那條是半透明的", NavStep.Side.RIGHT, ArrowShape.side(draw(stem, *right, l(.5, .55, .2, .2, .5)), 40))
        assertNull("直走", ArrowShape.side(draw(l(.5, .9, .5, .15, 1.0), l(.5, .15, .3, .35, 1.0), l(.5, .15, .7, .35, 1.0)), 40))
        assertNull("兩條匯成一條", ArrowShape.side(draw(l(.25, .9, .5, .55, 1.0), l(.75, .9, .5, .55, 1.0), l(.5, .55, .5, .15, 1.0)), 40))
        assertNull("空白", ArrowShape.side(FloatArray(1600), 40))
    }
}
