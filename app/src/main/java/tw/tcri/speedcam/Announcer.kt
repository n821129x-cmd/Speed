package tw.tcri.speedcam

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.Locale

/** 把告警轉成嗶聲、震動與語音。經由手機音訊播出，連上 Android Auto 時會從車上喇叭出聲。 */
class Announcer private constructor(ctx: Context) {

    private val app = ctx.applicationContext
    val speaker = Speaker(app).also { it.init() }
    private val tone: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_MUSIC, 100)
    } catch (e: RuntimeException) { null }

    private var lastBay = 0L

    private val vib: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    } else {
        @Suppress("DEPRECATION") app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    /** 已發出的告警數，測試用 */
    var played = 0; private set

    fun play(a: Alert) {
        played++
        val mode = Prefs.sound(app)
        val warn = a is Alert.Overspeed || a is Alert.SectionOver
        if (warn && Prefs.vibrate(app)) buzz()
        android.util.Log.i("SpeedCam", "ALERT ${text(a)}")
        if (mode == Prefs.SOUND_OFF) return
        speaker.holdMusic()
        when (a) {
            is Alert.Overspeed -> tone?.startTone(ToneGenerator.TONE_CDMA_ABBR_ALERT, 600)
            is Alert.SectionOver -> tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 400)
            is Alert.Approach -> tone?.startTone(ToneGenerator.TONE_PROP_BEEP, if (a.cam.kind == Kind.BAY) 150 else 300)
            else -> tone?.startTone(ToneGenerator.TONE_PROP_ACK, 200)
        }
        // 避車彎很密（國5 約每 600 公尺一處），90 秒內只講一次，其餘用短嗶聲
        if (a is Alert.Approach && a.cam.kind == Kind.BAY) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastBay != 0L && now - lastBay < 90_000) return
            lastBay = now
        }
        if (mode == Prefs.SOUND_VOICE) speaker.say(text(a), urgent = a is Alert.Overspeed)
    }

    /** 交流道／岔路語音 */
    fun nav(text: String) {
        android.util.Log.i("SpeedCam", "ALERT 走哪條：$text")
        if (Prefs.sound(app) == Prefs.SOUND_VOICE) speaker.say(text)
    }

    private fun buzz() {
        val v = vib ?: return
        if (!v.hasVibrator()) return
        @Suppress("DEPRECATION")
        v.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 200, 120, 200), -1),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).build()
        )
    }

    companion object {
        private var one: Announcer? = null
        /** 全 App 共用一個，避免重複啟動語音引擎 */
        fun get(ctx: Context): Announcer = one ?: Announcer(ctx).also { one = it }

        private fun lim(l: Int?) = l?.let { "，速限 $it" } ?: ""

        fun text(a: Alert): String = when (a) {
            is Alert.Approach -> {
                val m = (a.meters + 25) / 50 * 50
                val head = if (m >= 50) "前方 $m 公尺，" else "前方，"
                head + when (a.cam.kind) {
                    Kind.FIXED -> (if (a.cam.road == Road.UP) "高架，" else if (a.cam.road == Road.EXPRESS && a.cam.stacked) "平面主線，" else "") + "測速照相"
                    Kind.SECTION -> "區間測速"
                    Kind.BAY -> "避車彎，可能有臨時測速"
                } + lim(a.cam.limit)
            }
            is Alert.Overspeed -> "超速，目前 ${a.speed}，速限 ${a.limit}，請減速"
            is Alert.Passed -> "已通過測速點"
            is Alert.SectionEnter -> "進入區間測速，全長 " +
                    String.format(Locale.US, "%.1f", (a.cam.lengthM ?: 0) / 1000.0) + " 公里" + lim(a.cam.limit)
            is Alert.SectionOver -> "區間平均 ${a.avg}，超過速限 ${a.limit}，" +
                    (a.keepBelow?.let { "請維持 $it 以下" } ?: "請減速")
            is Alert.SectionExit -> "區間測速結束，平均 ${a.avg}"
        }
    }
}

/** 使用者設定 */
object Prefs {
    const val SOUND_VOICE = 0
    const val SOUND_BEEP = 1
    const val SOUND_OFF = 2
    const val PIC_BIG = 0
    const val PIC_SMALL = 1
    const val PIC_TEXT = 2

    private fun sp(c: Context) = c.getSharedPreferences("speedcam", Context.MODE_PRIVATE)
    private fun put(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    private fun put(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()

    /** 語音＋提示音／只有提示音／靜音 */
    fun sound(c: Context) = sp(c).getInt("sound", SOUND_VOICE)
    fun setSound(c: Context, v: Int) = put(c, "sound", v)
    /** 告警圖：大圖／小圖／只有文字 */
    fun picture(c: Context) = sp(c).getInt("picture", PIC_BIG)
    fun setPicture(c: Context, v: Int) = put(c, "picture", v)
    /** 提前幾公尺提醒，0 = 依車速 */
    fun distance(c: Context) = sp(c).getInt("distance", 500)
    fun setDistance(c: Context, v: Int) = put(c, "distance", v)
    fun level(c: Context) = AlertEngine.Level.values()[sp(c).getInt("level", 0).coerceIn(0, 2)]
    fun setLevel(c: Context, v: Int) = put(c, "level", v)
    fun vibrate(c: Context) = sp(c).getBoolean("vibrate", true)
    fun setVibrate(c: Context, v: Boolean) = put(c, "vibrate", v)
    fun bay(c: Context) = sp(c).getBoolean("bay", true)
    fun setBay(c: Context, v: Boolean) = put(c, "bay", v)
    /** 0 = 標準；1 = 乾淨背景（試驗） */
    fun carBackground(c: Context) = sp(c).getInt("carBg", 0)
    fun setCarBackground(c: Context, v: Int) = put(c, "carBg", v)
    /** 車機上次是播放（提醒開）還是暫停（只顯示時速） */
    fun carAlerts(c: Context) = sp(c).getBoolean("carAlerts", false)
    fun setCarAlerts(c: Context, v: Boolean) = put(c, "carAlerts", v)
    fun navVoice(c: Context) = sp(c).getBoolean("navVoice", true)
    fun setNavVoice(c: Context, v: Boolean) = put(c, "navVoice", v)
    /** Google 語音的聲音名稱；空字串 = 預設（Google 小姐） */
    fun voiceName(c: Context) = sp(c).getString("voiceName", "") ?: ""
    fun setVoiceName(c: Context, v: String) = sp(c).edit().putString("voiceName", v).apply()
    fun url(c: Context) = sp(c).getString("url", null)?.takeIf { it.isNotBlank() } ?: CameraRepo.DEFAULT_URL
    fun setUrl(c: Context, v: String) = sp(c).edit().putString("url", v).apply()
}
