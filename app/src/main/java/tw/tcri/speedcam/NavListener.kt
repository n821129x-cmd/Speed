package tw.tcri.speedcam

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「走哪條」：讀取 Google Maps 的導航通知，把下一步講清楚。
 * 只處理 Google Maps；其他 App 的通知直接略過，不讀取內容。
 * 還沒開始提醒時，只記下文字（用來判斷在高架還是平面），不畫圖、不出聲、不寫紀錄，省電。
 */
class NavListener : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private var activeKey: String? = null

    override fun onListenerConnected() {
        CarLink.watch(this)      // 通知存取開著時系統會讓它常駐，正好用來等車機連線
        try { activeNotifications?.forEach { onNotificationPosted(it) } } catch (_: Exception) {}
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS) return
        val n = sbn.notification ?: return
        val live = DriveBus.running
        val x = n.extras
        if (n.flags and Notification.FLAG_ONGOING_EVENT == 0 || (n.category != null && n.category != Notification.CATEGORY_NAVIGATION)) {
            // 不是導航指示；留下紀錄，方便日後 Google 改格式時查原因
            if (live) NavLog.add(this, "（略過）" + x.getCharSequence(Notification.EXTRA_TITLE), x.getCharSequence(Notification.EXTRA_TEXT)?.toString(), "類別=${n.category}")
            return
        }
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = (x.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: x.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        if (live) NavLog.add(this, title, text, x.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        val step = NavParser.parse(title, text, NavBus.wasUp) ?: return
        val icon = if (!live) null else try { n.getLargeIcon()?.loadDrawable(this)?.let { d ->
            Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, 160, 160); d.draw(Canvas(it)) }
        } } catch (e: Exception) { null }
        activeKey = sbn.key
        main.post { NavBus.set(applicationContext, step, icon) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS || sbn.key != activeKey) return
        activeKey = null
        main.post { NavBus.set(applicationContext, null, null) }
    }

    override fun onListenerDisconnected() { main.post { NavBus.set(applicationContext, null, null) } }

    companion object {
        const val MAPS = "com.google.android.apps.maps"

        fun enabled(ctx: Context): Boolean =
            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                ?.split(':')?.any { ComponentName.unflattenFromString(it)?.packageName == ctx.packageName } == true
    }
}

/** 目前的導航下一步。只在主執行緒使用。 */
object NavBus {
    private var last: NavStep? = null
    private var pic: Bitmap? = null
    /** 還沒開始提醒時一律當作沒有導航；一啟動就接上最近的一步 */
    val step get() = if (DriveBus.running) last else null
    val icon get() = if (DriveBus.running) pic else null
    private val voice = NavAnnouncer()
    private val road = NavRoad()
    private var at = 0L
    /** 這則通知是幾秒前收到的 */
    fun age() = (android.os.SystemClock.elapsedRealtime() - at) / 1000
    val rerouting get() = step?.raw?.contains("重新規劃") == true
    /** 導航文字推得目前在上面還是平面 */
    val on get() = road.on
    /** 上一個不同的步驟還在國道或高架上。通知執行緒會讀 */
    @Volatile var wasUp = false; private set

    fun set(ctx: Context, s: NavStep?, i: Bitmap?) {
        last = s; pic = i; at = android.os.SystemClock.elapsedRealtime()
        road.next(s)
        if (s == null || s.action == NavStep.Action.TURN) wasUp = false else if (road.up) wasUp = true
        if (!DriveBus.running) return
        if (s != null) voice.next(s)?.let { if (Prefs.navVoice(ctx) && !DriveBus.paused && DriveBus.road?.match?.result != NavMatch.Result.DIFFERENT) Announcer.get(ctx).nav(it) }
        DriveBus.notifyChanged()
        CarSession.publish(ctx)
    }
}

/** 通知原文紀錄，只存在手機內，供修正判斷規則 */
object NavLog {
    private const val MAX = 60_000
    private var last = ""
    private fun file(c: Context) = File(c.filesDir, "nav_log.txt")

    @Synchronized
    fun add(c: Context, title: String?, text: String?, sub: String?) {
        val line = "標題=$title｜內文=$text｜附註=$sub"
        if (line == last) return
        last = line
        try {
            val f = file(c)
            if (f.length() > MAX) f.writeText(f.readText().takeLast(MAX / 2).substringAfter('\n'))
            f.appendText(SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) + " " + line + "\n")
        } catch (_: Exception) {}
    }

    @Synchronized fun read(c: Context): String = try { file(c).readText() } catch (e: Exception) { "" }
    @Synchronized fun clear(c: Context) { file(c).delete(); last = "" }
}
