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
        val dir = File(ctx.filesDir, "cards").apply { deleteRecursively(); mkdirs() }
        fun save(name: String): Pair<String, String> {
            File(dir, "$name.png").outputStream().use { ArtRenderer.card(ctx).compress(Bitmap.CompressFormat.PNG, 100, it) }
            val t = CarSession.carText(DriveBus.state, "多雲 24°・降雨 30%", Card.road(DriveBus.state))
            android.util.Log.i("SpeedCam", "卡片文字 $name｜${t.first}｜${t.second}")
            return t
        }
        fun nav(d: String, t: String) = NavBus.set(ctx, NavParser.parse(d, t), null)
        val cam = Cam("x", Kind.FIXED, "國道一號南向306.1公里", 0.0, 0.0, 110, null)
        val voice = Prefs.navVoice(ctx); Prefs.setNavVoice(ctx, false)

        save("0-未開始")
        DriveBus.running = true; DriveBus.hasFix = true; DriveBus.state = DriveState(speed = 98)
        DriveBus.paused = true; save("1-暫停"); DriveBus.paused = false
        // 平面道路：Google 說左轉、靠左靠右都不提示
        for (t in listOf("左轉走中正路", "靠左行駛", "介壽路二段")) { nav("200 公尺", t); assertNull(t, NavBus.step) }
        nav("800 公尺", "靠右下交流道 324 號出口 大灣 / 臺南"); assertNotNull(NavBus.step)
        DriveBus.hasFix = false; save("3-等待GPS"); DriveBus.hasFix = true
        NavBus.set(ctx, null, null); assertNull("Google 地圖關掉就沒有", NavBus.step)
        DriveBus.state = DriveState(98, cam, 400, 500, false, 110); save("6-測速點")
        DriveBus.state = DriveState(122, cam, 300, 500, true, 110); save("7-超速")

        DriveBus.state = DriveState(speed = 96, passed = cam); save("8-已通過")
        DriveBus.state = DriveState(speed = 98)
        assertEquals("沒有測速", save("9-時速").first)
        val sec = cam.copy(kind = Kind.SECTION, name = "台61線 南向", limit = 90, lengthM = 8300)
        DriveBus.state = DriveState(86, null, 0, 1, true, 90, SectionState(sec, 94.0, 5100.0, 8300.0, 84)); save("A-區間超速")
        DriveBus.state = DriveState(86, null, 0, 1, false, 90, SectionState(sec, 85.0, 5100.0, 8300.0, 90)); save("B-區間")
        // 交流道：圖資有的路口、匝道上、示意圖；超速與 300 公尺內的測速點要優先
        val net = ForkNet(ctx.assets.open("forks.txt").use { it.readBytes() }.toString(Charsets.UTF_8))
        fun real(la: Double, lo: Double, name: String) = net.at(la, lo).filter { f -> f.branches.any { it.name == name } }.minByOrNull { Geo.distance(la, lo, it.lat, it.lon) }!!.let { it to it.branches.indexOfFirst { b -> b.name == name } }
        DriveBus.state = DriveState(speed = 92)
        val (k, i) = real(24.9583, 121.32509, "大湳"); val (q, j) = real(24.92332, 121.17071, "新屋")
        DriveBus.road = RoadPic(k, 600, i, NavSign("18", "大湳", "桃園"), "靠右 下交流道", "國道2號"); assertEquals("靠右 下交流道" to "國道2號", save("C-下大湳"))
        DriveBus.road = RoadPic(q, 230, j, NavSign("", "新屋"), "往 新屋", ""); save("D-匝道上")
        for ((n, side) in listOf("E-示意右" to NavStep.Side.RIGHT, "F-示意左" to NavStep.Side.LEFT, "G-左右不明" to null))
            DriveBus.road = RoadPic(Fork.sketch("", side), 400, Fork.sketchMark(side), NavSign("", "國道1號", "台北"), "上國道1號", "").also { DriveBus.road = it; save(n) }
        val a = ArtRenderer.fork(ctx, DriveBus.road!!, 320, 320, 1f, false).scene; assertTrue("箭頭要會動", a.moving && a.arrows(.1f).isNotEmpty())
        assertNull(Card.road(DriveState(122, cam, 600, 800, true, 110)))
        assertNull(Card.road(DriveState(98, cam, 250, 500, false, 110)))
        assertNotNull(Card.road(DriveState(98, cam, 450, 500, false, 110)))
        DriveBus.road = null
        DriveBus.running = false; DriveBus.hasFix = false; DriveBus.state = DriveState()
        Prefs.setNavVoice(ctx, voice); CarSession.publish(ctx)
        assertEquals(14, dir.listFiles()!!.size)
    }

    /** 環形、路牌兩種樣式的每一種狀況；混搭時各狀況用各自選的樣式 */
    @Test fun saveStyles() = ins.runOnMainSync {
        val dir = File(ctx.filesDir, "styles").apply { deleteRecursively(); mkdirs() }
        val cam = Cam("x", Kind.FIXED, "國道一號南向306.1公里", 0.0, 0.0, 110, null); val sec = cam.copy(kind = Kind.SECTION, limit = 90, lengthM = 8300)
        fun all(done: (String) -> Unit) {
            DriveBus.running = true; DriveBus.hasFix = true; NavBus.set(ctx, null, null)
            DriveBus.state = DriveState(98); done("0-idle")
            DriveBus.hasFix = false; done("1-gps"); DriveBus.hasFix = true
            DriveBus.state = DriveState(98, cam, 420, 500, false, 110); done("2-far")
            DriveBus.state = DriveState(98, cam, 120, 500, false, 110, near = true); done("3-near")
            DriveBus.state = DriveState(122, cam, 300, 500, true, 110); done("4-over")
            DriveBus.state = DriveState(86, null, 0, 1, true, 90, SectionState(sec, 94.0, 5100.0, 8300.0, 84)); done("5-section")
            DriveBus.state = DriveState(speed = 96, passed = cam); done("6-passed")
        }
        fun png() = java.io.ByteArrayOutputStream().also { ArtRenderer.card(ctx).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val got = HashMap<Pair<CardStyle, String>, ByteArray>()
        try {
            Prefs.setCardMix(ctx, false)
            for (st in CardStyle.values()) { Prefs.setCardStyle(ctx, st); all { n -> val b = png(); got[st to n] = b; if (st != CardStyle.PLAIN) File(dir, "${st.ordinal}-$n.png").writeBytes(b) } }
            for ((n, k) in got.keys.groupBy { it.second }) assertEquals("$n 三種樣式要不一樣", 3, k.map { got.getValue(it).contentHashCode() }.toSet().size)
            // 混搭：平常路牌、測速環形
            Prefs.setCardMix(ctx, true); Prefs.setCardStyle(ctx, CardPart.IDLE, CardStyle.SIGN); Prefs.setCardStyle(ctx, CardPart.CAM, CardStyle.RING)
            all { n ->
                val want = if (n[0] in '0'..'1') CardStyle.SIGN else CardStyle.RING
                assertArrayEquals("$n 應該是${want.label}", got.getValue(want to n), png())
            }
        } finally {
            Prefs.setCardMix(ctx, false); Prefs.setCardStyle(ctx, CardStyle.PLAIN)
            DriveBus.running = false; DriveBus.hasFix = false; DriveBus.state = DriveState(); CarSession.publish(ctx)
        }
    }
}
