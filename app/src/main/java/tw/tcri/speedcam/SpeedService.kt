package tw.tcri.speedcam

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

class SpeedService : Service(), LocationListener {

    companion object {
        private const val CH_ID = "speedcam"
        private const val CH_ASK = "car"
        private const val ACTION_STOP = "tw.tcri.speedcam.STOP"
        private const val GPS_LOST_MS = 5000L

        fun start(ctx: Context) { ctx.startForegroundService(Intent(ctx, SpeedService::class.java)) }

        /** 系統規定：App 不在畫面上時，要有「一律允許」定位才能啟動；硬啟動會閃退 */
        fun canStart(ctx: Context): Boolean {
            fun ok(p: String) = ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
            return ok(android.Manifest.permission.ACCESS_FINE_LOCATION) && (DriveBus.appVisible || Build.VERSION.SDK_INT < 29 ||
                    ok(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, SpeedService::class.java)) }

        /** 暫停：只顯示時速。恢復：重新開始提醒 */
        fun setPaused(p: Boolean) {
            if (DriveBus.paused == p) return
            DriveBus.paused = p
            instance?.onPausedChanged()
        }

        private var instance: SpeedService? = null
        /** 由車機啟動；車機中斷連線後自動停止 */
        var fromCar = false

        /** 設定頁或膠囊上的開關改變時呼叫 */
        fun refreshIsland() { instance?.run { if (Prefs.island(this)) showIsland() else hideIsland() } }

        /** 自動啟動被系統擋下時，留一則通知讓使用者點一下 */
        fun askToOpen(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_ASK, "車機連線提示", NotificationManager.IMPORTANCE_DEFAULT))
            notice(ctx, CH_ASK, "車機已連線，點這裡啟動測速提醒", "把定位改為「一律允許」，下次就會自動啟動")
        }

        /** 點一下就開啟 App 並開始提醒的通知 */
        private fun notice(ctx: Context, channel: String, title: String, text: String) {
            val open = PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.START, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            ctx.getSystemService(NotificationManager::class.java).notify(2, Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_camera).setAutoCancel(true)
                .setContentTitle(title).setContentText(text).setContentIntent(open).build())
        }
    }

    /** 停著沒動太久就自動結束，免得忘了關、GPS 一直開 */
    private val idle = IdleWatch()
    private var endNote = "已停止"
    private val am: AlarmManager by lazy { getSystemService(AlarmManager::class.java) }
    /** 手機睡著時每秒的檢查會停，另外每 5 分鐘叫醒看一次 */
    private val wake: AlarmManager.OnAlarmListener = AlarmManager.OnAlarmListener { if (!endIfIdle()) wakeLater() }
    private fun wakeLater() {
        am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + 5 * 60_000L, "idle", wake, handler)
    }

    private fun onPausedChanged() {
        engine.reset()
        idle.reset(android.os.SystemClock.elapsedRealtime())
        DriveBus.state = DriveState(speed = DriveBus.state.speed)
        publish()
    }

    private lateinit var lm: LocationManager
    private val announcer by lazy { Announcer.get(this) }
    private val engine = AlertEngine { la, lo -> CameraRepo.near(la, lo) }
    private val headings = HeadingFilter()
    private val handler = Handler(Looper.getMainLooper())

    private var wm: WindowManager? = null
    private var island: IslandView? = null
    private val redrawIsland: () -> Unit = {
        island?.let {
            it.visibility = if (DriveBus.appVisible) android.view.View.GONE else android.view.View.VISIBLE   // 不重複顯示
            it.set(DriveBus.state, DriveBus.hasFix, NavBus.step)
        }
    }
    private var prev: Location? = null
    private var lastFixAt = 0L
    private var lastNote = ""
    private var started = false

    override fun onBind(p0: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        announcer   // 先啟動語音引擎，第一次告警才來得及出聲
        (getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(CH_ID, "測速偵測", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        instance = this
        getSystemService(NotificationManager::class.java).cancel(2)      // 已經啟動，收掉「點這裡啟動」
        idle.reset(android.os.SystemClock.elapsedRealtime())
        CarLink.watch(this)
        CameraRepo.load(this)
        CameraRepo.autoUpdate(this)
        RoadNet.get(this)   // 先在背景載入國道線形
        Approach.get(this)
        if (Prefs.roadPicture(this)) ForkNet.get(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            val n = buildNotification("等待 GPS 訊號")
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(1, n)
            if (!started) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
                started = true
            }
        } catch (e: Exception) {   // 沒有定位權限，或系統不允許從背景啟動
            CarSession.error(this, "請先在手機開啟 App 並允許定位")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!DriveBus.running) DriveBus.startedAt = android.os.SystemClock.elapsedRealtime()
        DriveBus.running = true
        DriveBus.hasFix = false
        DriveBus.state = DriveState()
        DriveBus.status = "等待 GPS 訊號，請到戶外或車上"
        showIsland()
        publish()
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, 1000)
        wakeLater()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        am.cancel(wake)
        instance = null
        fromCar = false
        DriveBus.paused = false
        try { lm.removeUpdates(this) } catch (_: Exception) {}
        hideIsland()
        announcer.speaker.near(false)
        DriveBus.running = false
        DriveBus.hasFix = false
        DriveBus.state = DriveState()
        DriveBus.road = null
        DriveBus.status = endNote
        DriveBus.notifyChanged()
        CarSession.publish(this)
        super.onDestroy()
    }

    /** 進隧道或訊號中斷時，不要讓畫面停在舊的時速 */
    private val watchdog = object : Runnable {
        override fun run() {
            if (DriveBus.hasFix && android.os.SystemClock.elapsedRealtime() - lastFixAt > GPS_LOST_MS) {
                DriveBus.hasFix = false
                announcer.speaker.near(false)
                tracker?.reset(); DriveBus.road = null      // 不留舊圖
                DriveBus.status = "GPS 訊號中斷（隧道或高架下）"
                publish()
            }
            if (!endIfIdle()) handler.postDelayed(this, 1000)
        }
    }

    /** 沒接車機又停著不動：自動結束。提醒開著時留一則不出聲的通知，點一下就能再開始 */
    private fun endIfIdle(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (CarLink.connected) { idle.reset(now); return false }
        if (!idle.expired(now, DriveBus.paused)) return false
        android.util.Log.i("SpeedCam", "停著太久，自動結束")
        endNote = "停著太久，已自動結束"
        if (!DriveBus.paused) notice(this, CH_ID, "停著太久，測速提醒已自動結束", "要再開始，點這裡")
        stopSelf()
        return true
    }

    // ---------- 定位 ----------

    override fun onLocationChanged(loc: Location) {
        val p = prev
        val moved = p?.distanceTo(loc) ?: 0f
        val dt = if (p == null) 0.0 else (loc.elapsedRealtimeNanos - p.elapsedRealtimeNanos) / 1e9
        val kmh = when {
            loc.hasSpeed() -> loc.speed * 3.6
            dt in 0.5..5.0 -> moved / dt * 3.6
            else -> 0.0
        }
        val now = loc.elapsedRealtimeNanos / 1_000_000
        val heading = headings.update(now, loc.latitude, loc.longitude, kmh, if (loc.hasBearing()) loc.bearing.toDouble() else null)
        prev = loc
        lastFixAt = android.os.SystemClock.elapsedRealtime()

        idle.fix(lastFixAt, loc.latitude, loc.longitude, kmh)
        Weather.tick(this, loc.latitude, loc.longitude)
        if (DriveBus.paused) {
            announcer.speaker.near(false)
            DriveBus.state = DriveState(speed = kmh.roundToInt())
            tracker?.reset(); DriveBus.road = null
            DriveBus.hasFix = true
            DriveBus.status = "提醒已停止，只顯示時速"
            publish()
            return
        }

        engine.bayEnabled = Prefs.bay(this)
        engine.warnFixed = Prefs.distance(this).takeIf { it > 0 }
        engine.nearFixed = Prefs.nearDistance(this).takeIf { it > 0 }
        engine.level = Prefs.level(this)
        engine.net = RoadNet.get(this)
        engine.roads = Approach.get(this)
        engine.nav = NavBus.on
        val fix = Fix(now, loc.latitude, loc.longitude, kmh, heading)
        val (state, alerts) = engine.update(fix)
        updateRoad(fix, state)
        // 同一秒多個告警時，只播最重要的一個；「已通過」的連音一定會響
        val top = alerts.maxByOrNull {
            when (it) {
                is Alert.Overspeed -> 5
                is Alert.SectionEnter -> 4
                is Alert.SectionExit -> 3
                is Alert.SectionOver -> 2
                is Alert.Passed -> 1
                is Alert.Near -> 6
                is Alert.Approach -> if (it.cam.kind == Kind.BAY) 0 else 6
            }
        }
        if (top != null) announcer.play(top, passed = top !is Alert.Passed && alerts.any { it is Alert.Passed })
        announcer.speaker.near(state.near)

        DriveBus.state = state
        DriveBus.hasFix = true
        DriveBus.status = "GPS 精度 ±${loc.accuracy.roundToInt()} 公尺"
        publish()
    }

    private var tracker: ForkTracker? = null

    /** 前方道路圖（設定選用時才算） */
    private fun updateRoad(f: Fix, s: DriveState) {
        val fn = if (Prefs.roadPicture(this)) ForkNet.get(this) else null
        val rn = RoadNet.get(this)
        if (fn == null || rn == null) { tracker = null; DriveBus.road = null; return }
        val t = tracker ?: ForkTracker(fn, rn).also { tracker = it }
        t.freewayFrom = Prefs.forkFar(this); t.otherFrom = Prefs.forkNear(this)
        t.step = NavBus.step; t.seconds = NavBus.age()
        val k = t.update(f, s.on ?: RoadSense.On.UNKNOWN, Prefs.level(this))
        val old = DriveBus.road
        DriveBus.road = if (k == null) null else {
            val m = NavMatch.match(k, t.left, NavBus.step, NavBus.age())
            val same = old?.fork === k
            // Google 說的就是這個路口時才更新動作文字；快到時 Google 會提早換下一步，保留原本的
            val title = NavBus.step?.takeIf { s -> !same || (s.meters.let { it != null && kotlin.math.abs(it - t.left) <= 300 }) }?.let { if (it.action == NavStep.Action.OTHER) "往 ${it.raw.removePrefix("前往")}" else it.instruction } ?: old?.title.orEmpty()
            // 同一個路口確認過就保留，直到 Google 重新規劃或說法改變
            RoadPic(k, t.left, if (m.result == NavMatch.Result.NONE && same && !NavBus.rerouting) old!!.match else m, title)
        }
        if (DriveBus.road?.key != old?.key) android.util.Log.i("SpeedCam", "道路圖 " + (DriveBus.road?.let { "${it.fork.road} → ${it.fork.branches.joinToString("｜") { b -> b.label }}，${it.left} 公尺，${it.match.result}" } ?: "收起"))
    }

    override fun onProviderDisabled(provider: String) {
        DriveBus.hasFix = false
        DriveBus.status = "手機定位已關閉，請開啟"
        publish()
    }
    override fun onProviderEnabled(provider: String) {}
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    private fun publish() {
        DriveBus.notifyChanged()
        CarSession.publish(this)
        // 通知只寫狀態，不寫時速：每秒更新會讓通知一直往上跳
        val t = when {
            DriveBus.paused -> "提醒已停止，只顯示時速"
            !DriveBus.hasFix -> "等待 GPS 訊號"
            else -> "偵測中，前方有測速會提醒"
        }
        if (t != lastNote) {
            lastNote = t
            getSystemService(NotificationManager::class.java).notify(1, buildNotification(t))
        }
    }

    // ---------- 懸浮窗 ----------

    private fun showIsland() {
        if (island != null || !Prefs.island(this) || !Settings.canDrawOverlays(this)) return
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val v = IslandView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 32; y = 240 }

        var dx = 0; var dy = 0; var tx = 0f; var ty = 0f
        v.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { dx = lp.x; dy = lp.y; tx = e.rawX; ty = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = dx + (e.rawX - tx).toInt()
                    lp.y = dy + (e.rawY - ty).toInt()
                    if (island != null) w.updateViewLayout(v, lp)
                }
                MotionEvent.ACTION_UP -> if (abs(e.rawX - tx) < 12 && abs(e.rawY - ty) < 12) { v.touchX = e.x; view.performClick() }
            }
            true
        }
        // 點一下展開「開啟 App／關閉」；再點選其中一個
        v.setOnClickListener {
            when (v.tap()) {
                IslandView.OPEN -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                IslandView.CLOSE -> {
                    Prefs.setIsland(this, false)
                    hideIsland()
                    DriveBus.notifyChanged()
                    android.widget.Toast.makeText(this, "懸浮膠囊已關閉，可到 App 設定再打開", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        try { w.addView(v, lp) } catch (e: Exception) { return }
        wm = w
        island = v
        DriveBus.listeners.add(redrawIsland)
        redrawIsland()
    }

    private fun hideIsland() {
        DriveBus.listeners.remove(redrawIsland)
        island?.let { runCatching { wm?.removeView(it) } }
        island = null
    }

    // ---------- 通知 ----------

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SpeedService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CH_ID)
            .setContentTitle("測速提醒執行中")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_camera)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }
}
