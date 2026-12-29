package tw.tcri.speedcam

import android.Manifest
import android.animation.ObjectAnimator
import android.content.Context
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var demoUntil = 0L
    private var ringingFor: String? = null

    private val redraw: () -> Unit = { render() }

    private fun <T : View> v(id: Int): T = findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        CarLink.watch(this)
        if (CameraRepo.count == 0) CameraRepo.load(this)

        v<TabsView>(R.id.tabs).onSelect = { showPage(it) }
        savedInstanceState?.getInt("tab")?.let { v<TabsView>(R.id.tabs).select(it) }

        v<SlideView>(R.id.slide).onToggle = { on -> if (on) ensurePermissionsThenStart() else SpeedService.stop(this) }

        for (id in intArrayOf(R.id.imgKind, R.id.imgSection, R.id.imgNav)) v<View>(id).clipToOutline = true

        val dist = listOf(300, 500, 800, 1000, 0)
        v<TabsView>(R.id.segDistance).setup(listOf("300", "500", "800", "1000", "自動"), dist.indexOf(Prefs.distance(this)).coerceAtLeast(0)) {
            Prefs.setDistance(this, dist[it]); showNotes()
        }
        v<TabsView>(R.id.segSound).setup(listOf("語音", "嗶聲", "靜音"), Prefs.sound(this)) { Prefs.setSound(this, it); showNotes(); CarSession.publish(this) }
        v<TabsView>(R.id.segPicture).setup(listOf("大圖", "小圖", "只有文字"), Prefs.picture(this)) { Prefs.setPicture(this, it); showNotes(); render() }
        v<TabsView>(R.id.segLevel).setup(AlertEngine.Level.values().map { it.label }, Prefs.level(this).ordinal) { Prefs.setLevel(this, it); CarSession.publish(this) }
        bindSwitch(R.id.rowVibrate, R.id.swVibrate, Prefs.vibrate(this)) { Prefs.setVibrate(this, it) }
        bindSwitch(R.id.rowNavVoice, R.id.swNavVoice, Prefs.navVoice(this)) { Prefs.setNavVoice(this, it) }
        v<View>(R.id.rowVoice).setOnClickListener { pickVoice() }
        v<View>(R.id.rowNav).setOnClickListener { askNavAccess() }
        v<View>(R.id.tvNavHint).setOnClickListener { askNavAccess() }
        v<View>(R.id.cardAlert).setOnClickListener { if (DriveBus.paused) SpeedService.setPaused(false) }
        v<View>(R.id.rowLog).setOnClickListener { showLog() }
        bindSwitch(R.id.rowBay, R.id.swBay, Prefs.bay(this)) { Prefs.setBay(this, it) }

        bindSwitch(R.id.rowOverlay, R.id.swOverlay, Prefs.island(this)) { on ->
            Prefs.setIsland(this, on)
            SpeedService.refreshIsland()
            if (on && !Settings.canDrawOverlays(this)) open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            showNotes()
        }
        bindSwitch(R.id.rowCarAuto, R.id.swCarAuto, Prefs.carAuto(this)) { Prefs.setCarAuto(this, it); showNotes() }
        v<View>(R.id.rowBackground).setOnClickListener { askBackground() }
        v<View>(R.id.rowAuto).setOnClickListener {
            val steps = v<View>(R.id.autoSteps)
            val show = steps.visibility != View.VISIBLE
            steps.visibility = if (show) View.VISIBLE else View.GONE
            v<View>(R.id.chevAuto).animate().rotation(if (show) 180f else 0f).setDuration(200).start()
        }
        v<View>(R.id.rowData).setOnClickListener { updateData() }
        v<View>(R.id.rowUrl).setOnClickListener { editUrl() }

        val a = Cam("demo1", Kind.FIXED, "國道三號 南向（示範）", 0.0, 0.0, 110, null)
        val b = Cam("demo2", Kind.SECTION, "台61線 南向（示範）", 0.0, 0.0, 90, null, lengthM = 8300)
        val c = Cam("demo3", Kind.BAY, "國道1號 避車彎（示範）", 0.0, 0.0, 100, null)
        v<View>(R.id.demoPass).setOnClickListener { demo(DriveState(speed = 96, passed = a), Alert.Passed(a)) }
        v<View>(R.id.demoFixed).setOnClickListener {
            demo(DriveState(98, a, 500, 800, false, 110), Alert.Approach(a, 500))
        }
        v<View>(R.id.demoSection).setOnClickListener {
            demo(DriveState(86, null, 0, 1, true, 90, SectionState(b, 94.0, 5100.0, 8300.0, 84)), Alert.SectionOver(94, 90, 84))
        }
        v<View>(R.id.demoBay).setOnClickListener {
            demo(DriveState(96, c, 600, 800, false, 100), Alert.Approach(c, 600))
        }
        v<View>(R.id.demoOver).setOnClickListener {
            demo(DriveState(127, a, 300, 1000, true, 110), Alert.Overspeed(127, 110))
        }
        v<View>(R.id.demoExit).setOnClickListener {
            demoNav(NavStep(800, NavStep.Action.EXIT, NavStep.Side.RIGHT, "五股交流道（示範）", "靠右下五股交流道"))
        }
        v<View>(R.id.demoFork).setOnClickListener {
            demoNav(NavStep(300, NavStep.Action.FORK, NavStep.Side.LEFT, "往國道2號（示範）", "靠左往國道2號"))
        }
        showDataInfo()
        Announcer.get(this)   // 先啟動語音引擎
        if (savedInstanceState == null) startIfAsked(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); startIfAsked(i) }

    /** 從「車機已連線」通知點進來：直接啟動 */
    private fun startIfAsked(i: Intent?) {
        if (i?.getBooleanExtra(START, false) == true && !DriveBus.running) window.decorView.post { ensurePermissionsThenStart() }
    }

    companion object {
        const val START = "start"
        /** 關閉畫面，並從最近使用的 App 移除 */
        fun close(ctx: Context) = ctx.getSystemService(ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() }
    }

    override fun onStart() {
        super.onStart()
        DriveBus.appVisible = true
        DriveBus.listeners.add(redraw)
        DriveBus.notifyChanged()
        window.decorView.postDelayed({ if (!isDestroyed) showNotes() }, 2500)   // 語音引擎就緒後更新說明
        showNotes()
        render()
        CameraRepo.autoUpdate(this) { if (!isDestroyed) { showDataInfo(); render() } }
    }

    override fun onStop() {
        DriveBus.listeners.remove(redraw)
        DriveBus.appVisible = false
        DriveBus.notifyChanged()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", v<TabsView>(R.id.tabs).index)
    }

    private fun showNotes() {
        fun note(id: Int, t: String) { v<TextView>(id).text = t }
        v<View>(R.id.tvNavHint).visibility = if (NavListener.enabled(this)) View.GONE else View.VISIBLE
        val d = Prefs.distance(this)
        note(R.id.rowDistanceNote, if (d == 0) "依車速調整：時速 60 約 480 公尺，100 約 800 公尺" else "前方 $d 公尺開始提醒")
        note(R.id.rowSoundNote, listOf("提示音加語音，播報時音樂自動暫停", "只有提示音，響的時候音樂暫停", "完全不出聲，只看畫面")[Prefs.sound(this)])
        note(R.id.rowPictureNote, listOf("測速點以大圖顯示", "小圖加文字", "不顯示圖片")[Prefs.picture(this)])
        note(R.id.rowNavNote, if (NavListener.enabled(this)) "已允許，Google 地圖導航時自動顯示" else "未允許，按這裡開啟「測速提醒」的通知存取")
        v<SwitchCompat>(R.id.swOverlay).isChecked = Prefs.island(this)      // 可能剛從膠囊上關掉
        note(R.id.rowOverlayNote, when {
            !Prefs.island(this) -> "已關閉"
            Settings.canDrawOverlays(this) -> "偵測中顯示在其他 App 上方；點膠囊可關閉"
            else -> "還沒允許，請關掉再打開，到系統設定允許"
        })
        val lack = listOfNotNull("通知存取".takeIf { !NavListener.enabled(this) }, "定位一律允許".takeIf { !hasBackground() })
        note(R.id.rowCarAutoNote, when {
            !Prefs.carAuto(this) -> "已關閉，要自己按 START"
            lack.isEmpty() -> "連上 Android Auto 就開始提醒，拔線後 App 自動關閉"
            else -> "還缺：${lack.joinToString("、")}"
        })
        note(R.id.rowBackgroundNote, if (hasBackground()) "已允許" else "未允許，按這裡把定位改為「一律允許」")
        val sp = Announcer.get(this).speaker
        note(R.id.rowVoiceNote, when {
            sp.ready && !sp.isGoogle -> "目前是 ${sp.engineInUse}，按這裡安裝 Google 語音"
            Prefs.voiceName(this).isEmpty() -> "Google 小姐（預設）"
            else -> "自選聲音：${Prefs.voiceName(this)}"
        })
    }

    private fun showPage(i: Int) {
        v<View>(R.id.pageDrive).visibility = if (i == 0) View.VISIBLE else View.GONE
        v<View>(R.id.pageSettings).visibility = if (i == 1) View.VISIBLE else View.GONE
        v<View>(R.id.scroll).scrollTo(0, 0)
    }

    private fun bindSwitch(row: Int, sw: Int, init: Boolean, save: (Boolean) -> Unit) {
        val s = v<SwitchCompat>(sw)
        s.isChecked = init
        s.isSaveEnabled = false
        s.setOnCheckedChangeListener { _, on -> save(on) }
        v<View>(row).setOnClickListener { s.toggle() }
    }

    // ---------- 行車畫面 ----------

    private fun render() {
        if (System.currentTimeMillis() < demoUntil) return
        show(DriveBus.state, NavBus.step, DriveBus.hasFix, DriveBus.running, DriveBus.status)
    }

    private fun demo(s: DriveState, a: Alert) {
        startDemo()
        show(s, null, true, DriveBus.running, "示範畫面，6 秒後恢復")
        Announcer.get(this).play(a)
    }

    private fun demoNav(n: NavStep) {
        startDemo()
        show(DriveState(speed = 92), n, true, DriveBus.running, "示範畫面，6 秒後恢復")
        NavAnnouncer().next(n)?.let { Announcer.get(this).nav(it) }
    }

    private fun startDemo() {
        v<TabsView>(R.id.tabs).select(0)
        demoUntil = System.currentTimeMillis() + 6000
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ render() }, 6100)
    }

    private fun show(s: DriveState, nav: NavStep?, fix: Boolean, running: Boolean, status: String) {
        v<GaugeView>(R.id.gauge).set(s.speed, s.limit, s.over, fix)
        v<SlideView>(R.id.slide).set(running)
        // 跟車機上的按鈕同步
        v<TabsView>(R.id.segLevel).select(Prefs.level(this).ordinal, notify = false)
        v<TabsView>(R.id.segSound).select(Prefs.sound(this), notify = false)
        v<TextView>(R.id.tvLevel).apply {
            visibility = if (running && s.on != null && Prefs.level(this@MainActivity) == AlertEngine.Level.AUTO) View.VISIBLE else View.GONE
            text = "自動判斷：${s.on?.label}"
        }
        v<TextView>(R.id.tvStatus).text = status
        if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        v<View>(R.id.cardNav).visibility = if (nav == null) View.GONE else View.VISIBLE
        if (nav != null) {
            v<ImageView>(R.id.imgNav).setImageBitmap(ArtRenderer.navTile(nav, NavBus.icon))
            v<TextView>(R.id.tvNav).text = Texts.navTitle(nav)
            v<TextView>(R.id.tvNavPlace).text = nav.place.ifEmpty { if (nav.instruction == nav.raw) "" else nav.raw }
        }

        val cam = s.cam
        val sec = s.section
        val card = v<View>(R.id.cardAlert)
        val pointOver = cam != null && s.over && s.limit != null && s.speed > s.limit
        card.visibility = if (cam == null && sec != null) View.GONE else View.VISIBLE
        card.setBackgroundResource(if (pointOver) R.drawable.card_over else if (s.passed != null) R.drawable.card_ok else if (cam != null) R.drawable.card_alert else R.drawable.card)
        val p = (16 * resources.displayMetrics.density).toInt(); card.setPadding(p, p, p, p)
        v<ImageView>(R.id.imgKind).setImageResource(
            when {
                pointOver -> R.drawable.art_flash
                s.passed != null -> R.drawable.art_fixed
                cam == null -> R.drawable.art_sign
                cam.kind == Kind.SECTION -> R.drawable.art_section
                cam.kind == Kind.BAY -> R.drawable.art_tripod
                else -> R.drawable.art_fixed
            }
        )
        val pic = Prefs.picture(this)
        v<ImageView>(R.id.imgKind).apply {
            visibility = if (pic == Prefs.PIC_TEXT) View.GONE else View.VISIBLE
            val px = ((if (pic == Prefs.PIC_BIG && cam != null) 116 else 76) * resources.displayMetrics.density).toInt()
            if (layoutParams.width != px) { layoutParams.width = px; layoutParams.height = px; requestLayout() }
        }
        v<View>(R.id.imgSection).visibility = if (pic == Prefs.PIC_TEXT) View.GONE else View.VISIBLE
        v<TextView>(R.id.tvKind).text = when {
            s.passed != null -> "已通過"
            cam == null && running && DriveBus.paused && System.currentTimeMillis() >= demoUntil -> "提醒已停止"
            cam == null -> if (running) (if (fix) "附近沒有測速點" else "等待 GPS 訊號") else "準備好了"
            pointOver -> "超速 ${s.speed - s.limit!!}\n請減速"
            else -> "${Texts.distance(s.meters)}\n${cam.kind.label}"
        }
        v<TextView>(R.id.tvKind).setTextColor(ContextCompat.getColor(this, if (pointOver) R.color.danger else R.color.text))
        v<TextView>(R.id.tvName).text = when {
            s.passed != null -> s.passed.name
            cam == null && running && DriveBus.paused -> "只顯示時速，點這裡開始提醒"
            cam == null -> "已載入 ${CameraRepo.count} 個提醒點"
            cam.kind == Kind.BAY -> cam.name + "，可能有臨時測速"
            else -> cam.name
        }
        v<SignView>(R.id.sign).set(cam?.limit, cam != null)
        v<BarView>(R.id.barNear).apply {
            visibility = if (cam == null) View.GONE else View.VISIBLE
            if (cam != null) set(1f - s.meters / s.warnMeters.toFloat(), hot = pointOver)
        }

        v<View>(R.id.cardSection).visibility = if (sec == null) View.GONE else View.VISIBLE
        if (sec != null) {
            v<View>(R.id.cardSection).setBackgroundResource(if (sec.over) R.drawable.card_over else R.drawable.card_alert)
            v<View>(R.id.cardSection).setPadding(p, p, p, p)
            v<TextView>(R.id.tvSecTitle).text =
                "平均 ${sec.avg.toInt()} km/h" + (sec.cam.limit?.let { "（限 $it）" } ?: "")
            v<TextView>(R.id.tvSecTip).text = when {
                sec.over && sec.keepBelow != null -> "超過速限，剩餘路段請維持 ${sec.keepBelow} 以下"
                sec.over -> "平均已超過速限，請減速"
                else -> "目前平均在速限內"
            }
            v<BarView>(R.id.barSection).set(
                (sec.traveled / sec.total).toFloat(),
                String.format(Locale.US, "剩 %.1f / %.1f 公里", sec.remaining / 1000, sec.total / 1000), sec.over
            )
        }
        ring(cam?.id ?: sec?.cam?.id ?: nav?.takeIf { it.important }?.key)
    }

    /** 新的測速點出現時搖鈴一次 */
    private fun ring(id: String?) {
        if (id != null && id != ringingFor) {
            val bell = v<View>(R.id.bell)
            bell.pivotY = 0f; bell.pivotX = bell.width / 2f
            ObjectAnimator.ofFloat(bell, "rotation", 0f, 22f, -20f, 16f, -12f, 7f, -4f, 0f).setDuration(900).start()
        }
        ringingFor = id
    }

    // ---------- 資料 ----------

    private fun showDataInfo(extra: String = "") {
        val c = CameraRepo.counts
        v<TextView>(R.id.rowDataNote).text =
            (if (extra.isEmpty()) "" else "$extra\n") + "固定 ${c[Kind.FIXED] ?: 0}・區間 ${c[Kind.SECTION] ?: 0}・避車彎 ${c[Kind.BAY] ?: 0}（${CameraRepo.sourceNote}）\n每天自動檢查，按這裡可立即更新"
    }

    private fun updateData() {
        val app = applicationContext
        val url = Prefs.url(app)
        v<TextView>(R.id.rowDataNote).text = "下載中…"
        thread {
            val msg = try { CameraRepo.update(app, url); "已更新到最新資料" }
            catch (e: Exception) { "更新失敗，沿用原資料：${e.message}" }
            runOnUiThread { if (!isDestroyed) showDataInfo(msg) }
        }
    }

    private fun editUrl() {
        val et = EditText(this).apply { setText(Prefs.url(this@MainActivity)); textSize = 14f }
        AlertDialog.Builder(this).setTitle("資料來源 CSV 網址").setView(et)
            .setPositiveButton("儲存") { _, _ -> Prefs.setUrl(this, et.text.toString().trim()) }
            .setNeutralButton("還原預設") { _, _ -> Prefs.setUrl(this, "") }
            .setNegativeButton("取消", null).show()
    }

    // ---------- 權限 ----------

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun hasBackground() =
        Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun ensurePermissionsThenStart(asked: Boolean = false) {
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val need = ArrayList<String>()
        if (!fine) { need.add(Manifest.permission.ACCESS_FINE_LOCATION); need.add(Manifest.permission.ACCESS_COARSE_LOCATION) }
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty() && !asked) {
            ActivityCompat.requestPermissions(this, need.toTypedArray(), 100)
            return
        }
        if (!fine) {
            toast("需要「精確位置」權限才能顯示時速")
            render()
            return
        }
        SpeedService.setPaused(false)
        SpeedService.fromCar = false
        SpeedService.start(this)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 100) ensurePermissionsThenStart(asked = true)
    }

    /** 自行安裝的 App 在 Android 13 以上，要先解除「受限制的設定」才能開通知存取 */
    private fun askNavAccess() {
        if (NavListener.enabled(this)) { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); return }
        AlertDialog.Builder(this).setTitle("開啟「走哪條」")
            .setMessage("1. 按「前往開啟」，找到「測速提醒」並允許\n\n2. 如果出現「受限制的設定」：回來按「解除限制」，點右上角 ⋮ →「允許受限制的設定」，再做一次步驟 1\n\n只會讀取 Google 地圖的導航通知。")
            .setPositiveButton("前往開啟") { _, _ -> open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            .setNeutralButton("解除限制") { _, _ -> open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            .setNegativeButton("取消", null).show()
    }

    private fun askBackground() {
        when {
            !granted(Manifest.permission.ACCESS_FINE_LOCATION) -> toast("請先在行車頁滑動啟動，允許定位")
            hasBackground() -> toast("已允許")
            else -> ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 101)
        }
    }

    /** 選擇 Google 語音的聲音；選了就試聽 */
    private fun pickVoice() {
        val an = Announcer.get(this)
        val sp = an.speaker
        if (sp.ready && !sp.isGoogle) { open(sp.installGoogleTtsIntent()); return }
        val vs = sp.voices().distinctBy { it.name }
        val names = listOf("Google 小姐（預設）") + vs.mapIndexed { i, x -> "聲音 ${i + 1}" + if (x.isNetworkConnectionRequired) "（需網路，較自然）" else "" }
        val cur = vs.indexOfFirst { it.name == Prefs.voiceName(this) } + 1
        AlertDialog.Builder(this).setTitle("選擇聲音（點選試聽）")
            .setSingleChoiceItems(names.toTypedArray(), cur) { _, i ->
                Prefs.setVoiceName(this, if (i == 0) "" else vs[i - 1].name)
                sp.applyVoice()
                sp.say("前方 500 公尺，測速照相，速限 60", urgent = true)
                showNotes()
            }
            .setPositiveButton("完成", null)
            .setNeutralButton("系統語音設定") { _, _ -> open(sp.ttsSettingsIntent()) }
            .show()
    }

    private fun showLog() {
        val log = NavLog.read(this)
        AlertDialog.Builder(this).setTitle("導航通知紀錄")
            .setMessage(log.ifEmpty { "還沒有紀錄。允許通知存取後，用 Google 地圖導航一次就會出現。" }.takeLast(6000))
            .setPositiveButton("關閉", null)
            .setNegativeButton("清除") { _, _ -> NavLog.clear(this) }
            .setNeutralButton("分享") { _, _ ->
                toast("紀錄可能含目的地與時間，分享前請先看過")
                open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log), "分享紀錄"))
            }.show()
    }

    private fun open(i: Intent) {
        try { startActivity(i) } catch (e: Exception) { toast("找不到設定頁，請到系統設定手動開啟") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
