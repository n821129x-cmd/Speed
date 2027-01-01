package tw.tcri.speedcam

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.Locale

/** 把告警轉成嗶聲、震動與語音。經由手機音訊播出，連上 Android Auto 時會從車上喇叭出聲。 */
class Announcer private constructor(ctx: Context) {

    private val app = ctx.applicationContext
    val speaker = Speaker(app).also { it.init() }
    private var lastBay = 0L

    private val vib: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    } else {
        @Suppress("DEPRECATION") app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    /** 已發出的告警數，測試用 */
    var played = 0; private set

    /** passed = 同一秒剛好也通過了測速點：先響通過的連音，再播這個告警；over = 現在超速 */
    fun play(a: Alert, passed: Boolean = false, over: Boolean = false) {
        played++
        val mode = Prefs.sound(app)
        val warn = a is Alert.Overspeed || a is Alert.SectionOver
        if (warn && Prefs.vibrate(app)) buzz()
        android.util.Log.i("SpeedCam", "ALERT ${text(a)}")
        if (mode == Prefs.SOUND_OFF) return
        // 靠近測速點時又超速：只插一句短的，兩聲提示音才能繼續響到通過
        if (a is Alert.Overspeed && speaker.nearing && mode == Prefs.SOUND_VOICE) { speaker.say("您已超速", urgent = true); return }
        // 漸近音開始時直接進入，不必先響別的
        if (a is Alert.Near && Prefs.tone(app) == Tone.RADAR) { if (mode == Prefs.SOUND_VOICE) speaker.say(text(a)); return }
        speaker.chime(listOfNotNull(Chime.PASSED.takeIf { passed }, Chime.of(a)))
        // 避車彎很密（國5 約每 600 公尺一處），90 秒內只講一次，其餘用短嗶聲
        if (a is Alert.Approach && a.cam.kind == Kind.BAY) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastBay != 0L && now - lastBay < 90_000) return
            lastBay = now
        }
        if (mode == Prefs.SOUND_VOICE) speaker.say(text(a) + if (over && a is Alert.Approach && a.cam.kind != Kind.BAY) "，您已超速" else "", urgent = a is Alert.Overspeed)
    }

    /** 交流道／岔路語音 */
    fun nav(text: String) {
        android.util.Log.i("SpeedCam", "ALERT 走哪條：$text")
        val mode = Prefs.sound(app)
        if (mode == Prefs.SOUND_OFF) return
        speaker.chime(listOf(Chime.NAV))
        if (mode == Prefs.SOUND_VOICE) speaker.say(text)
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

        private fun lim(l: Int?) = l?.let { "，速限 $it 公里" } ?: ""

        fun text(a: Alert): String = when (a) {
            is Alert.Approach -> {
                val m = (a.meters + 25) / 50 * 50
                val head = if (m >= 50) "前方 $m 公尺有" else "前方有"
                head + when (a.cam.kind) {
                    Kind.FIXED -> (if (a.cam.road == Road.UP) "高架" else if (a.cam.road == Road.EXPRESS && a.cam.stacked) "平面主線" else "") + "測速照相"
                    Kind.SECTION -> "區間測速"
                    Kind.BAY -> "避車彎，可能有臨時測速"
                } + lim(a.cam.limit)
            }
            is Alert.Near -> "前方 ${maxOf(50, (a.meters + 25) / 50 * 50)} 公尺"      // 種類和速限第一次已經講過；講短一點，兩聲才能接著一直響
            is Alert.Overspeed -> "您已超速，目前 ${a.speed}，速限 ${a.limit} 公里"
            is Alert.Passed -> "您已通過測速照相"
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

    private fun sp(c: Context) = c.getSharedPreferences("speedcam", Context.MODE_PRIVATE)
    private fun put(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    private fun put(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()

    /** 語音＋提示音／只有提示音／靜音 */
    fun sound(c: Context) = sp(c).getInt("sound", SOUND_VOICE)
    fun setSound(c: Context, v: Int) = put(c, "sound", v)
    /** 提示音大小：小、中、大 */
    fun volume(c: Context) = sp(c).getInt("volume", 2).coerceIn(0, 2)
    fun setVolume(c: Context, v: Int) = put(c, "volume", v)
    /** 提示音風格，預設漸近音。存名稱，日後增減選項才不會錯位 */
    fun tone(c: Context) = Tone.values().firstOrNull { it.name == sp(c).getString("toneName", null) } ?: Tone.RADAR
    fun setTone(c: Context, v: Int) = sp(c).edit().putString("toneName", Tone.values()[v].name).apply()
    fun gain(c: Context) = floatArrayOf(0.15f, 0.4f, 1f)[volume(c)]
    /** 播報時的音樂：false = 暫停（原本），true = 變小聲繼續放 */
    fun duck(c: Context) = sp(c).getBoolean("duck", false)
    fun setDuck(c: Context, v: Boolean) = put(c, "duck", v)
    /** 第一段：提前幾公尺提醒，0 = 依車速 */
    val FAR = listOf(500, 800, 1000, 0)
    fun distance(c: Context) = sp(c).getInt("distance", 500).let { if (it in FAR) it else 500 }
    /** 第二段：靠近時再提醒一次，0 = 關閉 */
    val NEAR = listOf(100, 200, 300, 0)
    fun nearDistance(c: Context) = sp(c).getInt("near", 200).let { if (it in NEAR) it else 200 }
    fun setNearDistance(c: Context, v: Int) = put(c, "near", v)
    /** 車機卡片樣式：整套用同一種，或平常、測速各選一種 */
    fun cardMix(c: Context) = sp(c).getBoolean("cardMix", false)
    fun setCardMix(c: Context, v: Boolean) = put(c, "cardMix", v)
    private fun style(c: Context, k: String) = CardStyle.values().firstOrNull { it.name == sp(c).getString(k, null) }
    /** 整套時用的那一種 */
    fun cardStyle(c: Context) = style(c, "cardStyle") ?: CardStyle.PLAIN
    fun setCardStyle(c: Context, v: CardStyle) = sp(c).edit().putString("cardStyle", v.name).apply()
    /** 這個狀況實際要用的樣式。混搭時還沒選過的，沿用整套的那一種 */
    fun cardStyle(c: Context, p: CardPart) = if (cardMix(c)) style(c, "card" + p.name) ?: cardStyle(c) else cardStyle(c)
    fun setCardStyle(c: Context, p: CardPart, v: CardStyle) = sp(c).edit().putString("card" + p.name, v.name).apply()
    fun cardChosen(c: Context, p: CardPart) = sp(c).contains("card" + p.name)
    /** 車機框下顯示天氣 */
    fun weather(c: Context) = sp(c).getBoolean("weather", true)
    fun setWeather(c: Context, v: Boolean) = put(c, "weather", v)
    fun setDistance(c: Context, v: Int) = put(c, "distance", v)
    fun level(c: Context) = AlertEngine.Level.values()[sp(c).getInt("level", 0).coerceIn(0, AlertEngine.Level.values().size - 1)]
    fun setLevel(c: Context, v: Int) = put(c, "level", v)
    fun vibrate(c: Context) = sp(c).getBoolean("vibrate", true)
    fun setVibrate(c: Context, v: Boolean) = put(c, "vibrate", v)
    fun bay(c: Context) = sp(c).getBoolean("bay", true)
    fun setBay(c: Context, v: Boolean) = put(c, "bay", v)
    /** 連上車機自動啟動、拔線自動關閉 */
    fun carAuto(c: Context) = sp(c).getBoolean("carAuto", true)
    fun setCarAuto(c: Context, v: Boolean) = put(c, "carAuto", v)
    /** 懸浮膠囊 */
    fun island(c: Context) = sp(c).getBoolean("island", true)
    fun setIsland(c: Context, v: Boolean) = put(c, "island", v)
    fun navVoice(c: Context) = sp(c).getBoolean("navVoice", true)
    fun setNavVoice(c: Context, v: Boolean) = put(c, "navVoice", v)
    /** 交流道提前幾公尺出現：國道主線、其他（匝道、快速道路、市區高架） */
    val FORK_FAR = listOf(600, 800, 1000)
    val FORK_NEAR = listOf(300, 400, 600)
    fun forkFar(c: Context) = sp(c).getInt("forkFar", 800).let { if (it in FORK_FAR) it else 800 }
    fun setForkFar(c: Context, v: Int) = put(c, "forkFar", v)
    fun forkNear(c: Context) = sp(c).getInt("forkNear", 400).let { if (it in FORK_NEAR) it else 400 }
    fun setForkNear(c: Context, v: Int) = put(c, "forkNear", v)
    /** Google 語音的聲音名稱；空字串 = 預設（Google 小姐） */
    fun voiceName(c: Context) = sp(c).getString("voiceName", "") ?: ""
    fun setVoiceName(c: Context, v: String) = sp(c).edit().putString("voiceName", v).apply()
    fun url(c: Context) = sp(c).getString("url", null)?.takeIf { it.isNotBlank() } ?: CameraRepo.DEFAULT_URL
    fun setUrl(c: Context, v: String) = sp(c).edit().putString("url", v).apply()
}
