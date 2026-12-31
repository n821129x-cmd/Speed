package tw.tcri.speedcam

import org.junit.Assert.*
import org.junit.Test
import tw.tcri.speedcam.NavStep.Action.*
import tw.tcri.speedcam.NavStep.Side.*

/** realNotifications 為實際錄到的通知，其餘為推測格式 */
class NavParserTest {
    private fun p(a: String, b: String?) = NavParser.parse(a, b)!!

    @Test fun realNotifications() {
        val s = p("4.6 公里", "324 號出口 Dawan / Tainan  / 180")
        assertEquals(4600, s.meters); assertEquals(EXIT, s.action); assertNull(s.side)
        assertEquals("324 號出口 Dawan、Tainan、180", s.place)
        assertEquals("324 號出口，大灣，臺南", p("800 公尺", "324 號出口 大灣 / 臺南 / 180").spokenPlace)
        assertEquals("前方 800 公尺，下交流道，324 號出口，大灣，臺南", NavAnnouncer().next(p("800 公尺", "324 號出口 大灣 / 臺南 / 180")))
        val c = p("13 公里", "沿著國道1號繼續行駛")
        assertEquals(OTHER, c.action); assertEquals("國道1號", c.place); assertEquals("繼續直行", c.instruction); assertFalse(c.important)
        assertNull(p("", "國道1號").meters)
    }

    @Test fun exits() {
        val s = p("800 公尺", "靠右下交流道，前往五股交流道")
        assertEquals(800, s.meters); assertEquals(EXIT, s.action); assertEquals(RIGHT, s.side)
        assertEquals("五股交流道", s.place); assertEquals("靠右 下交流道", s.instruction)
        assertEquals(1500, p("1.5 公里 · 從出口 49 駛出", "往機場").meters)
        assertEquals(EXIT, p("1.5 公里 · 從出口 49 駛出", "往機場").action)
    }

    @Test fun unknownSideIsNotGuessed() {
        val s = p("500 公尺", "下交流道")
        assertEquals(EXIT, s.action); assertNull(s.side); assertEquals("下交流道", s.instruction)
        assertNull(p("500 公尺", "靠左或靠右").side)
    }

    @Test fun roundaboutExitIsNotInterchange() {
        val s = p("200 公尺", "在圓環走第 2 個出口")
        assertFalse(s.important); assertNull(s.side)
    }

    @Test fun others() {
        assertEquals(FORK, p("300 公尺", "靠左行駛").action)
        assertEquals(RAMP, p("1 公里", "走匝道上國道1號").action)
        val t = p("50 公尺", "右轉走中正路"); assertEquals(TURN, t.action); assertFalse(t.important); assertEquals("右轉", t.instruction)
        assertEquals(EXIT, p("2.0 km", "Take exit 49 on the right").action)
        assertEquals(RIGHT, p("2.0 km", "Take exit 49 on the right").side)
        assertNull(NavParser.parse(null, ""))
        assertNull(p("繼續直行", "預計 12:30 抵達・剩 35 公里").meters)   // 總里程不可當成下一步距離
        assertEquals(12000, p("12 公里", "繼續走國道3號").meters)
    }

    @Test fun threeStageVoice() {
        val a = NavAnnouncer()
        fun s(d: Int) = NavStep(d, EXIT, RIGHT, "五股交流道", "靠右下五股交流道")
        val out = listOf(3000, 2000, 1500, 900, 800, 600, 300, 100).mapNotNull { d -> a.next(s(d))?.let { d to it } }
        assertEquals(listOf(2000, 800, 300), out.map { it.first })
        assertEquals("前方 2 公里，靠右，下交流道，五股交流道", out[0].second)
        assertEquals("靠右，下交流道，五股交流道", out[2].second)
        val b = NavAnnouncer()
        assertEquals(listOf(700, 300), listOf(700, 650, 300).filter { b.next(s(it)) != null })
    }

    /** 2026-12-29 實際錄到的文字 */
    @Test fun recordedRampTexts() {
        fun p(d: String, t: String, up: Boolean = false) = NavParser.parse(d, t, up)!!
        val a = p("900 公尺", "國道1號")
        assertEquals("上國道1號", a.instruction); assertTrue(a.important)
        assertEquals("上高架", p("300 公尺", "建國高架道路").instruction)
        assertEquals("上國道", p("450 公尺", "福爾摩沙高速公路").instruction)
        assertEquals("接國道1號", p("250 公尺", "國道1號  / 新竹", true).instruction)
        assertEquals("新竹", p("250 公尺", "國道1號  / 新竹", true).spokenPlace)
        val e = p("4.9 公里", "18 平鎮系統 號出口 國道1號  / 新竹")
        assertEquals(NavStep.Action.EXIT, e.action); assertTrue(e.place.startsWith("18 號平鎮系統出口"))
        assertFalse(p("0 公尺", "國道1號").important)
        assertFalse(p("8.2 公里", "沿著台66線繼續行駛").important)
        for (t in listOf("台4線 春日路", "建國北路二段", "民族陸橋", "桃3鄉道 南山路一段")) assertFalse(t, p("800 公尺", t).important)
        assertEquals("前方 900 公尺，上國道1號".replace("900", "800"), NavAnnouncer().next(p("800 公尺", "國道1號")))
    }

