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
        val (step, nav) = read(n)
        if (nav && step == null) {           // 正在導航，但拿不到路名與距離
            activeKey = sbn.key
            if (live) NavLog.add(this, "（讀不到）", fields(n), null)
            main.post { NavBus.blind(applicationContext) }
            return
        }
        if (n.flags and Notification.FLAG_ONGOING_EVENT == 0 || (n.category != null && n.category != Notification.CATEGORY_NAVIGATION)) {
            // 不是導航指示；留下紀錄，方便日後 Google 改格式時查原因
            if (live) NavLog.add(this, "（略過）" + x.getCharSequence(Notification.EXTRA_TITLE), x.getCharSequence(Notification.EXTRA_TEXT)?.toString(), "類別=${n.category}")
            return
        }
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = (x.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: x.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        if (live) NavLog.add(this, title, text, x.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        if (step == null) return
        val icon = if (!live) null else try { n.getLargeIcon()?.loadDrawable(this)?.let { d ->
            Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, 160, 160); d.draw(Canvas(it)) }
        } } catch (e: Exception) { null }
        activeKey = sbn.key
        if (icon != null) dump(icon, "$title｜$text")
        main.post { NavBus.set(applicationContext, step, icon) }
    }

    /** 錄製工具（tools/nav_record.sh）先建好 files/icons 才會存箭頭圖，平常不存 */
    private fun dump(b: Bitmap, text: String) {
        val d = File(filesDir, "icons"); if (!d.isDirectory) return
        try { File(d, "${System.currentTimeMillis()}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; File(d, "list.txt").appendText("${System.currentTimeMillis()} $text\n") } catch (_: Exception) {}
    }

    /** 讀出下一步；第二個值＝這是不是導航中的通知 */
    private fun read(n: Notification): Pair<NavStep?, Boolean> {
        val x = n.extras
        fun s(k: String) = try { x.getCharSequence(k)?.toString() } catch (_: Exception) { null }
        val sub = s(Notification.EXTRA_SUB_TEXT)
        val nav = n.flags and Notification.FLAG_ONGOING_EVENT != 0 &&
                (n.category == Notification.CATEGORY_NAVIGATION || n.group?.contains("navigation") == true || (sub != null && NavParser.isEta(sub)))
        val lines = try { x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it?.toString() } } catch (_: Exception) { null }.orEmpty()
        val p = NavParser.pick(s(Notification.EXTRA_TITLE), s(Notification.EXTRA_BIG_TEXT) ?: s(Notification.EXTRA_TEXT),
            if (nav) listOf(s(Notification.EXTRA_TITLE_BIG), s("android.shortCriticalText"), s(Notification.EXTRA_INFO_TEXT), s(Notification.EXTRA_SUMMARY_TEXT)) + lines + n.tickerText?.toString() else emptyList())
            ?: return null to nav
        return NavParser.parse(p.first, p.second, NavBus.wasUp) to nav
    }

    /** 讀不到時，記下通知裡到底有哪些文字欄位，方便查原因 */
    private fun fields(n: Notification): String = try {
        n.extras.keySet().mapNotNull { k -> @Suppress("DEPRECATION") (n.extras.get(k) as? CharSequence)?.let { "${k.removePrefix("android.")}=$it" } }.joinToString("；").ifEmpty { "沒有文字" } + "；類別=${n.category}"
    } catch (_: Exception) { "" }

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
    /**
     * 要提示的下一步：只有國道、快速道路、高架的上下與岔路，平面道路的轉彎都不算。
     * 還沒開始提醒、Google 地圖沒在導航、或很久沒更新時都是 null。
     */
    val step get() = if (DriveBus.running && age() < STALE_S) last?.let { guide.road(it, sense) } else null
    /** 從 Google 的箭頭圖看出來的左右；看不出來就是 null */
    var iconSide: NavStep.Side? = null; private set
    /** 目前走的路，Google 有寫才有 */
    val road get() = guide.name
    /** Google 正在導航，但通知裡沒有路名與距離（Android 16 以後的「即時更新」）。從什麼時候開始 */
    private var blindSince = 0L
    /** 持續 10 秒以上才算，剛開始導航時會短暫沒有內容 */
    val blind get() = blindSince != 0L && android.os.SystemClock.elapsedRealtime() - blindSince >= 10_000

    /** 交流道提示用不了的原因，寫在車機第二行；只在開始後與發生後兩分鐘內顯示，之後把位置還給天氣 */
    fun hint(ctx: Context): String? {
        if (!DriveBus.running) return null
        val t = android.os.SystemClock.elapsedRealtime()
        if (blind && t - blindSince < 130_000) return "讀不到 Google 導航，看手機"
        if (t - DriveBus.startedAt < 120_000 && !NavListener.enabled(ctx)) return "交流道提示沒開，看手機"
        return null
    }
    /** 最近讀到的內容，給設定頁顯示 */
    val latest get() = last

    fun blind(ctx: Context) {
        if (blindSince == 0L) blindSince = android.os.SystemClock.elapsedRealtime()
        if (last != null) set(ctx, null, null, blind = true)
        else { DriveBus.notifyChanged(); CarSession.publish(ctx) }
    }
    val icon get() = if (DriveBus.running) pic else null
    private val voice = NavAnnouncer()
    private val guide = NavRoad()
    private const val STALE_S = 180L
    private var at = 0L
    /** GPS 判斷的位置；只靠時速猜的不算 */
    private val sense get() = DriveBus.state.let { if (it.on == RoadSense.On.EXPRESS && !it.sure) null else it.on }
    /** 這則通知是幾秒前收到的 */
    fun age() = (android.os.SystemClock.elapsedRealtime() - at) / 1000
    /** 導航文字推得目前在上面還是平面 */
    val on get() = guide.on
    /** 上一個不同的步驟還在國道或高架上。通知執行緒會讀 */
    @Volatile var wasUp = false; private set

    fun set(ctx: Context, s: NavStep?, i: Bitmap?, blind: Boolean = false) {
        if (!blind) blindSince = 0L
        guide.next(s, sense)
        iconSide = i?.let { ArrowSide.of(it) }
        last = s; pic = i; at = android.os.SystemClock.elapsedRealtime()
        if (s == null || s.action == NavStep.Action.TURN) wasUp = false else if (guide.up) wasUp = true
        if (!DriveBus.running) return
        // 只靠 GPS 推得要下去的，圖上確認有這個出口才出聲
        step?.takeIf { !it.guess || DriveBus.road?.sign == it.sign }?.let { voice.next(it) }?.let { if (Prefs.navVoice(ctx) && !DriveBus.paused) Announcer.get(ctx).nav(it) }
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
