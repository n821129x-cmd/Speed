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
}
