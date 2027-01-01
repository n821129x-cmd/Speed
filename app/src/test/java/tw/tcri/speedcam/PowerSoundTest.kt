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
    private companion object { init { Tone.values().forEach { t -> Chime.loadPiano(t) { java.io.File("src/main/assets/piano/$it.raw").readBytes() } } } }

    /** 開頭以外，音量突然變大的時間點（毫秒） */
    private fun hits(s: Sound): List<Int> {
        val n = s.rate / 100; val e = (0 until s.pcm.size / n).map { k -> (0 until n).maxOf { abs(s.pcm[k * n + it].toInt()) } }
        val out = ArrayList<Int>(); for (k in e.indices) { val before = if (k < 3) 0 else (k - 3 until k).maxOf { e[it] }; if (e[k] > 9000 && e[k] > before * 1.35 && (out.isEmpty() || k * 10 - out.last() > 100)) out.add(k * 10) }
        return out
    }

    @Test fun 第一次一聲靠近兩聲相隔035秒() {
        for (t in Tone.values().filter { it.piano || it == Tone.BEEP }) {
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

    /** 1 kHz 以上佔多少（分貝）；越小越不刺耳 */
    private fun bright(s: Sound): Double {
        val n = minOf(s.rate / 2, s.pcm.size)
        fun power(hz: Double): Double {
            val w = 2 * Math.PI * hz / s.rate; var a = 0.0; var b = 0.0
            for (i in 0 until n) { val v = s.pcm[i] * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / n)); a += v * Math.cos(w * i); b += v * Math.sin(w * i) }
            return a * a + b * b
        }
        return 10 * Math.log10((250..1900).sumOf { power(it * 4.0) } / (20..1900).sumOf { power(it * 4.0) })
    }

    @Test fun 鋼琴不刺耳而且越來越低() {
        val p = Tone.values().filter { it.piano }
        println("1 kHz 以上 " + p.map { "%.0f".format(bright(Chime.APPROACH.sound(it))) } + " 分貝")
        for (t in p) assertTrue("$t", bright(Chime.APPROACH.sound(t)) < -18)
        assertTrue(p.zipWithNext().all { (a, b) -> a.down < b.down })
        assertSame("最低的風格，超速改用高一點的", Chime.OVER.sound(Tone.PIANO1), Chime.OVER.sound(Tone.PIANO3))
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

    /** 漸近音：越近越急，每一聲都分得開；音量夠、不破音 */
    @Test fun radarGetsFaster() {
        assertEquals(1.0, Radar.gap(1.0), 1e-9); assertEquals(.18, Radar.gap(0.0), 1e-9)
        val r = Radar(); val n = r.rate / 50; val pcm = ArrayList<Short>(); val sec = 10.0
        for (i in 0 until (sec * 50).toInt()) pcm.addAll(r.block(n, 1 - i / (sec * 50)).toList())
        // 找每一聲的開頭
        val at = ArrayList<Int>(); var quiet = 9999; for ((i, v) in pcm.withIndex()) { if (kotlin.math.abs(v.toInt()) > 9000) { if (quiet > r.rate * .07) at.add(i); quiet = 0 } else quiet++ }
        val gaps = at.zipWithNext { a, b -> (b - a) / r.rate.toDouble() }
        println("漸近音 10 秒響 ${at.size} 聲，間隔 " + gaps.joinToString(" ") { "%.2f".format(it) })
        assertEquals(r.count.toDouble(), at.size.toDouble(), 1.0)
        assertTrue(gaps.first() > .9 && gaps.last() < .25); for ((a, b) in gaps.zipWithNext()) assertTrue("$gaps", b <= a + .03)
        assertTrue(pcm.maxOf { kotlin.math.abs(it.toInt()) } in 20000..32000)
    }
}
