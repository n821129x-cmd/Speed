package tw.tcri.speedcam

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.VolumeShaper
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
        /** 兩聲相隔 0.35 秒，第二聲之後停 1.5 秒再響下一組 */
        private const val PAIR_EVERY_MS = 350L + 1500L
    }

    private var tts: TextToSpeech? = null
    var engineInUse: String = "初始化中"; private set
    var ready = false; private set

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun init(onReady: (() -> Unit)? = null) {
        warm()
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

    // ---------- 音訊焦點：播報時音樂暫停或變小聲（設定可選），講完自動恢復 ----------

    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var pending = 0
    private var held = false
    private fun request(gain: Int) = AudioFocusRequest.Builder(gain).setAudioAttributes(attrs).build()
    private val pauseMusic = request(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    /** 音樂照放，由系統調小聲，講完調回來 */
    private val duckMusic = request(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
    /** 這一次用的是哪一種；中途改設定時，還的要是同一個 */
    private var focus = pauseMusic
    private val release = Runnable {
        if (pending <= 0 && held && !looping) { audio.abandonAudioFocusRequest(focus); held = false }
    }

    /** 提示音與語音開始前呼叫；沒有語音時，ms 毫秒後自動釋放 */
    private fun holdMusic(ms: Long) {
        main.removeCallbacks(release)
        if (!held) {
            focus = if (Prefs.duck(ctx)) duckMusic else pauseMusic
            held = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        main.postDelayed(release, ms)
    }

    // ---------- 提示音 ----------

    /** 還在響的聲音，最後一個是最新的 */
    private val live = ArrayList<AudioTrack>()
    /** 語音或下一個提示音可以接著開始的時間；低沉的提示音這時還有尾音 */
    private var chimeEnds = 0L

    /** 換提示音風格後先在背景算好 */
    fun warm() {
        val t = Prefs.tone(ctx)
        kotlin.concurrent.thread(priority = Thread.MIN_PRIORITY) {
            try { Chime.loadPiano(t) { m -> ctx.assets.open("piano/$m.raw").use { it.readBytes() } } }
            catch (e: Exception) { android.util.Log.w("SpeedCam", "琴音載入失敗，改用合成音", e) }
            Chime.warm(t)
        }
    }

    // ---------- 第二段提醒：漸近音越近越急，其他風格兩聲一組，一直響到通過 ----------

    private var looping = false
    /** 正在第二段距離內，兩聲重複中 */
    val nearing get() = looping
    /** 最近一次確認還在接近的時間；定位中斷就會停 */
    @Volatile private var loopSeen = 0L
    private var lastPair = 0L
    /** 這一輪重複了幾組（漸近音是響了幾聲），測試用 */
    @Volatile var pairs = 0; private set

    /** 設定頁示範中：行車的狀態先不要蓋掉示範 */
    private var demoing = false

    /**
     * 每次定位呼叫一次：還在第二段距離內就傳 true，通過、轉走、暫停傳 false。
     * 漸近音要知道還有多遠：left 公尺、從 from 公尺開始、時速 kmh
     */
    fun near(on: Boolean, demo: Boolean = false, left: Int = 0, from: Int = 200, kmh: Int = 0) {
        if (demoing && looping && !demo) return
        demoing = demo
        if (!on || Prefs.sound(ctx) == Prefs.SOUND_OFF) { stopLoop(); return }
        loopSeen = android.os.SystemClock.elapsedRealtime()
        gap = Gap(left, maxOf(1, from), kmh, loopSeen)
        if (looping) return
        looping = true; pairs = 0
        if (Prefs.tone(ctx) == Tone.RADAR) startRadar() else main.post(loop)
    }

    private class Gap(val left: Int, val from: Int, val kmh: Int, val at: Long) {
        /** 1 = 剛進入，0 = 到了。兩次定位之間用時速推算，節奏才會平順 */
        fun far(now: Long) = ((left - kmh / 3.6 * (now - at) / 1000) / from).coerceIn(0.0, 1.0)
    }
    @Volatile private var gap = Gap(0, 1, 0, 0L)
    /** 第幾次開始；停下或重新開始時會變，舊的那條就自己結束，不會兩條一起響 */
    @Volatile private var radarId = 0

    /** 漸近音用一條連續的聲音播，不是一聲一聲開關：車機切換音源才不會吃掉開頭，快的時候也不會亂掉 */
    private fun startRadar() {
        val id = ++radarId
        holdMusic(3000)
        val volume = Prefs.gain(ctx); val head = maxOf(0L, chimeEnds - loopSeen) + Chime.LEAD_MS
        kotlin.concurrent.thread(name = "radar", priority = Thread.MAX_PRIORITY) {
            val r = Radar(); val n = r.rate / 50; var t: AudioTrack? = null
            try {
                val size = maxOf(n * 2 * 6, AudioTrack.getMinBufferSize(r.rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))
                t = AudioTrack.Builder().setAudioAttributes(attrs)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(r.rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(size).build()
                t.setVolume(volume); t.play()
                var quiet = (head / 20).toInt()                 // 等前一個提示音響完
                while (radarId == id) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - loopSeen > 3000) { main.post { stopLoop() }; break }
                    val b = if (quiet-- > 0) ShortArray(n) else r.block(n, gap.far(now), if (pending > 0) .4f else 1f)
                    pairs = r.count
                    if (t.write(b, 0, n) < 0) break
                }
                t.write(ShortArray(size / 2), 0, size / 2)      // 把最後一聲播完再關
                t.stop()
            } catch (e: Exception) { android.util.Log.w("SpeedCam", "漸近音播放失敗", e) }
            finally { runCatching { t?.release() } }
        }
    }

    private fun stopLoop() {
        if (!looping) return
        looping = false; radarId++
        main.removeCallbacks(loop)
        main.removeCallbacks(release); main.postDelayed(release, maxOf(0L, chimeEnds - android.os.SystemClock.elapsedRealtime()) + 900)
        android.util.Log.i("SpeedCam", "靠近提示音結束，響了 $pairs 次")
    }

    private val loop = object : Runnable {
        override fun run() {
            if (!looping) return
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - loopSeen > 3000) { stopLoop(); return }
            // 固定節奏一直響，語音插在兩組中間；語音還沒講完時兩聲放輕，不蓋過語音。別的提示音則等它響完
            val wait = maxOf(lastPair + PAIR_EVERY_MS - now, chimeEnds - now)
            if (wait > 0) { main.postDelayed(this, wait); return }
            pairs++
            chime(listOf(Chime.NEAR), if (pending > 0) .45f else 1f)
            main.postDelayed(this, PAIR_EVERY_MS)
        }
    }

    /** 依序播放提示音，和語音走同一個導航聲道。前一個還沒響完就排在後面；超速警告直接插隊 */
    fun chime(list: List<Chime>, level: Float = 1f) {
        if (list.isEmpty()) return
        val now = android.os.SystemClock.elapsedRealtime()
        val urgent = Chime.OVER in list
        val wait = if (urgent) 0L else maxOf(0L, chimeEnds - now)
        if (urgent) live.forEach { fade(it, 0f, 60) }
        else live.lastOrNull()?.let { old -> main.postDelayed({ fade(old, 0f, 300) }, wait) }
        if (Chime.NEAR in list) lastPair = now + wait
        val tone = Prefs.tone(ctx)
        val s = Chime.mix(list, tone, wait.toInt())
        holdMusic(s.cueMs + if (tone == Tone.BEEP) 500L else 900L)      // 音樂在尾音中就回來
        try {
            val t = AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(s.rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(s.pcm.size * 2).build()
            t.write(s.pcm, 0, s.pcm.size)
            t.setVolume(Prefs.gain(ctx) * level)
            t.play()
            live.add(t)
            main.postDelayed({ live.remove(t); runCatching { t.release() } }, s.ms + 1000L)
            chimeEnds = now + s.cueMs
        } catch (e: Exception) { android.util.Log.w("SpeedCam", "提示音播放失敗", e) }
    }

    /** 平順地降低音量，不會有爆音 */
    private fun fade(t: AudioTrack, to: Float, ms: Long) {
        runCatching {
            t.createVolumeShaper(VolumeShaper.Configuration.Builder().setDuration(ms)
                .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
                .setCurve(floatArrayOf(0f, 1f), floatArrayOf(1f, to)).build()).apply(VolumeShaper.Operation.PLAY)
        }
    }

    private fun finished() = main.post {
        pending = maxOf(0, pending - 1)
        main.removeCallbacks(release)
        main.postDelayed(release, 500)
    }

    /** urgent = true 會插隊蓋掉正在播的內容（超速警告用） */
    fun say(text: String, urgent: Boolean = false) {
        if (!ready) return
        // 等提示音的音都出來了再開口，尾音同時收小，聽得清楚又不必等它整個響完
        val wait = maxOf(0L, chimeEnds - android.os.SystemClock.elapsedRealtime())
        holdMusic(wait + 1500)
        live.lastOrNull()?.let { t -> main.postDelayed({ fade(t, .25f, 350) }, wait) }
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
        live.forEach { runCatching { it.release() } }; live.clear()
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
