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

/** 提示音風格。三種「廣播」越往下越低、越慢；最後一個是原本的嗶聲 */
enum class Tone(
    val label: String,
    /** 降幾個半音、起音秒、衰減秒、節奏倍率、各諧波、壓縮 */
    val down: Int, val attack: Double, val decay: Double, val pace: Double, val harm: DoubleArray, val drive: Double
) {
    LOW("6-1", 7, .030, .75, 1.45, doubleArrayOf(1.0, .42, .14, .05), 2.2),
    LOWER("6-2", 12, .045, .95, 1.80, doubleArrayOf(1.0, .45, .18, .07), 2.3),
    LOWEST("6-3", 17, .070, 1.20, 2.20, doubleArrayOf(1.0, .52, .24, .10), 2.5),
    BEEP("嗶聲", 0, 0.0, 0.0, 1.0, doubleArrayOf(), 1.0)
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
    /** 接近測速 */
    APPROACH(listOf(b(67, 0, .9), b(72, 330, 1.0)), n(1760, 130), n(0, 60), n(1760, 130), n(0, 60), n(1760, 200)),
    /** 第二段，已經很近 */
    NEAR(listOf(b(72, 0, .9), b(72, 260, .95), b(76, 520, 1.0)), n(2093, 80), n(0, 40), n(2093, 80), n(0, 40), n(2093, 80), n(0, 40), n(2093, 80), n(0, 40), n(2093, 180)),
    /** 避車彎：兩聲一樣高 */
    BAY(listOf(b(67, 0, .9), b(67, 330, .85)), n(1319, 120), n(0, 70), n(1319, 160)),
    /** 超速：高低交替 */
    OVER(listOf(b(79, 0, 1.0), b(72, 240, .95), b(79, 480, 1.0), b(72, 720, .95)), n(2093, 100), n(1568, 100), n(2093, 100), n(1568, 100), n(2093, 100), n(1568, 100), n(2093, 200)),
    /** 通過測速點：往上的連音 */
    PASSED(listOf(b(67, 0, .75), b(72, 150, .85), b(76, 300, .92), b(79, 450, 1.0)), n(1047, 110), n(1319, 110), n(1568, 110), n(2093, 320)),
    /** 進入區間：兩長聲往上 */
    SECTION_IN(listOf(b(67, 0, .95), b(74, 380, 1.0)), n(1175, 240), n(0, 40), n(1568, 320)),
    /** 區間平均超速：往下三聲 */
    SECTION_OVER(listOf(b(79, 0, 1.0), b(74, 260, .95), b(67, 520, .95)), n(1976, 160), n(0, 40), n(1568, 160), n(0, 40), n(1175, 260)),
    /** 區間結束：比通過再高一點的連音 */
    SECTION_OUT(listOf(b(72, 0, .75), b(76, 150, .85), b(79, 300, .92), b(84, 450, 1.0)), n(1175, 120), n(1568, 120), n(1976, 120), n(1568, 120), n(2349, 340)),
    /** 交流道：叮咚 */
    NAV(listOf(b(76, 0, 1.0), b(72, 380, .95)), n(1568, 200), n(1175, 340));

    /** 音量用滿的波形；大小由播放端調整 */
    fun sound(tone: Tone): Sound {
        val t = if (this == OVER && tone == Tone.LOWEST) Tone.LOW else tone      // 最低的容易被路噪蓋過，超速要聽得到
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
        val starts = bell.map { (it.at * t.pace * SOFT_RATE / 1000).toInt() }
        val x = FloatArray(starts.last() + (t.decay * 3.2 * SOFT_RATE).toInt())
        for ((k, b) in bell.withIndex()) {
            val w = note(t, b.midi); val g = b.gain.toFloat()
            blocks(w.size) { from, to -> add(x, starts[k], w, g, from, to) }
        }
        var peak = 0f
        blocks(x.size) { from, to -> peak = maxOf(peak, peakOf(x, from, to)) }
        val out = ShortArray(x.size); val top = tanh(t.drive)
        blocks(x.size) { from, to -> squash(x, out, t.drive / peak, .97 * 32000 / top, from, to) }
        var size = out.size
        while (size > 0 && abs(out[size - 1].toInt()) < 190) size--
        val tail = min(size, SOFT_RATE * 15 / 100)
        for (n in 1..tail) out[size - n] = (out[size - n] * (n - 1) / tail).toShort()
        val hold = if (this == OVER) 450 else (t.decay * 700).toInt()
        return Sound(out.copyOf(size), starts.last() * 1000 / SOFT_RATE + hold, SOFT_RATE)
    }

    companion object {
        const val RATE = 48_000
        /** 低沉的聲音沒有高頻，用低取樣率就夠，計算量只要三分之一 */
        const val SOFT_RATE = 16_000
        const val LEAD_MS = 250
        private val cache = ConcurrentHashMap<Pair<Chime, Tone>, Sound>()

        private val notes = ConcurrentHashMap<Pair<Tone, Int>, FloatArray>()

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
            cache.keys.removeAll { it.second != tone && !(tone == Tone.LOWEST && it.first == OVER) }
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
