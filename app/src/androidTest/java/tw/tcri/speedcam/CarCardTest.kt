package tw.tcri.speedcam

import android.Manifest
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 用和 Android Auto 相同的介面（MediaBrowser／MediaController）操作小卡片 */
@RunWith(AndroidJUnit4::class)
class CarCardTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext

    @Before fun grant() {
        val p = arrayListOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        p.forEach { ins.uiAutomation.grantRuntimePermission(ctx.packageName, it) }
    }

    private fun until(what: String, ms: Long = 8000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(100) }
        fail("逾時：$what")
    }

    @Test fun browsePlaySwitchPause() {
        val connected = CountDownLatch(1); val loaded = CountDownLatch(1)
        var items: List<MediaBrowser.MediaItem> = emptyList()
        lateinit var b: MediaBrowser
        ins.runOnMainSync {
            b = MediaBrowser(ctx, ComponentName(ctx, CarMediaService::class.java), object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() { connected.countDown() }
            }, null)
            b.connect()
        }
        assertTrue("車機無法連線", connected.await(8, TimeUnit.SECONDS))
        ins.runOnMainSync {
            b.subscribe(b.root, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(id: String, c: MutableList<MediaBrowser.MediaItem>) { items = c; loaded.countDown() }
            })
        }
        assertTrue("清單沒有內容", loaded.await(8, TimeUnit.SECONDS))
        assertTrue(items.single().isPlayable)

        val c = MediaController(ctx, b.sessionToken)
        c.transportControls.playFromMediaId(items.single().mediaId, null)
        until("播放") { c.playbackState?.state == PlaybackState.STATE_PLAYING && DriveBus.running }
        assertFalse("小字不可重複時速", c.metadata!!.getString(MediaMetadata.METADATA_KEY_TITLE).contains("km/h"))
        assertNotNull(c.metadata!!.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))

        val before = Prefs.level(ctx)
        c.transportControls.sendCustomAction("switch_level:AUTO", null)
        until("切換高架平面") { Prefs.level(ctx) != before }
        until("按鈕圖示跟著換") { c.playbackState!!.customActions.first().icon != R.drawable.ic_level_auto }
        // 反方向：手機上改，車機也要跟著變
        ins.runOnMainSync { Prefs.setLevel(ctx, AlertEngine.Level.GROUND.ordinal); CarSession.publish(ctx) }
        until("手機切換後車機同步") { c.playbackState!!.customActions.first().icon == R.drawable.ic_level_ground }
        c.transportControls.sendCustomAction("toggle_sound:true", null)
        until("關閉聲音") { Prefs.sound(ctx) == Prefs.SOUND_OFF }

        assertEquals("進行中要顯示停止鍵", 0L, c.playbackState!!.actions and PlaybackState.ACTION_PAUSE)
        assertEquals("STOP", c.playbackState!!.customActions.last().name)
        c.transportControls.stop()
        until("停止後仍在跑時速") { c.playbackState?.state == PlaybackState.STATE_PAUSED && DriveBus.running && DriveBus.paused }
        // 有餵 GPS 時：暫停中時速要持續更新，而且完全不提醒
        val said = Announcer.get(ctx).played
        val seen = HashSet<Int>()
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            if (DriveBus.hasFix) seen.add(DriveBus.state.speed)
            assertEquals(PlaybackState.STATE_PAUSED, c.playbackState!!.state)
            Thread.sleep(200)
        }
        android.util.Log.i("SpeedCam", "暫停中顯示的時速：$seen，提醒次數：${Announcer.get(ctx).played - said}")
        assertEquals(said, Announcer.get(ctx).played)

        assertEquals("START", c.playbackState!!.customActions.last().name)
        c.transportControls.sendCustomAction("start_stop:false", null)
        until("按 START 恢復") { DriveBus.running && !DriveBus.paused && c.playbackState?.state == PlaybackState.STATE_PLAYING }
        c.transportControls.pause()
        until("暫停鍵與 STOP 相同") { DriveBus.paused }
        SpeedService.stop(ctx)
        until("結束") { !DriveBus.running && !DriveBus.paused }
        ins.runOnMainSync { b.disconnect() }
        Prefs.setLevel(ctx, 0); Prefs.setSound(ctx, Prefs.SOUND_VOICE)
    }
}
