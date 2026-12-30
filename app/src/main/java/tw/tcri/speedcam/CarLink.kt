package tw.tcri.speedcam

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.car.app.connection.CarConnection

/**
 * 偵測 Android Auto 連線：連上就自動開始提醒，拔線就把整個 App 關掉。
 *
 * App 沒開著時要靠「通知存取」（NavListener）常駐等候；沒開通知存取的話，
 * 只有在車機打開測速提醒的卡片時才會啟動。只在主執行緒使用。
 */
object CarLink {
    /** 無線連線偶爾瞬斷，等一下再關 */
    private const val LOST_MS = 12_000L

    var connected = false; private set
    private var watching = false
    private val handler = Handler(Looper.getMainLooper())

    fun watch(ctx: Context) {
        if (watching) return
        watching = true
        val app = ctx.applicationContext
        try {
            CarConnection(app).type.observeForever { set(app, it != null && it != CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        } catch (e: Exception) { watching = false }
    }

    private fun set(app: Context, on: Boolean) {
        if (on == connected) return
        connected = on
        DriveBus.notifyChanged()        // 手機螢幕要不要常亮跟著改
        handler.removeCallbacksAndMessages(null)
        android.util.Log.i("SpeedCam", if (on) "車機已連線" else "車機已中斷")
        if (on) CarSession.autoStart(app)
        else handler.postDelayed({ lost(app) }, LOST_MS)
    }

    private fun lost(app: Context) {
        if (connected) return
        if (Prefs.carAuto(app)) {
            SpeedService.stop(app)
            MainActivity.close(app)
            android.util.Log.i("SpeedCam", "拔線，已關閉 App")
        } else if (SpeedService.fromCar || DriveBus.paused) SpeedService.stop(app)
    }
}
