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
 * 不播放任何聲音，也不搶音訊焦點，不會中斷音樂。
 */
class CarMediaService : MediaBrowserService() {

    override fun onCreate() {
        super.onCreate()
        sessionToken = CarSession.get(this).sessionToken
        CarSession.publish(this)
    }

    override fun onGetRoot(pkg: String, uid: Int, hints: Bundle?): BrowserRoot? =
        if (pkg == packageName || pkg in ALLOWED) BrowserRoot("root", null) else null

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) {
        val d = MediaDescription.Builder()
            .setMediaId("speed")
            .setTitle("開始測速提醒")
            .setSubtitle("顯示時速與前方測速點")
            .setIconBitmap(ArtRenderer.idle(this))
            .build()
        result.sendResult(mutableListOf(MediaBrowser.MediaItem(d, MediaBrowser.MediaItem.FLAG_PLAYABLE)))
    }

    private companion object {
        /** 只開放車機與系統元件連線，避免其他 App 取得時速 */
        val ALLOWED = setOf(
            "com.google.android.projection.gearhead",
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
    private var session: MediaSession? = null
    private var lastKey = ""

    fun get(ctx: Context): MediaSession {
        session?.let { return it }
        val app = ctx.applicationContext
        return MediaSession(app, "SpeedCam").also { s ->
            session = s
            s.setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    if (DriveBus.running) return
                    if (!SpeedService.canStart(app)) {
                        error(app, "請在手機開啟測速提醒並滑動啟動；要從車機啟動，請把定位改為「一律允許」")
                        return
                    }
                    try { SpeedService.start(app) }
                    catch (e: Exception) { error(app, "請先在手機開啟 App，滑動啟動一次") }
                }
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) = onPlay()
                override fun onPlayFromSearch(query: String?, extras: Bundle?) = onPlay()
                override fun onPause() = SpeedService.stop(app)
                override fun onStop() = SpeedService.stop(app)
                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action) {
                        MUTE -> Prefs.setSound(app, if (Prefs.sound(app) == Prefs.SOUND_OFF) Prefs.SOUND_VOICE else Prefs.SOUND_OFF)
                        LEVEL -> Prefs.setLevel(app, (Prefs.level(app).ordinal + 1) % 3)
                    }
                    publish(app)
                    DriveBus.notifyChanged()
                }
            })
        }
    }

    private const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY_FROM_MEDIA_ID

    fun publish(ctx: Context) {
        val s = get(ctx)
        val st = DriveBus.state
        val nav = NavBus.step?.takeIf { Card.navFirst(st, it) }
        val active = DriveBus.running || nav != null
        val speed = if (DriveBus.hasFix) "${st.speed} km/h" else "-- km/h"
        val title = when {
            nav != null -> Texts.navTitle(nav)
            DriveBus.running -> speed
            else -> "測速提醒"
        }
        val line = when {
            nav != null -> listOf(nav.place, if (DriveBus.running) speed else "").filter { it.isNotEmpty() }.joinToString("・")
            DriveBus.running -> Texts.line(st, DriveBus.hasFix)
            else -> "按播放開始"
        }
        val sound = Prefs.sound(ctx) != Prefs.SOUND_OFF
        val level = Prefs.level(ctx)
        val key = "$title|$line|${st.over}|$active|$sound|$level|${NavBus.icon?.generationId}"
        if (key == lastKey) return
        lastKey = key

        s.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, line)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, line)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "測速提醒")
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
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(
                        LEVEL, "道路：${level.label}",
                        when (level) {
                            AlertEngine.Level.AUTO -> R.drawable.ic_level_auto
                            AlertEngine.Level.UP -> R.drawable.ic_level_up
                            AlertEngine.Level.GROUND -> R.drawable.ic_level_ground
                        }
                    ).build()
                )
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(
                        MUTE, if (sound) "關閉聲音" else "開啟聲音",
                        if (sound) R.drawable.ic_voice_on else R.drawable.ic_voice_off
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
