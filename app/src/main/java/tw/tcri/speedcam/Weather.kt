package tw.tcri.speedcam

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** 天氣文字。純 Kotlin，可直接測試 */
object WeatherText {
    data class Now(val temp: Int, val code: Int, val rain: Int?)

    private fun num(json: String, key: String) = Regex("\"$key\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(json)?.groupValues?.get(1)?.toDoubleOrNull()
    private fun list(json: String, key: String) = Regex("\"$key\"\\s*:\\s*\\[([^\\]]*)\\]").find(json)?.groupValues?.get(1)
        ?.split(',')?.map { it.trim().toDoubleOrNull() }.orEmpty()

    /** json 為 Open-Meteo 回應，時間為 unixtime。降雨機率取接下來約一小時 */
    fun parse(json: String, nowSec: Long): Now? {
        val cur = json.substringAfter("\"current\":", "").substringBefore('}')
        val t = num(cur, "temperature_2m") ?: return null
        val c = num(cur, "weather_code") ?: return null
        val hourly = json.substringAfter("\"hourly\":", "")
        // 每一筆是「前一小時」的機率，所以取結束時間落在接下來 90 分鐘內的
        val rain = list(hourly, "time").zip(list(hourly, "precipitation_probability"))
            .filter { (at, p) -> at != null && p != null && at > nowSec && at <= nowSec + 5400 }.maxOfOrNull { it.second!! }
        return Now(t.roundToInt(), c.toInt(), rain?.roundToInt())
    }

    fun word(code: Int) = when (code) {
        0 -> "晴"
        1 -> "晴時多雲"
        2 -> "多雲"
        3 -> "陰"
        45, 48 -> "有霧"
        in 51..57 -> "毛毛雨"
        61 -> "小雨"
        63 -> "下雨"
        65 -> "大雨"
        66, 67 -> "凍雨"
        in 71..77, 85, 86 -> "下雪"
        80, 81 -> "陣雨"
        82 -> "大陣雨"
        in 95..99 -> "雷雨"
        else -> ""
    }

    /** 還沒下但很可能會下：改成提醒 */
    const val SOON = 70

    fun line(n: Now): String {
        val wet = n.code >= 51
        if (!wet && (n.rain ?: 0) >= SOON) return "1 小時內可能下雨・${n.temp}°"
        return (word(n.code) + " ${n.temp}°").trim() + (n.rain?.let { "・降雨 $it%" } ?: "")
    }
}

/**
 * 目前位置的天氣，資料來自 Open-Meteo（免費、免帳號，非商業使用）。
 * 傳出去的位置先取到約 5 公里，不送精確座標。只在主執行緒使用。
 */
object Weather {
    private const val EVERY_MS = 15 * 60_000L
    private const val RETRY_MS = 3 * 60_000L
    private const val STALE_MS = 60 * 60_000L
    private const val MOVED_M = 10_000.0

    private var now: WeatherText.Now? = null
    private var gotAt = 0L
    private var triedAt = 0L
    private var lat = 0.0
    private var lon = 0.0
    private var busy = false
    private val main = Handler(Looper.getMainLooper())

    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** 沒資料或太舊時回傳空字串 */
    fun line(ctx: Context): String {
        val n = now ?: return ""
        return if (!Prefs.weather(ctx) || clock() - gotAt > STALE_MS) "" else WeatherText.line(n)
    }

    /** 每次定位都可呼叫；該更新時才真的上網 */
    fun tick(ctx: Context, la: Double, lo: Double) {
        if (busy || !Prefs.weather(ctx)) return
        val t = clock()
        val fresh = now != null && t - gotAt < EVERY_MS && Geo.distance(la, lo, lat, lon) < MOVED_M
        if (fresh || (triedAt != 0L && t - triedAt < RETRY_MS)) return
        busy = true; triedAt = t
        val app = ctx.applicationContext
        val url = String.format(Locale.US, "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f" +
                "&current=temperature_2m,weather_code&hourly=precipitation_probability&forecast_hours=4&timeformat=unixtime",
            (la * 20).roundToInt() / 20.0, (lo * 20).roundToInt() / 20.0)
        thread {
            val r = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                try { WeatherText.parse(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8), System.currentTimeMillis() / 1000) }
                finally { c.disconnect() }
            } catch (e: Exception) { null }
            main.post {
                busy = false
                if (r != null) {
                    now = r; gotAt = clock(); lat = la; lon = lo
                    android.util.Log.i("SpeedCam", "天氣 ${WeatherText.line(r)}")
                    CarSession.publish(app); DriveBus.notifyChanged()
                }
            }
        }
    }
}
