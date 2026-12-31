package tw.tcri.speedcam

import android.content.Context
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.service.media.MediaBrowserService

/**
 * Android Auto 入口。
 * Android Auto 不允許一般 App 自由繪圖，但音樂類 App 會顯示在分割畫面的小卡片，
 * 因此以「媒體」身分提供內容：標題＝時速，副標＝前方測速點，封面＝即時繪製的時速圖。
 * 卡片本身不播放聲音；只有告警出聲時才讓音樂暫停，講完恢復。
 */
class CarMediaService : MediaBrowserService() {

    override fun onCreate() {
        super.onCreate()
        CarLink.watch(this)
        sessionToken = CarSession.get(this).sessionToken
        CarSession.publish(this)
    }

    override fun onGetRoot(pkg: String, uid: Int, hints: Bundle?): BrowserRoot? {
        if (pkg != packageName && pkg !in ALLOWED) return null
        if (pkg == GEARHEAD) CarSession.autoStart(this)
        return BrowserRoot("root", null)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) {
        val d = MediaDescription.Builder()
            .setMediaId("speed")
            .setTitle("START 測速提醒")
            .setSubtitle("顯示時速與前方測速點")
            .setIconBitmap(ArtRenderer.appIcon(this))
            .build()
        result.sendResult(mutableListOf(MediaBrowser.MediaItem(d, MediaBrowser.MediaItem.FLAG_PLAYABLE)))
    }

    private companion object {
        const val GEARHEAD = "com.google.android.projection.gearhead"
        /** 只開放車機與系統元件連線，避免其他 App 取得時速 */
        val ALLOWED = setOf(
            GEARHEAD,
            "com.google.android.googlequicksearchbox",
            "com.google.android.carassistant",
            "com.google.android.wearable.app",
            "com.android.systemui",
            "com.android.bluetooth"
        )
    }
}

