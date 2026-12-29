package tw.tcri.speedcam

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 提示音。自己合成波形，不用系統內建嗶聲：
 *   內建嗶聲只有 0.2～0.3 秒，車機切換音源時開頭常被吃掉，聽起來就很小聲。
 *   這裡開頭先留一小段靜音，音量用滿，並集中在人耳和車用喇叭最靈敏的 1～2.5 kHz。
 * 純 Kotlin，可直接測試。
 */
enum class Chime(private vararg val notes: IntArray) {
    /** 接近測速：三聲短促 */
    APPROACH(n(1760, 130), n(0, 60), n(1760, 130), n(0, 60), n(1760, 200)),
    /** 第二段，已經很近：五聲更急、更高 */
    NEAR(n(2093, 80), n(0, 40), n(2093, 80), n(0, 40), n(2093, 80), n(0, 40), n(2093, 80), n(0, 40), n(2093, 180)),
    /** 避車彎：兩聲較低 */
    BAY(n(1319, 120), n(0, 70), n(1319, 160)),
    /** 超速：高低交替，最急 */
    OVER(n(2093, 100), n(1568, 100), n(2093, 100), n(1568, 100), n(2093, 100), n(1568, 100), n(2093, 200)),
    /** 通過測速點：往上的連音 */
    PASSED(n(1047, 110), n(1319, 110), n(1568, 110), n(2093, 320)),
    /** 進入區間：兩長聲往上 */
    SECTION_IN(n(1175, 240), n(0, 40), n(1568, 320)),
    /** 區間平均超速：往下三聲 */
    SECTION_OVER(n(1976, 160), n(0, 40), n(1568, 160), n(0, 40), n(1175, 260)),
    /** 區間結束：往上再收尾的連音 */
    SECTION_OUT(n(1175, 120), n(1568, 120), n(1976, 120), n(1568, 120), n(2349, 340)),
    /** 交流道：叮咚 */
    NAV(n(1568, 200), n(1175, 340));

    val ms get() = LEAD_MS + notes.sumOf { it[1] }

    /** gain 0～1。音與音之間不留空隙就是連音 */
    fun pcm(gain: Float): ShortArray {
        val out = ShortArray(ms * RATE / 1000)
        var at = LEAD_MS * RATE / 1000
        var phase = 0.0
        for ((f, d) in notes.map { it[0] to it[1] }) {
            val n = d * RATE / 1000
            if (f > 0) for (i in 0 until n) {
                phase += 2 * PI * f / RATE
                // 正弦波推到接近方波：同樣的最大振幅，聽起來大聲很多
                val v = tanh(2.6 * (sin(phase) + 0.25 * sin(2 * phase)))
                val edge = min(1.0, min(i, n - 1 - i) / (0.006 * RATE))      // 6 毫秒淡入淡出，避免爆音
                if (at + i < out.size) out[at + i] = (v * edge * gain * 32000).toInt().toShort()
            } else phase = 0.0
            at += n
        }
        return out
    }

    companion object {
        const val RATE = 48_000
        const val LEAD_MS = 250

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

private fun n(hz: Int, ms: Int) = intArrayOf(hz, ms)
