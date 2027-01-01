package tw.tcri.speedcam

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/** 提示音風格。「漸近音」像雷達，靠近時越來越急（見 Radar）；鋼琴是真的琴音（見 assets/piano），1 到 3 越來越低；「廣播」是合成的；最後一個是嗶聲 */
enum class Tone(
    val label: String,
    /** 降幾個半音、起音秒、衰減秒、節奏倍率、各諧波、壓縮 */
    val down: Int, val attack: Double, val decay: Double, val pace: Double, val harm: DoubleArray, val drive: Double
) {
    RADAR("漸近音", -7, .006, .12, .55, doubleArrayOf(1.0, .35, .12), 2.2),
    PIANO1("鋼琴1", 7, 0.0, 0.0, 1.0, doubleArrayOf(), 1.5),
    PIANO2("鋼琴2", 12, 0.0, 0.0, 1.1, doubleArrayOf(), 1.5),
    PIANO3("鋼琴3", 17, 0.0, 0.0, 1.2, doubleArrayOf(), 1.5),
    SOFT("廣播", 12, .045, .95, 1.80, doubleArrayOf(1.0, .45, .18, .07), 2.3),
    BEEP("嗶聲", 0, 0.0, 0.0, 1.0, doubleArrayOf(), 1.0);

    val piano get() = this in PIANO1..PIANO3
}

/** 算好的聲音。cueMs = 語音或下一個聲音從哪裡接著講，其餘是尾音 */
class Sound(val pcm: ShortArray, val cueMs: Int, val rate: Int) { val ms get() = (pcm.size * 1000L / rate).toInt() }

/**
 * 提示音。自己合成波形，不用系統內建嗶聲：內建嗶聲很短，車機切換音源時開頭常被吃掉。
 * 這裡開頭先留一小段靜音。純 Kotlin，可直接測試。
 *
 * bell：廣播風格的（音高 MIDI、起始毫秒、力度）；beeps：嗶聲風格的（頻率、毫秒）
 */
enum class Chime(private val bell: List<Bell>, private vararg val beeps: IntArray) {
    /** 第一次提醒：一聲 */
    APPROACH(listOf(b(72, 0, 1.0)), n(1760, 220)),
    /** 第二段，靠近時：兩聲，相隔 0.35 秒；由 Speaker.near 一直重複到通過 */
    NEAR(listOf(b(72, 0, .95), b(72, GAP_MS, 1.0)), n(1760, 150), n(0, GAP_MS - 150), n(1760, 150)),
    /** 避車彎：一聲，比測速低 */
    BAY(listOf(b(69, 0, .95)), n(1319, 220)),
    /** 超速：高低交替 */
    OVER(listOf(b(79, 0, 1.0), b(72, 240, .95), b(79, 480, 1.0), b(72, 720, .95)), n(2093, 100), n(1568, 100), n(2093, 100), n(1568, 100), n(2093, 100), n(1568, 100), n(2093, 200)),
    /** 通過測速點：往上的連音 */
    PASSED(listOf(b(67, 0, .75), b(72, 150, .85), b(76, 300, .92), b(79, 450, 1.0)), n(1047, 110), n(1319, 110), n(1568, 110), n(2093, 320)),
    /** 進入區間：兩長聲往上 */
    SECTION_IN(listOf(b(67, 0, .95), b(72, 380, 1.0)), n(1175, 240), n(0, 40), n(1568, 320)),
    /** 區間平均超速：往下三聲 */
    SECTION_OVER(listOf(b(79, 0, 1.0), b(76, 260, .95), b(72, 520, .95)), n(1976, 160), n(0, 40), n(1568, 160), n(0, 40), n(1175, 260)),
    /** 區間結束：比通過再高一點的連音 */
    SECTION_OUT(listOf(b(72, 0, .75), b(76, 150, .85), b(79, 300, .92), b(84, 450, 1.0)), n(1175, 120), n(1568, 120), n(1976, 120), n(1568, 120), n(2349, 340)),
    /** 交流道：叮咚 */
    NAV(listOf(b(76, 0, 1.0), b(72, 380, .95)), n(1568, 200), n(1175, 340));

    /** 音量用滿的波形；大小由播放端調整 */
    fun sound(tone: Tone): Sound {
        // 最低的容易被路噪蓋過，超速要聽得到；琴音檔還沒載入時先用合成的
        val want = if (this == OVER && tone == Tone.PIANO3) Tone.PIANO1 else tone
        val t = if (want.piano && !bell.all { piano.containsKey(it.midi - want.down) }) Tone.SOFT else want
        return cache.getOrPut(this to t) { if (t == Tone.BEEP) beep() else bell(t) }
    }

