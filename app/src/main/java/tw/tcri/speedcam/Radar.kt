package tw.tcri.speedcam

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 雷達漸近音：靠近測速點時「嘟…嘟…嘟.嘟.嘟嘟嘟」，越近越急、音也稍微變高，一路到通過。
 * 自己合成的波形。純 Kotlin，可直接測試；由 Speaker 每 20 毫秒取一段播放。
 */
class Radar(val rate: Int = Chime.SOFT_RATE) {
    private var wave = FloatArray(0)
    private var at = 0
    private var wait = 0
    /** 響了幾聲 */
    var count = 0; private set

    /** far：還有多遠，1 = 剛進入第二段，0 = 到了；gain：語音在講話時放輕 */
    fun block(n: Int, far: Double, gain: Float = 1f): ShortArray {
        val out = ShortArray(n)
        for (i in 0 until n) {
            if (wait <= 0) { wave = ping(hz(far)); at = 0; wait = (gap(far) * rate).toInt(); count++ }
            wait--
            if (at < wave.size) out[i] = (wave[at++] * gain * 31000).toInt().toShort()
        }
        // 距離突然變近時不必等原本較長的間隔
        wait = min(wait, (gap(far) * rate).toInt())
        return out
    }

    private fun ping(hz: Double): FloatArray = pings.getOrPut(hz.toInt() * 100_000 + rate) {
        val n = (LEN * rate).toInt(); val rise = .006 * rate; val end = .012 * rate
        FloatArray(n) { i ->
            val t = i.toDouble() / rate; val w = 2 * PI * hz * t
            val v = tanh(2.0 * (sin(w) + .30 * sin(2 * w) + .10 * sin(3 * w))) * exp(-t / .075)
            (v * min(1.0, min(i / rise, (n - i) / end))).toFloat()
        }
    }

    companion object {
        private const val LEN = .15
        private val pings = java.util.concurrent.ConcurrentHashMap<Int, FloatArray>()
        /** 兩聲之間幾秒：剛進入時 1 秒，到跟前 0.18 秒 */
        fun gap(far: Double) = .18 + .82 * far.coerceIn(0.0, 1.0).pow(.9)
        /** 音高：740 Hz 慢慢升到 988 Hz，分六階 */
        fun hz(far: Double) = 740 * 2.0.pow(((1 - far.coerceIn(0.0, 1.0)) * 5).toInt() / 12.0)
    }
}
