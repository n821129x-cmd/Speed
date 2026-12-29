package tw.tcri.speedcam

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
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
 * 車機會走導航聲道。提示音也走同一個聲道，音量才會一致。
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

    // ---------- 音訊焦點：播報時音樂自動暫停，講完自動恢復 ----------

    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var pending = 0
    private var held = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attrs).build()
    private val release = Runnable {
        if (pending <= 0 && held) { audio.abandonAudioFocusRequest(focus); held = false }
    }

    /** 提示音與語音開始前呼叫；沒有語音時，ms 毫秒後自動釋放 */
    private fun holdMusic(ms: Long) {
        main.removeCallbacks(release)
        if (!held) held = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        main.postDelayed(release, ms)
    }

    // ---------- 提示音 ----------

    private var track: AudioTrack? = null
    private var chimeEnds = 0L

    /** 依序播放提示音，和語音走同一個導航聲道。前一個還沒響完就排在後面；超速警告直接插隊 */
    fun chime(list: List<Chime>) {
        if (list.isEmpty()) return
        val now = android.os.SystemClock.elapsedRealtime()
        val wait = if (Chime.OVER in list) 0L else maxOf(0L, chimeEnds - now)
        if (wait == 0L) dropTrack()
        val gain = Prefs.gain(ctx)
        val parts = listOf(ShortArray((wait * Chime.RATE / 1000).toInt())) + list.map { it.pcm(gain) }
        val pcm = ShortArray(parts.sumOf { it.size })
        var i = 0
        for (p in parts) { p.copyInto(pcm, i); i += p.size }
        val ms = pcm.size * 1000L / Chime.RATE
        holdMusic(ms + 500)
        try {
            val t = AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(Chime.RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
            t.write(pcm, 0, pcm.size)
            t.play()
            track = t
            main.postDelayed({ if (track === t) track = null; runCatching { t.release() } }, ms + 1000)
            chimeEnds = now + ms
        } catch (e: Exception) { android.util.Log.w("SpeedCam", "提示音播放失敗", e) }
    }

    private fun dropTrack() { track?.let { runCatching { it.pause(); it.flush() } }; track = null }

    private fun finished() = main.post {
        pending = maxOf(0, pending - 1)
        main.removeCallbacks(release)
        main.postDelayed(release, 500)
    }

    /** urgent = true 會插隊蓋掉正在播的內容（超速警告用） */
    fun say(text: String, urgent: Boolean = false) {
        if (!ready) return
        // 等提示音響完再開口，兩個聲音才不會疊在一起
        val wait = maxOf(0L, chimeEnds - android.os.SystemClock.elapsedRealtime())
        holdMusic(wait + 1500)
        var mode = if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        if (wait > 0) {
            pending++
            if (tts?.playSilentUtterance(wait, mode, "w${System.nanoTime()}") != TextToSpeech.SUCCESS) finished()
            mode = TextToSpeech.QUEUE_ADD
        }
        pending++
        val r = tts?.speak(text, mode, null, "u${System.nanoTime()}")
        if (r != TextToSpeech.SUCCESS) finished()
    }

    fun shutdown() {
        dropTrack()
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