    /** 重播 2026-12-29 錄到的台66→國1（真實導航文字＋軌跡）：在上面要認得，下來後不能還當作在上面 */
    @Test fun replayTai66WithRealGuidance() {
        val net = RoadNet(java.io.File("src/main/assets/express.txt").readText())
        val dir = "src/test/resources/nav/daxi-tai66"
        val nav = java.io.File("$dir.nav.txt").readLines().mapNotNull { Regex("(\\d+)-(\\d+) (\\d+):(\\d+):(\\d+) 標題=(.*?)｜內文=(.*?)｜").find(it)?.groupValues }.map { g ->
            java.time.LocalDateTime.of(2026, g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt()).toEpochSecond(java.time.ZoneOffset.UTC) to NavParser.parse(g[6], g[7]) }
        val track = java.io.File("$dir.track.txt").readLines().map { l -> l.split(' ').map { it.toDouble() } }
        assertTrue(nav.size > 20 && track.size > 800)
        val sense = RoadSense(); val road = NavRoad(); var k = 0; var up = 0; var hit = 0; var flat = 0; var wrong = 0
        for ((i, p) in track.withIndex()) {
            while (k < nav.size && nav[k].first <= p[0].toLong()) road.next(nav[k++].second)
            val q = track[minOf(i + 1, track.size - 1)]; val h = Geo.bearing(p[1], p[2], q[1], q[2])
            sense.update(Fix(p[0].toLong() * 1000, p[1], p[2], p[3], h), net, road.on)
            val m = net.near(p[1], p[2], h)?.dist ?: 99.0; val g = net.near(p[1], p[2], h, RoadNet.Kind.GROUND)?.dist ?: 99.0
            val r = net.near(p[1], p[2], h, RoadNet.Kind.RAMP)?.dist ?: 99.0
            if (m < 3.5 && m < g) { up++; if (sense.on == RoadSense.On.EXPRESS) hit++ }
            else if (r > 3.5) { flat++; if (sense.on == RoadSense.On.EXPRESS) wrong++ }
        }
        assertTrue("在上面 $hit/$up", hit >= up * 0.97); assertTrue("誤判 $wrong/$flat", wrong <= flat * 0.03)
    }

    /** 重播真實導航，把「在高架上只寫路名」的出口也找出來；回傳 提醒時的內容 */
    private fun prompts(name: String): List<String> {
        val net = RoadNet(java.io.File("src/main/assets/express.txt").readText()); val dir = "src/test/resources/nav/$name"
        val nav = java.io.File("$dir.nav.txt").readLines().mapNotNull { Regex("(\\d+)-(\\d+) (\\d+):(\\d+):(\\d+) 標題=(.*?)｜內文=(.*?)｜").find(it)?.groupValues }.map { g ->
            java.time.LocalDateTime.of(2026, g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt()).toEpochSecond(java.time.ZoneOffset.UTC) to NavParser.parse(g[6], g[7]) }
        val track = java.io.File("$dir.track.txt").readLines().map { l -> l.split(' ').map { it.toDouble() } }
        val sense = RoadSense(); val road = NavRoad(); val voice = NavAnnouncer(); var k = 0; val out = ArrayList<String>()
        for ((i, p) in track.withIndex()) {
            val on = if (sense.bySpeed) null else sense.on
            while (k < nav.size && nav[k].first <= p[0].toLong()) { val n = nav[k++].second; road.next(n, on); n?.let { voice.next(road.real(it, on)) }?.let { out.add("${sense.on.label}｜$it") } }
            val q = track[minOf(i + 1, track.size - 1)]
            sense.update(Fix(p[0].toLong() * 1000, p[1], p[2], p[3], Geo.bearing(p[1], p[2], q[1], q[2])), net, road.on)
        }
        return out
    }

    @Test fun exitsWithRoadNameOnly() {
        val a = prompts("taipei-jianguo"); val b = prompts("daxi-tai66"); val c = prompts("bade-guodao2")
        assertTrue("從高架下辛亥路要提醒 $a", a.any { it.endsWith("前方 2 公里，下交流道，辛亥路二段") } && a.any { it.endsWith("｜下交流道，辛亥路二段") })
        assertTrue("下去之後的路口不算交流道 $b", b.none { "新屋" in it || "青年路" in it } && b.any { "幼獅" in it })
        assertTrue("平面道路不可以說下交流道 $c", c.none { "下交流道" in it })
    }

    @Test fun pickOtherFieldsWhenTitleIsEmpty() {
        assertEquals("700 公尺" to "國道1號", NavParser.pick("700 公尺", "國道1號", emptyList()))
        // Android 17 實際案例：只剩抵達時間
        assertNull(NavParser.pick(null, null, listOf("22 分鐘 · 18 公里 · 預計到達時間：下午10:05 (GMT+8)")))
        assertNull(NavParser.pick("", " ", listOf(null, "")))
        assertEquals("700 公尺" to "靠右下交流道", NavParser.pick(null, null, listOf("靠右下交流道", "700 公尺", "22 分鐘")))
        assertEquals(null to "正在重新規劃路線…", NavParser.pick("", "正在重新規劃路線…", emptyList()))
    }
}
