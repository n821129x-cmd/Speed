package tw.tcri.speedcam

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 把車機小卡片的各種畫面存成圖片，供人工檢查 */
@RunWith(AndroidJUnit4::class)
class CardPicturesTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext

    @Test fun saveCards() = ins.runOnMainSync {
        val dir = File(ctx.filesDir, "cards").apply { mkdirs() }
        fun save(name: String): Pair<String, String> {
            File(dir, "$name.png").outputStream().use { ArtRenderer.card(ctx).compress(Bitmap.CompressFormat.PNG, 100, it) }
            val t = CarSession.carText(DriveBus.state, NavBus.step?.takeIf { Card.navFirst(DriveBus.state, it) }, "多雲 24°・降雨 30%", Card.road(DriveBus.state))
            android.util.Log.i("SpeedCam", "卡片文字 $name｜${t.first}｜${t.second}")
            return t
        }
        fun nav(d: String, t: String) = NavBus.set(ctx, NavParser.parse(d, t), null)
        val cam = Cam("x", Kind.FIXED, "國道一號南向306.1公里", 0.0, 0.0, 110, null)
        val voice = Prefs.navVoice(ctx); Prefs.setNavVoice(ctx, false)

        save("0-未開始")
        DriveBus.running = true; DriveBus.hasFix = true; DriveBus.state = DriveState(speed = 98)
        nav("4.6 公里", "靠右下交流道 324 號出口 大灣 / 臺南")
        DriveBus.paused = true; save("1-暫停"); DriveBus.paused = false
        save("2-導航中")
        assertFalse("4.6 公里還早，只顯示時速", Card.navFirst(DriveBus.state, NavBus.step))
        nav("200 公尺", "左轉走中正路")
        DriveBus.hasFix = false; save("3-等待GPS"); DriveBus.hasFix = true
        assertFalse("一般轉彎不佔用卡片", Card.navFirst(DriveBus.state, NavBus.step))
        nav("800 公尺", "靠右下交流道 324 號出口 大灣 / 臺南"); save("4-交流道800")
        assertTrue(Card.navFirst(DriveBus.state, NavBus.step))
        nav("250 公尺", "靠左行駛"); save("5-岔路250")
        NavBus.set(ctx, null, null)
        DriveBus.state = DriveState(98, cam, 400, 500, false, 110); save("6-測速點")
        DriveBus.state = DriveState(122, cam, 300, 500, true, 110); save("7-超速")

        DriveBus.state = DriveState(speed = 96, passed = cam); save("8-已通過")
        DriveBus.state = DriveState(speed = 98)
        assertEquals("沒有測速", save("9-時速").first)
        val sec = cam.copy(kind = Kind.SECTION, name = "台61線 南向", limit = 90, lengthM = 8300)
        DriveBus.state = DriveState(86, null, 0, 1, true, 90, SectionState(sec, 94.0, 5100.0, 8300.0, 84)); save("A-區間超速")
        DriveBus.state = DriveState(86, null, 0, 1, false, 90, SectionState(sec, 85.0, 5100.0, 8300.0, 90)); save("B-區間")
        // 交流道圖：路名沒對上、和 Google 一致、不一致；超速與 300 公尺內的測速點要優先
        val k = ForkNet(ctx.assets.open("forks.txt").use { it.readBytes() }.toString(Charsets.UTF_8)).at(24.9583, 121.32509).first { f -> f.road == "國道2號" && f.branches.any { it.name == "大湳" } }
        val i = k.branches.indexOfFirst { it.name == "大湳" }
        DriveBus.state = DriveState(speed = 92)
        DriveBus.road = RoadPic(k, 600, NavMatch.NONE); assertEquals("前方交流道", save("C-交流道圖").first)
        DriveBus.road = RoadPic(k, 600, NavMatch.Match(NavMatch.Result.SAME, i), "靠右 下交流道"); assertEquals("靠右 下交流道", save("D-與Google一致").first)
        val f = ArtRenderer.fork(DriveBus.road!!, 320, 320, 1f)
        assertTrue("和 Google 一致時箭頭要會動", f.scene.moving && !f.frame(.1f).sameAs(f.frame(.3f)))
        DriveBus.road = RoadPic(k, 600, NavMatch.Match(NavMatch.Result.DIFFERENT)); save("E-與Google不同")
        assertNull(Card.road(DriveState(122, cam, 600, 800, true, 110)))
        assertNull(Card.road(DriveState(98, cam, 250, 500, false, 110)))
        assertNotNull(Card.road(DriveState(98, cam, 450, 500, false, 110)))
        DriveBus.road = null
        DriveBus.running = false; DriveBus.hasFix = false; DriveBus.state = DriveState()
        Prefs.setNavVoice(ctx, voice); CarSession.publish(ctx)
        assertEquals(15, dir.listFiles()!!.size)
    }
}
