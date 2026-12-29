package tw.tcri.speedcam

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** 扮演音樂 App：告警時應收到「暫停」，講完收到「恢復」 */
@RunWith(AndroidJUnit4::class)
class MusicPauseTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private val got = LinkedBlockingQueue<Int>()

    @Test fun musicPausesAndResumes() {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val music = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { got.add(it) }.build()
        ins.runOnMainSync { Announcer.get(ctx) }
        Thread.sleep(4000)      // 等語音引擎
        am.requestAudioFocus(music)
        for (mode in listOf(Prefs.SOUND_VOICE, Prefs.SOUND_BEEP)) {
            Prefs.setSound(ctx, mode)
            ins.runOnMainSync { Announcer.get(ctx).play(Alert.Approach(Cam("m", Kind.FIXED, "測試", 0.0, 0.0, 60, null), 500)) }
            assertEquals("暫停", AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, got.poll(5, TimeUnit.SECONDS))
            val t = System.currentTimeMillis()
            assertEquals("恢復", AudioManager.AUDIOFOCUS_GAIN, got.poll(20, TimeUnit.SECONDS))
            android.util.Log.i("SpeedCam", "音樂暫停 ${System.currentTimeMillis() - t} 毫秒後恢復（聲音模式 $mode）")
        }
        // 靜音時不打擾音樂
        Prefs.setSound(ctx, Prefs.SOUND_OFF)
        ins.runOnMainSync { Announcer.get(ctx).play(Alert.Overspeed(80, 60)) }
        assertEquals(null, got.poll(3, TimeUnit.SECONDS))
        Prefs.setSound(ctx, Prefs.SOUND_VOICE)
        am.abandonAudioFocusRequest(music)
    }
}