    private fun beep(): Sound {
        val out = ShortArray(beeps.sumOf { it[1] } * RATE / 1000)
        var at = 0; var phase = 0.0
        for ((f, d) in beeps.map { it[0] to it[1] }) {
            val n = d * RATE / 1000
            if (f > 0) for (i in 0 until n) {
                phase += 2 * PI * f / RATE
                // 正弦波推到接近方波：同樣的最大振幅，聽起來大聲很多
                val v = tanh(2.6 * (sin(phase) + 0.25 * sin(2 * phase)))
                val edge = min(1.0, min(i, n - 1 - i) / (0.006 * RATE))      // 6 毫秒淡入淡出，避免爆音
                if (at + i < out.size) out[at + i] = (v * edge * 32000).toInt().toShort()
            } else phase = 0.0
            at += n
        }
        return Sound(out, beeps.sumOf { it[1] }, RATE)
    }

    private fun bell(t: Tone): Sound {
        val rate = SOFT_RATE
        val pace = if (this == NEAR) 1.0 else t.pace                  // 第二段固定相隔 0.35 秒
        val starts = bell.map { (it.at * pace * rate / 1000).toInt() }
        val waves = bell.map { note(t, it.midi) }
        val x = FloatArray(bell.indices.maxOf { starts[it] + waves[it].size })
        for ((k, b) in bell.withIndex()) {
            var w = waves[k]; val g = b.gain.toFloat()
            if (this == NEAR && k < bell.size - 1) {                  // 兩聲要分得開：第二聲響起前，第一聲像放開琴鍵一樣收掉
                val end = starts[k + 1] - starts[k]; val fade = rate * 12 / 100
                w = w.copyOf(min(end, w.size)); for (n in 1..min(fade, w.size)) w[w.size - n] = w[w.size - n] * (n - 1) / fade
            }
            blocks(w.size) { from, to -> add(x, starts[k], w, g, from, to) }
        }
        var peak = 0f
        blocks(x.size) { from, to -> peak = maxOf(peak, peakOf(x, from, to)) }
        val out = ShortArray(x.size); val top = tanh(t.drive)
        blocks(x.size) { from, to -> squash(x, out, t.drive / peak, .97 * 32000 / top, from, to) }
        var size = out.size
        while (size > 0 && abs(out[size - 1].toInt()) < 190) size--
        val tail = min(size, rate * 15 / 100)
        for (n in 1..tail) out[size - n] = (out[size - n] * (n - 1) / tail).toShort()
        val hold = if (t == Tone.RADAR) 260 else if (this == NEAR) 300 else if (this == OVER) 450 else if (t.piano) 600 else (t.decay * 700).toInt()
        return Sound(out.copyOf(size), min(size * 1000 / rate, starts.last() * 1000 / rate + hold), rate)
    }

