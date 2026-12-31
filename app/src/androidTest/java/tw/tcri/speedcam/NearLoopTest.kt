package tw.tcri.speedcam

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** 第二段提醒：兩聲一組重複到通過；語音只講一次；音樂全程暫停，通過後恢復 */
@RunWith(AndroidJUnit4::class)
class NearLoopTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext

    @Test fun repeatsUntilPassed() {
        val got = LinkedBlockingQueue<Int>()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val music = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { got.add(it) }.build()
        ins.runOnMainSync { Announcer.get(ctx) }
        Thread.sleep(4000)
        am.requestAudioFocus(music)
        val cam = Cam("n", Kind.FIXED, "測試", 0.0, 0.0, 60, null)
        for ((mode, least) in listOf(Prefs.SOUND_BEEP to 5, Prefs.SOUND_VOICE to 3)) {
            Prefs.setSound(ctx, mode); got.clear()
            val an = Announcer.get(ctx)
            ins.runOnMainSync { an.play(Alert.Near(cam, 200)); an.speaker.near(true) }
            for (i in 1..11) { Thread.sleep(1000); ins.runOnMainSync { an.speaker.near(true) } }
            val n = an.speaker.pairs
            android.util.Log.i("SpeedCam", "靠近 11 秒：第一組之後又響 $n 組（聲音模式 $mode）")
            assertTrue("模式 $mode 響了 $n 組", n in least..6)
            assertEquals("音樂只暫停一次，中間不可以又跑出來", listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), got.toList())
            ins.runOnMainSync { an.play(Alert.Passed(cam)); an.speaker.near(false) }
            got.clear(); val t = System.currentTimeMillis()
            assertEquals("通過後音樂恢復", AudioManager.AUDIOFOCUS_GAIN, got.poll(12, TimeUnit.SECONDS))
            android.util.Log.i("SpeedCam", "通過後 ${System.currentTimeMillis() - t} 毫秒音樂恢復（聲音模式 $mode）")
            Thread.sleep(2500); assertEquals("通過後不再響", n, an.speaker.pairs)
        }
        // 靠近時一直超速（中途講一次）：兩聲照樣重複
        Prefs.setSound(ctx, Prefs.SOUND_VOICE)
        ins.runOnMainSync { Announcer.get(ctx).run { play(Alert.Near(cam, 200)); speaker.near(true) } }
        for (i in 1..11) { Thread.sleep(1000); ins.runOnMainSync { Announcer.get(ctx).run { if (i % 8 == 4) play(Alert.Overspeed(80, 60)); speaker.near(true) } } }
        val m = Announcer.get(ctx).speaker.pairs
        android.util.Log.i("SpeedCam", "靠近 11 秒且超速：第一組之後又響 $m 組")
        assertTrue("超速時只響了 $m 組", m >= 2)
        ins.runOnMainSync { Announcer.get(ctx).speaker.near(false) }; got.clear(); assertEquals(AudioManager.AUDIOFOCUS_GAIN, got.poll(12, TimeUnit.SECONDS))
        // 定位中斷：3 秒沒有更新就自己停
        Prefs.setSound(ctx, Prefs.SOUND_BEEP); got.clear()
        ins.runOnMainSync { Announcer.get(ctx).speaker.near(true) }
        assertEquals(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, got.poll(3, TimeUnit.SECONDS))
        assertEquals("定位中斷要自動停", AudioManager.AUDIOFOCUS_GAIN, got.poll(9, TimeUnit.SECONDS))
        Prefs.setSound(ctx, Prefs.SOUND_VOICE)
        am.abandonAudioFocusRequest(music)
    }
}
