package tw.tcri.speedcam

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 真的連網下載一次專案裡的最新資料 */
@RunWith(AndroidJUnit4::class)
class AutoUpdateTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val sp = ctx.getSharedPreferences("speedcam", Context.MODE_PRIVATE)
    private val file = File(ctx.filesDir, "cameras_v2.csv")

    @Test fun downloadsOncePerDay() {
        sp.edit().remove("data_checked").commit(); file.delete()
        CameraRepo.load(ctx)
        assertEquals("內建", CameraRepo.sourceNote)
        val done = CountDownLatch(1)
        CameraRepo.autoUpdate(ctx) { done.countDown() }
        assertTrue("沒有下載成功", done.await(60, TimeUnit.SECONDS))
        assertTrue(file.length() > 100_000)
        assertTrue(CameraRepo.count > 2000)
        assertTrue(CameraRepo.sourceNote, CameraRepo.sourceNote.startsWith("更新於"))

        val again = CountDownLatch(1)          // 同一天不重複下載
        CameraRepo.autoUpdate(ctx) { again.countDown() }
        assertFalse(again.await(4, TimeUnit.SECONDS))
    }

    @Test fun brokenSourceKeepsOldData() {
        CameraRepo.load(ctx)
        val n = CameraRepo.count
        try {
            CameraRepo.update(ctx, "https://raw.githubusercontent.com/n821129x-cmd/Speed/main/no-such-file.csv", guard = true)
            fail("應該失敗")
        } catch (e: IllegalStateException) { }
        assertEquals(n, CameraRepo.count)
    }
}