    companion object {
        const val RATE = 48_000
        /** 低沉的聲音沒有高頻，用低取樣率就夠，計算量只要三分之一 */
        const val SOFT_RATE = 16_000
        const val LEAD_MS = 250
        private val cache = ConcurrentHashMap<Pair<Chime, Tone>, Sound>()

        private val notes = ConcurrentHashMap<Pair<Tone, Int>, FloatArray>()

        private val PIANO_NOTES = listOf(67, 69, 72, 76, 79, 84)
        private val piano = ConcurrentHashMap<Int, ShortArray>()
        /** 載入這個風格要用的琴音檔（16 kHz、16 位元）；read 傳入 MIDI 音高，回傳檔案內容 */
        fun loadPiano(tone: Tone, read: (Int) -> ByteArray) {
            if (!tone.piano) return
            for (t in if (tone == Tone.PIANO3) listOf(tone, Tone.PIANO1) else listOf(tone)) for (m in PIANO_NOTES) piano.getOrPut(m - t.down) {
                val b = java.nio.ByteBuffer.wrap(read(m - t.down)).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                ShortArray(b.remaining()).also { b.get(it) }
            }
        }

        /** 切成小段呼叫，手機才會把裡面的迴圈編譯成快的版本 */
        private inline fun blocks(n: Int, f: (Int, Int) -> Unit) { var i = 0; while (i < n) { f(i, min(n, i + 512)); i += 512 } }

        private fun add(x: FloatArray, at: Int, w: FloatArray, g: Float, from: Int, to: Int) { for (i in from until to) x[at + i] += w[i] * g }
        private fun peakOf(x: FloatArray, from: Int, to: Int): Float { var p = 0f; for (i in from until to) { val v = abs(x[i]); if (v > p) p = v }; return p }
        private fun squash(x: FloatArray, out: ShortArray, a: Double, b: Double, from: Int, to: Int) { for (i in from until to) out[i] = (tanh(x[i] * a) * b).toInt().toShort() }
        /** 衰減的正弦波。遞迴計算，比每點都算 sin、exp 快很多；st 存前兩點 */
        private fun partial(w: FloatArray, st: DoubleArray, c: Double, r2: Double, h: Double, from: Int, to: Int) {
            var y1 = st[0]; var y0 = st[1]
            for (i in from until to) { w[i] += (y0 * h).toFloat(); val y = c * y0 - r2 * y1; y1 = y0; y0 = y }
            st[0] = y1; st[1] = y0
        }

        /** 單一個音。同一個音會用在好幾種提示音，只算一次 */
        private fun note(t: Tone, midi: Int): FloatArray = notes.getOrPut(t to midi) {
            if (t.piano) { val p = piano.getValue(midi - t.down); return@getOrPut FloatArray(p.size) { p[it] / 32768f } }
            val len = (t.decay * 3.2 * SOFT_RATE).toInt(); val w = FloatArray(len)
            val f = 440 * 2.0.pow((midi - t.down - 69) / 12.0)
            // 高次諧波衰減較快，尾音變暖；最後一個是微微走音的合聲，聽起來比較厚
            val parts = t.harm.mapIndexed { i, h -> Triple(f * (i + 1), h, t.decay / (1 + .55 * i)) } + Triple(f * 1.003, .25, t.decay)
            for ((hz, h, tau) in parts) {
                val r = exp(-1 / (tau * SOFT_RATE)); val a = 2 * PI * hz / SOFT_RATE
                val st = doubleArrayOf(-sin(a) / r, 0.0)
                blocks(len) { from, to -> partial(w, st, 2 * r * cos(a), r * r, h, from, to) }
            }
            val rise = (t.attack * SOFT_RATE).toInt(); val end = SOFT_RATE * 30 / 1000
            for (i in 0 until rise) w[i] = (w[i] * (.5 - .5 * cos(PI * i / rise))).toFloat()      // 柔和起音，沒有敲擊感
            for (n in 1..end) w[len - n] = w[len - n] * n / end
            w
        }

        /** 先在背景算好，第一次告警才不會慢 */
        fun warm(tone: Tone) {
            values().forEach { it.sound(tone) }
            notes.clear()
            cache.keys.removeAll { it.second != tone && !(tone == Tone.PIANO3 && it.first == OVER) }
        }

        /** 依序接起來：前面先等 waitMs，再留一段靜音；下一個從前一個的尾音中接著響 */
        fun mix(list: List<Chime>, tone: Tone, waitMs: Int = 0): Sound {
            val parts = list.map { it.sound(tone) }
            val rate = parts[0].rate
            val at = ArrayList<Int>(); var ms = waitMs + LEAD_MS
            for (p in parts) { at.add(ms * (rate / 1000)); ms += p.cueMs }
            val out = ShortArray(parts.indices.maxOf { at[it] + parts[it].pcm.size })
            for ((k, p) in parts.withIndex()) {
                val next = if (k == parts.size - 1) p.pcm.size else min(p.pcm.size, p.cueMs * (rate / 1000))
                // 還沒有別的聲音的部分直接複製；和前一個尾音重疊的部分才逐點相加
                val busy = if (k == 0) 0 else min(next, rate * 3 / 10)
                for (i in 0 until busy) out[at[k] + i] = (out[at[k] + i] + p.pcm[i]).coerceIn(-32000, 32000).toShort()
                p.pcm.copyInto(out, at[k] + busy, busy, next)
                // 下一個響起後，尾音 0.3 秒內收掉
                val fade = rate * 3 / 10
                for (i in next until min(p.pcm.size, next + fade)) out[at[k] + i] = (p.pcm[i] * (fade - (i - next)) / fade).toShort()
            }
            return Sound(out, ms, rate)
        }

        fun of(a: Alert) = when (a) {
            is Alert.Overspeed -> OVER
            is Alert.Approach -> if (a.cam.kind == Kind.BAY) BAY else APPROACH
            is Alert.Near -> NEAR
            is Alert.Passed -> PASSED
            is Alert.SectionEnter -> SECTION_IN
            is Alert.SectionOver -> SECTION_OVER
            is Alert.SectionExit -> SECTION_OUT
        }
    }
}

class Bell(val midi: Int, val at: Int, val gain: Double)
private fun b(midi: Int, at: Int, gain: Double) = Bell(midi, at, gain)
private fun n(hz: Int, ms: Int) = intArrayOf(hz, ms)
/** 第二段提醒的兩聲相隔多久 */
private const val GAP_MS = 350
