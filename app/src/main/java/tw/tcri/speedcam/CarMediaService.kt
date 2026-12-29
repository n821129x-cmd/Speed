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
    private var lastKey = ""

    fun get(ctx: Context): MediaSession {
        session?.let { return it }
        val app = ctx.applicationContext
        return MediaSession(app, "SpeedCam").also { s ->
            session = s
            s.setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    Prefs.setCarAlerts(app, true)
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
                override fun onPause() = onStop()

                override fun onStop() {
                    Prefs.setCarAlerts(app, false)
                    if (DriveBus.running) SpeedService.setPaused(true)
                }
                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action.substringBefore(':')) {
                        MUTE -> Prefs.setSound(app, if (Prefs.sound(app) == Prefs.SOUND_OFF) Prefs.SOUND_VOICE else Prefs.SOUND_OFF)
                        START_STOP -> if (DriveBus.running && !DriveBus.paused) onStop() else onPlay()
                        LEVEL -> Prefs.setLevel(app, (Prefs.level(app).ordinal + 1) % 3)
                    }
                    publish(app)
                    DriveBus.notifyChanged()
                }
            })
        }
    }

    /**
     * 連上車機就直接顯示時速，不必先按播放；提醒開或關沿用上次的選擇。
     * 系統不允許從背景啟動時，維持等待，由使用者按播放。
     */
    fun autoStart(ctx: Context) {
        if (DriveBus.running || !SpeedService.canStart(ctx)) return
        try {
            SpeedService.fromCar = !DriveBus.appVisible
            DriveBus.paused = !Prefs.carAlerts(ctx)
            SpeedService.start(ctx.applicationContext)
        } catch (e: Exception) { DriveBus.paused = false; SpeedService.fromCar = false }
    }

    /** 主按鈕由 Android Auto 繪製：只宣告「停止」不宣告「暫停」，進行中就會是 ■ 而不是 ❚❚ */
    private const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_PLAY_FROM_MEDIA_ID

    /** 不換行空白：真的留空時，車機會改顯示「未知」之類的字 */
    private const val BLANK = "\u00A0"

    /**
     * 圖片下方的小字。時速、距離、速限在圖上已經很大，這裡不重複，
     * 只放圖上沒有的資訊；沒有就留白。
     */
    private fun carTitle(s: DriveState, nav: NavStep?): String = when {
        nav != null -> nav.place
        !DriveBus.running -> "按 START 開始"
        !DriveBus.hasFix -> "等待 GPS 訊號"
        DriveBus.paused -> "提醒已停止"
        s.cam != null -> s.cam.name
        s.passed != null -> s.passed.name
        s.section != null -> s.section.keepBelow?.takeIf { s.section.over }?.let { "請維持 $it 以下" } ?: s.section.cam.name
        else -> NavBus.step?.place.orEmpty()
    }.ifBlank { BLANK }

    fun publish(ctx: Context) {
        val s = get(ctx)
        val st = DriveBus.state
        val nav = NavBus.step?.takeIf { Card.navFirst(st, it) }
        val active = DriveBus.running && !DriveBus.paused
        val title = carTitle(st, nav)
        val sound = Prefs.sound(ctx) != Prefs.SOUND_OFF
        val level = Prefs.level(ctx)
        val key = "$title|${DriveBus.hasFix}|${st.speed}|${Texts.line(st, DriveBus.hasFix)}|${st.over}|$active|${DriveBus.running}|" +
                "${NavBus.step?.let { Texts.navTitle(it) }}|$sound|$level|${Prefs.carBackground(ctx)}|${NavBus.icon?.generationId}"
        if (key == lastKey) return
        lastKey = key

        s.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, BLANK)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, BLANK)
                .apply {
                    if (Prefs.carBackground(ctx) == 0) putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, ArtRenderer.card(ctx))
                    else {      // 試驗：小圖放時速，大圖（可能被拿去當背景）只給底色
                        putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, ArtRenderer.card(ctx))
                        putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, ArtRenderer.plain())
                    }
                }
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
