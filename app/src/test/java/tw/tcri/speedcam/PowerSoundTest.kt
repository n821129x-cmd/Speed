package tw.tcri.speedcam

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class IdleWatchTest {
    private val min = 60_000L
    private val la = 24.9583; private val lo = 121.325
    private fun deg(m: Double) = m / 111_320

    /** 從 from 分到 to 分，每秒一筆定位；回傳第幾分鐘結束，null = 沒結束 */
    private fun IdleWatch.run(from: Int, to: Int, paused: Boolean = false, fixes: Boolean = true, at: (Double) -> Pair<Double, Double>): Double? {
        var t = from * min
        while (t < to * min) {
            val (m, v) = at((t - from * min) / 1000.0)
            if (fixes) fix(t, la + deg(m), lo, v)
            if (expired(t, paused)) return t / min.toDouble()
            t += 1000
        }
        return null
    }

    @Test fun 停車15分鐘自動結束() {
        val w = IdleWatch(); w.reset(0)
        assertNull(w.run(0, 10) { it * 15 to 54.0 })                       // 開 10 分鐘
        val end = w.run(10, 40) { 9000.0 to 0.0 }!!
        assertEquals(25.0, end, 0.2)
    }

    @Test fun 停車時GPS飄移照樣結束() {
        val w = IdleWatch(); w.reset(0)
        val end = w.run(0, 40) { s -> (if ((s / 40).toInt() % 2 == 0) 0.0 else 70.0) to (if (s.toInt() % 40 == 0) 9.0 else 0.0) }
        assertEquals(15.0, end!!, 0.2)
    }

    @Test fun 塞車走走停停不會結束() {
        val w = IdleWatch(); w.reset(0)
        // 每 5 分鐘才前進 60 公尺，塞兩小時
        assertNull(w.run(0, 120) { s -> val k = (s / 300).toInt(); val x = (s % 300); (k * 60 + minOf(x, 20.0) * 3) to (if (x < 20) 10.8 else 0.0) })
    }

    @Test fun 長隧道塞車不會結束() {
        val w = IdleWatch(); w.reset(0)
        assertNull(w.run(0, 5) { it * 20 to 72.0 })
        assertNull(w.run(5, 45, fixes = false) { 0.0 to 0.0 })               // 隧道裡 40 分鐘沒有 GPS
        assertNull(w.run(45, 60) { 20_000 + it * 20 to 72.0 })
    }

    @Test fun 地下停車場收不到訊號也會結束() {
        val w = IdleWatch(); w.reset(0)
        assertNull(w.run(0, 5) { it * 10 to 36.0 })
        assertEquals(50.0, w.run(5, 90, fixes = false) { 0.0 to 0.0 }!!, 0.2)
    }

    @Test fun 停地下室30分鐘再開出來不會突然結束() {
        val w = IdleWatch(); w.reset(0)
        assertNull(w.run(0, 5) { it * 10 to 36.0 })
        assertNull(w.run(5, 35, fixes = false) { 0.0 to 0.0 })
        assertNull(w.run(35, 60) { s -> 3000 + maxOf(0.0, s - 60) * 8 to (if (s < 60) 0.0 else 29.0) })
    }

    @Test fun 暫停中10分鐘結束() {
        val w = IdleWatch(); w.reset(0)
        assertEquals(10.0, w.run(0, 30, paused = true) { 0.0 to 0.0 }!!, 0.2)
    }
}

class ChimeTest {
    private companion object { init { Chime.loadPiano { java.io.File("src/main/assets/piano/$it.raw").readBytes() } } }

    /** 開頭以外，音量突然變大的時間點（毫秒） */
    private fun hits(s: Sound): List<Int> {
        val n = s.rate / 100; val e = (0 until s.pcm.size / n).map { k -> (0 until n).maxOf { abs(s.pcm[k * n + it].toInt()) } }
        val out = ArrayList<Int>(); for (k in e.indices) { val before = if (k < 3) 0 else (k - 3 until k).maxOf { e[it] }; if (e[k] > 9000 && e[k] > before * 1.35 && (out.isEmpty() || k * 10 - out.last() > 100)) out.add(k * 10) }
        return out
    }

    @Test fun 第一次一聲靠近兩聲相隔035秒() {
        for (t in listOf(Tone.PIANO, Tone.BEEP)) {
            assertEquals("$t", 1, hits(Chime.APPROACH.sound(t)).size)
            val h = hits(Chime.NEAR.sound(t)); assertEquals("$t $h", 2, h.size); assertEquals(350.0, (h[1] - h[0]).toDouble(), 20.0)
        }
        for (t in Tone.values()) assertTrue("$t 要在下一組之前講完", Chime.NEAR.sound(t).cueMs + Chime.LEAD_MS < 1850)
    }

    @Test fun 每種風格每個提示音都正常() {
        for (t in Tone.values()) for (c in Chime.values()) {
            val s = c.sound(t); val name = "$t $c"
            assertTrue(name, s.pcm.maxOf { abs(it.toInt()) } in 26_000..32_700)
            assertTrue("$name 開頭結尾要接近零，不能有爆音", abs(s.pcm.first().toInt()) < 400 && abs(s.pcm.last().toInt()) < 400)
            assertTrue("$name 語音要在 2.8 秒內開始：${s.cueMs}", s.cueMs in 200..2800 && s.cueMs <= s.ms + 1)
        }
    }

    @Test fun 越往下越低越慢() {
        fun hz(t: Tone): Int { val x = Chime.APPROACH.sound(t); val p = x.pcm; val a = x.rate / 20; return (a until a + x.rate / 8).count { p[it] < 0 && p[it + 1] >= 0 } * 8 }
        assertTrue("${hz(Tone.LOW)} ${hz(Tone.LOWER)} ${hz(Tone.LOWEST)}", hz(Tone.LOW) > hz(Tone.LOWER) && hz(Tone.LOWER) > hz(Tone.LOWEST) && hz(Tone.BEEP) > 1000)
        assertTrue(Chime.APPROACH.sound(Tone.LOW).ms < Chime.APPROACH.sound(Tone.LOWER).ms && Chime.APPROACH.sound(Tone.LOWER).ms < Chime.APPROACH.sound(Tone.LOWEST).ms)
        assertSame("最低的風格，超速改用 6-1", Chime.OVER.sound(Tone.LOW), Chime.OVER.sound(Tone.LOWEST))
    }

    @Test fun 接起來不破音且從尾音中接著響() {
        for (t in Tone.values()) {
            val a = Chime.PASSED.sound(t); val b = Chime.APPROACH.sound(t)
            val m = Chime.mix(listOf(Chime.PASSED, Chime.APPROACH), t, 500)
            assertEquals(500 + Chime.LEAD_MS + a.cueMs + b.cueMs, m.cueMs)
            assertTrue(m.pcm.all { abs(it.toInt()) <= 32_000 })
            assertTrue((0 until 500 * m.rate / 1000).all { m.pcm[it].toInt() == 0 })
        }
    }
}