object CarSession {
    private const val MUTE = "toggle_sound"
    private const val LEVEL = "switch_level"
    private const val START_STOP = "start_stop"
    private var session: MediaSession? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** 助理正在聽或正在說 */
    private fun assistant(ctx: Context): Boolean = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.activeRecordingConfigurations.any { it.clientAudioSource == android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION } ||
                am.activePlaybackConfigurations.any { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_ASSISTANT }
    } catch (_: Exception) { false }
    private var lastKey = ""

    fun get(ctx: Context): MediaSession {
        session?.let { return it }
        val app = ctx.applicationContext
        return MediaSession(app, "SpeedCam").also { s ->
            session = s
            s.setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    if (DriveBus.running) { SpeedService.setPaused(false); return }
                    if (!SpeedService.canStart(app)) {
                        error(app, "請在手機開啟測速提醒並滑動啟動；要從車機啟動，請把定位改為「一律允許」")
                        return
                    }
                    try { SpeedService.fromCar = !DriveBus.appVisible; SpeedService.start(app) }
                    catch (e: Exception) { error(app, "請先在手機開啟 App，滑動啟動一次") }
                }
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) = onPlay()
                override fun onPlayFromSearch(query: String?, extras: Bundle?) = onPlay()
                /** STOP＝停止提醒，時速照樣跑；車機中斷連線後才整個結束 */
                override fun onStop() {
                    if (DriveBus.running) SpeedService.setPaused(true)
                }
                /**
                 * 叫 Google 助理時，系統會請正在播放的媒體先暫停。這不是使用者按 STOP，提醒要照常。
                 * 暫停可能比助理開始收音早一點到，等 0.8 秒再判斷。
                 */
                override fun onPause() {
                    main.postDelayed({ if (assistant(app)) android.util.Log.i("SpeedCam", "助理使用中，不停止提醒") else onStop() }, 800)
                }
                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action.substringBefore(':')) {
                        MUTE -> Prefs.setSound(app, if (Prefs.sound(app) == Prefs.SOUND_OFF) Prefs.SOUND_VOICE else Prefs.SOUND_OFF)
                        START_STOP -> if (DriveBus.running && !DriveBus.paused) onStop() else onPlay()
                        LEVEL -> Prefs.setLevel(app, (Prefs.level(app).ordinal + 1) % AlertEngine.Level.values().size)
                    }
                    publish(app)
                    DriveBus.notifyChanged()
                }
            })
        }
    }

    /** 連上車機就自動開始提醒，不必先按 START。系統不允許從背景啟動時，在手機上留一則通知，點一下即可啟動 */
    fun autoStart(ctx: Context) {
        if (!Prefs.carAuto(ctx) || DriveBus.running) return
        if (!SpeedService.canStart(ctx)) { SpeedService.askToOpen(ctx); return }
        try {
            SpeedService.fromCar = !DriveBus.appVisible
            DriveBus.paused = false
            SpeedService.start(ctx.applicationContext)
        } catch (e: Exception) {
            android.util.Log.w("SpeedCam", "無法從背景啟動", e)
            SpeedService.fromCar = false
            SpeedService.askToOpen(ctx)
        }
    }

    /** 主按鈕由 Android Auto 繪製：只宣告「停止」不宣告「暫停」，進行中就會是 ■ 而不是 ❚❚ */
    private const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_PLAY_FROM_MEDIA_ID

    /** 不換行空白：真的留空時，車機會改顯示「未知」之類的字 */
    private const val BLANK = "\u00A0"

    /**
     * 框框下方的文字：第一行是什麼狀況，第二行是大概地點；沒事時第二行顯示天氣。
     * 時速、距離、速限在圖上已經很大，這裡不重複；也不放每秒會變的數字，避免文字一直閃。
     */
    internal fun carText(s: DriveState, nav: NavStep?, weather: String, road: RoadPic? = null): Pair<String, String> = when {
        road != null -> road.note to road.fork.road
        nav != null -> nav.place to ""
        !DriveBus.running -> "按 START 開始" to ""
        !DriveBus.hasFix -> "等待 GPS 訊號" to ""
        DriveBus.paused -> "提醒已停止" to weather
        s.cam != null -> (if (s.over) "超速，請減速" else s.cam.kind.label) to PlaceName.rough(s.cam.name)
        s.passed != null -> PlaceName.rough(s.passed.name) to weather                  // 「已通過」寫在圖上
        s.section != null -> (if (!s.section.over) "區間測速" else s.section.keepBelow?.let { "請維持 $it 以下" } ?: "區間超速，請減速") to PlaceName.rough(s.section.cam.name)
        else -> "沒有測速" to weather
    }.let { (a, b) -> a.ifBlank { BLANK } to b.ifBlank { BLANK } }

    fun publish(ctx: Context) {
        val s = get(ctx)
        val st = DriveBus.state
        val road = Card.road(st)
        val nav = NavBus.step?.takeIf { road == null && Card.navFirst(st, it) }
        val active = DriveBus.running && !DriveBus.paused
        val (title, place) = carText(st, nav, NavBus.hint(ctx) ?: Weather.line(ctx), road)
        val sound = Prefs.sound(ctx) != Prefs.SOUND_OFF
        val level = Prefs.level(ctx)
        // 交流道圖：底圖一個路口只畫一次，一秒換一格箭頭
        val key = if (road != null) "road|${road.key}|${if (road.match.result == NavMatch.Result.SAME) ArtRenderer.frameNow() else 0}|$title|$active|$sound|$level" else "$title|$place|${DriveBus.hasFix}|${st.speed}|${Texts.line(st, DriveBus.hasFix)}|${st.over}|$active|${DriveBus.running}|" +
                "${NavBus.step?.let { Texts.navTitle(it) }}|$sound|$level|${NavBus.icon?.generationId}|" + CardPart.values().joinToString("") { "${Prefs.cardStyle(ctx, it).ordinal}" }
        if (key == lastKey) return
        lastKey = key

        s.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, place)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, place)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, ArtRenderer.card(ctx))
                .build()
        )
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(ACTIONS)
                .setState(
                    if (active) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (active) 1f else 0f
                )
                // 左：高架／平面／AUTO，右：聲音，再右：START／STOP。代號帶狀態，車機才會確實換圖
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(
                        "$LEVEL:$level", when (level) {
                            AlertEngine.Level.AUTO -> "道路：AUTO"
                            else -> "道路：${level.label}"
                        },
                        when (level) {
                            AlertEngine.Level.AUTO -> R.drawable.ic_level_auto
                            AlertEngine.Level.UP -> R.drawable.ic_level_up
                            AlertEngine.Level.GROUND -> R.drawable.ic_level_ground
                            AlertEngine.Level.ALL -> R.drawable.ic_level_all
                        }
                    ).build()
                )
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(
                        "$MUTE:$sound", if (sound) "關閉聲音" else "開啟聲音",
                        if (sound) R.drawable.ic_voice_on else R.drawable.ic_voice_off
                    ).build()
                )
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(
                        "$START_STOP:$active", if (active) "STOP" else "START",
                        if (active) R.drawable.ic_stop else R.drawable.ic_start
                    ).build()
                )
                .build()
        )
        s.isActive = true
    }

    fun error(ctx: Context, msg: String) {
        lastKey = ""
        get(ctx).setPlaybackState(
            PlaybackState.Builder().setActions(ACTIONS)
                .setState(PlaybackState.STATE_ERROR, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f)
                .setErrorMessage(msg).build()
        )
    }
}
