package tw.tcri.speedcam

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

/**
 * 語音播報器。
 *
 * 優先使用 Google 語音服務（com.google.android.tts）——它的中文（臺灣）
 * 語音自然度遠優於各家 ROM 內建引擎（三星、小米自帶的中文常常是機械音或根本沒裝）。
 * 找不到或初始化失敗時，自動退回系統預設引擎。
 *
 * 音訊屬性設為 USAGE_ASSISTANCE_NAVIGATION_GUIDANCE，行為與導航語音一致：
 * 播報時只會把音樂「壓低」而不是整首停掉，藍牙車機也會走導航聲道。
 */
class Speaker(private val ctx: Context) {

    companion object {
        const val GOOGLE_TTS = "com.google.android.tts"
    }

    private var tts: TextToSpeech? = null
    var engineInUse: String = "初始化中"; private set
    var ready = false; private set

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun init(onReady: (() -> Unit)? = null) {
        if (isInstalled(GOOGLE_TTS)) {
            tts = TextToSpeech(ctx, { st ->
                if (st == TextToSpeech.SUCCESS && configure()) {
                    engineInUse = "Google 語音服務"
                    ready = true
                    onReady?.invoke()
                } else {
                    tts?.shutdown()
                    initDefault(onReady)
                }
            }, GOOGLE_TTS)
        } else {
            initDefault(onReady)
        }
    }

    private fun initDefault(onReady: (() -> Unit)?) {
        tts = TextToSpeech(ctx) { st ->
            if (st == TextToSpeech.SUCCESS && configure()) {
                engineInUse = tts?.defaultEngine ?: "系統預設引擎"
                ready = true
                onReady?.invoke()
            } else {
                engineInUse = "無可用語音引擎"
                ready = false
            }
        }
    }

    /** 設定語言與音訊屬性；中文不可用就回 false */
    private fun configure(): Boolean {
        val t = tts ?: return false
        t.setAudioAttributes(attrs)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { finished() }
            override fun onStop(id: String?, interrupted: Boolean) { finished() }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { finished() }
            override fun onError(id: String?, code: Int) { finished() }
        })
        val r = t.setLanguage(Locale.TAIWAN)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (t.setLanguage(Locale.CHINESE) == TextToSpeech.LANG_NOT_SUPPORTED) return false
        }
        applyVoice()
        t.setSpeechRate(1.1f)   // 行車中稍快一點比較不擋事
        t.setPitch(1.0f)
        return true
    }

    /** 台灣中文的可用聲音；第一個是引擎預設（Google 小姐） */
    fun voices(): List<Voice> = try {
        val def = tts?.defaultVoice?.name
        tts?.voices.orEmpty()
            .filter { it.locale.language in setOf("zh", "cmn") && it.locale.country in setOf("TW", "TWN") }
            .filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            .sortedWith(compareBy({ it.name != def }, { it.isNetworkConnectionRequired }, { it.name }))
    } catch (e: Exception) { emptyList() }

    /** 套用使用者選的聲音；沒選或已移除就用引擎的台灣中文預設聲音 */
    fun applyVoice() {
        val want = Prefs.voiceName(ctx)
        val t = tts ?: return
        val v = if (want.isEmpty()) null else voices().firstOrNull { it.name == want }
        if (v != null) t.voice = v else t.setLanguage(Locale.TAIWAN)
    }

    val isGoogle get() = engineInUse == "Google 語音服務"

    private fun isInstalled(pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: Exception) {
        false
    }

    // ---------- 音訊焦點：播報時請音樂降低音量，講完立刻恢復 ----------

    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var pending = 0
    private var held = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs).build()
    private val release = Runnable {
        if (pending <= 0 && held) { audio.abandonAudioFocusRequest(focus); held = false }
    }

    /** 提示音與語音開始前呼叫；沒有語音時約 1.5 秒後自動釋放 */
    fun duck() {
        main.removeCallbacks(release)
        if (!held) held = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        main.postDelayed(release, 1500)
    }

    private fun finished() = main.post {
        pending = maxOf(0, pending - 1)
        main.removeCallbacks(release)
        main.postDelayed(release, 300)
    }

    /** urgent = true 會插隊蓋掉正在播的內容（超速警告用） */
    fun say(text: String, urgent: Boolean = false) {
        if (!ready) return
        duck()
        pending++
        val r = tts?.speak(
            text,
            if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
            null,
            "u${System.nanoTime()}"
        )
        if (r != TextToSpeech.SUCCESS) finished()
    }

    fun shutdown() {
        tts?.stop(); tts?.shutdown(); tts = null; ready = false
    }

    /** 引導使用者去 Play 商店安裝 Google 語音服務 */
    fun installGoogleTtsIntent(): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            data = android.net.Uri.parse("market://details?id=$GOOGLE_TTS")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /** 開啟系統「文字轉語音輸出」設定頁（可切換引擎、下載語音包） */
    fun ttsSettingsIntent(): Intent =
        Intent("com.android.settings.TTS_SETTINGS").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
