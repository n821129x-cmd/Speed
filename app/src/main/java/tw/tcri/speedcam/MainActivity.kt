package tw.tcri.speedcam

import android.Manifest
import android.animation.ObjectAnimator
import android.content.Context
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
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
    private var shown: List<Any?>? = null

    private val redraw: () -> Unit = { render() }

    private fun <T : View> v(id: Int): T = findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        CarLink.watch(this)
        if (CameraRepo.count == 0) CameraRepo.load(this)

        v<TabsView>(R.id.tabs).onSelect = { showPage(it); if (it == 1) ForkNet.get(this) }      // 示範與選項會用到，先在背景載入
        savedInstanceState?.getInt("tab")?.let { v<TabsView>(R.id.tabs).select(it) }

        v<SlideView>(R.id.slide).onToggle = { on -> if (on) ensurePermissionsThenStart() else SpeedService.stop(this) }

        v<View>(R.id.imgNav).clipToOutline = true
        v<View>(R.id.cardFork).clipToOutline = true

        val sets = CardStyle.values()
        v<TabsView>(R.id.segCard).setup(sets.map { it.label } + "混搭", if (Prefs.cardMix(this)) sets.size else Prefs.cardStyle(this).ordinal) {
            if (it < sets.size) { Prefs.setCardMix(this, false); Prefs.setCardStyle(this, sets[it]) }
            else { CardPart.values().forEach { p -> if (!Prefs.cardChosen(this, p)) Prefs.setCardStyle(this, p, Prefs.cardStyle(this)) }; Prefs.setCardMix(this, true) }
            showCards(); CarSession.publish(this)
        }
        for ((id, p) in listOf(R.id.segCardIdle to CardPart.IDLE, R.id.segCardCam to CardPart.CAM, R.id.segCardNav to CardPart.NAV))
            v<TabsView>(id).setup(sets.map { it.label }, 0) { Prefs.setCardStyle(this, p, sets[it]); showCards(); CarSession.publish(this) }
        for (id in listOf(R.id.imgCardIdle, R.id.imgCardCam, R.id.imgCardNav)) v<View>(id).clipToOutline = true
        showCards()

        v<TabsView>(R.id.segDistance).setup(Prefs.FAR.map { if (it == 0) "自動" else "$it" }, Prefs.FAR.indexOf(Prefs.distance(this))) {
            Prefs.setDistance(this, Prefs.FAR[it]); showNotes()
        }
        v<TabsView>(R.id.segNear).setup(Prefs.NEAR.map { if (it == 0) "關" else "$it" }, Prefs.NEAR.indexOf(Prefs.nearDistance(this))) {
            Prefs.setNearDistance(this, Prefs.NEAR[it]); showNotes()
        }
        v<TabsView>(R.id.segRoad).setup(listOf("Google 箭頭", "交流道圖"), if (Prefs.roadPicture(this)) 1 else 0) {
            Prefs.setRoadPicture(this, it == 1); if (it == 1) ForkNet.get(this); showNotes()
        }
        v<TabsView>(R.id.segForkFar).setup(Prefs.FORK_FAR.map { "$it" }, Prefs.FORK_FAR.indexOf(Prefs.forkFar(this))) { Prefs.setForkFar(this, Prefs.FORK_FAR[it]) }
        v<TabsView>(R.id.segForkNear).setup(Prefs.FORK_NEAR.map { "$it" }, Prefs.FORK_NEAR.indexOf(Prefs.forkNear(this))) { Prefs.setForkNear(this, Prefs.FORK_NEAR[it]) }
        bindSwitch(R.id.rowWeather, R.id.swWeather, Prefs.weather(this)) { Prefs.setWeather(this, it); CarSession.publish(this) }
        v<TabsView>(R.id.segSound).setup(listOf("語音", "提示音", "靜音"), Prefs.sound(this)) { Prefs.setSound(this, it); showNotes(); CarSession.publish(this) }
        v<TabsView>(R.id.segMusic).setup(listOf("暫停", "變小聲"), if (Prefs.duck(this)) 1 else 0) { Prefs.setDuck(this, it == 1); showNotes() }
        v<TabsView>(R.id.segTone).setup(Tone.values().map { it.label }, Prefs.tone(this).ordinal) {
            Prefs.setTone(this, it); Announcer.get(this).speaker.run { warm(); chime(listOf(Chime.APPROACH)) }      // 選了就試聽
        }
        v<TabsView>(R.id.segVolume).setup(listOf("小", "中", "大"), Prefs.volume(this)) {
            Prefs.setVolume(this, it); Announcer.get(this).speaker.chime(listOf(Chime.APPROACH))      // 選了就試聽
        }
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
            // 完整走一遍：500 公尺一聲 → 200 公尺起兩聲重複 → 通過
            val an = Announcer.get(this)
            demo(DriveState(98, a, 500, 800, false, 110), Alert.Approach(a, 500), 13)
            for (i in 0..6) handler.postDelayed({
                show(DriveState(98, a, 200 - i * 27, 800, false, 110), null, true, DriveBus.running, "示範畫面，${8 - i} 秒後恢復")
                if (i == 0) an.play(Alert.Near(a, 200))
                an.speaker.near(true, demo = true)
            }, 5000L + i * 1000)
            handler.postDelayed({
                an.speaker.near(false, demo = true)
                show(DriveState(speed = 96, passed = a), null, true, DriveBus.running, "示範畫面，1 秒後恢復")
                an.play(Alert.Passed(a))
            }, 12_000)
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
        v<View>(R.id.demoRoad).setOnClickListener { demoRoad() }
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
        navHint(v<View>(R.id.cardFork).visibility == View.VISIBLE)
        val d = Prefs.distance(this)
        note(R.id.rowDistanceNote, if (d == 0) "依車速調整：時速 60 約 480 公尺，100 約 800 公尺" else "前方 $d 公尺開始提醒")
        val near = Prefs.nearDistance(this)
        note(R.id.rowNearNote, if (near == 0) "已關閉，只提醒一次" else "剩 $near 公尺起響兩聲，一直重複到通過")
        note(R.id.rowSoundNote, listOf("提示音加語音", "只有提示音：第一次一聲，靠近時兩聲重複到通過", "完全不出聲，只看畫面")[Prefs.sound(this)])
        note(R.id.rowMusicNote, if (Prefs.duck(this)) "音樂不停，提醒時變小聲，講完恢復；靠近測速點時一路小聲到通過" else "提醒時音樂暫停，講完接著放；靠近測速點時一路暫停到通過")
        val pic = Prefs.roadPicture(this)
        note(R.id.rowRoadNote, if (pic) "Google 導航要你上、下交流道，或在高架上靠左靠右時，畫出前面的路和路名" else "依 Google 導航顯示箭頭和出口名稱")
        v<View>(R.id.boxFork).visibility = if (pic) View.VISIBLE else View.GONE
        note(R.id.rowNavNote, when {
            !NavListener.enabled(this) -> "未允許，按這裡開啟「測速提醒」的通知存取"
            NavBus.blind -> "Google 正在導航，但讀不到路名和距離，按這裡看解法"
            NavBus.latest != null -> "讀得到，目前是：${Texts.navTitle(NavBus.latest!!)}"
            else -> "已允許，等 Google 地圖開始導航"
        })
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

    /** 車機卡片樣式：預覽圖與混搭的三排選項 */
    private fun showCards() {
        val mix = Prefs.cardMix(this)
        v<View>(R.id.boxMix).visibility = if (mix) View.VISIBLE else View.GONE
        v<TextView>(R.id.rowCardNote).text = if (mix) "三種狀況各選一種，選了車機馬上換" else "整套用同一種；選「混搭」可以三種狀況分開選"
        for ((p, img, seg) in listOf(Triple(CardPart.IDLE, R.id.imgCardIdle, R.id.segCardIdle), Triple(CardPart.CAM, R.id.imgCardCam, R.id.segCardCam), Triple(CardPart.NAV, R.id.imgCardNav, R.id.segCardNav))) {
            val s = Prefs.cardStyle(this, p)
            v<ImageView>(img).setImageBitmap(ArtRenderer.sample(this, p, s))
            v<TabsView>(seg).select(s.ordinal, notify = false)
        }
    }

    /** 交流道提示用不了的時候，在行車頁說明原因，按了看解法 */
    private fun navHint(hide: Boolean) = v<TextView>(R.id.tvNavHint).run {
        val off = !NavListener.enabled(this@MainActivity)
        visibility = if (hide || !(off || NavBus.blind)) View.GONE else View.VISIBLE
        text = if (off) "交流道提示還沒開啟，按這裡允許讀取 Google 地圖導航" else "Google 正在導航，但讀不到路名和距離，按這裡看解法"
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
        show(DriveBus.state, NavBus.step, DriveBus.hasFix, DriveBus.running, DriveBus.status, if (DriveBus.running && DriveBus.hasFix) Card.road(DriveBus.state) else null)
    }

    private fun demo(s: DriveState, a: Alert, sec: Int = 6) {
        startDemo(sec)
        show(s, null, true, DriveBus.running, "示範畫面，$sec 秒後恢復")
        Announcer.get(this).play(a)
    }

    private fun demoNav(n: NavStep) {
        startDemo()
        show(DriveState(speed = 92), n, true, DriveBus.running, "示範畫面，6 秒後恢復")
        NavAnnouncer().next(n)?.let { Announcer.get(this).nav(it) }
    }

    /** 國2 北上往大湳：先看道路圖，3 秒後示範 Google 也說走大湳 */
    private fun demoRoad() {
        val net = ForkNet.get(this)
        if (net == null) { v<View>(R.id.demoRoad).postDelayed({ if (!isDestroyed && ForkNet.get(this) != null) demoRoad() }, 700); return }
        val k = net.at(24.9583, 121.32509).firstOrNull { f -> f.road == "國道2號" && f.branches.any { it.name == "大湳" } } ?: return
        startDemo()
        val m = NavMatch.Match(NavMatch.Result.SAME, k.branches.indexOfFirst { it.name == "大湳" })
        fun pic(left: Int, x: NavMatch.Match) = show(DriveState(speed = 92), null, true, DriveBus.running, "示範畫面，6 秒後恢復", RoadPic(k, left, x, "靠右 下交流道"))
        pic(800, NavMatch.NONE)
        handler.postDelayed({ pic(720, m) }, 3000)
    }

    private fun startDemo(sec: Int = 6) {
        v<TabsView>(R.id.tabs).select(0)
        demoUntil = System.currentTimeMillis() + sec * 1000L
        handler.removeCallbacksAndMessages(null)
        Announcer.get(this).speaker.near(false, demo = true)
        handler.postDelayed({ render() }, sec * 1000L + 100)
    }

    private fun show(s: DriveState, nav: NavStep?, fix: Boolean, running: Boolean, status: String, road: RoadPic? = null) {
        v<SlideView>(R.id.slide).set(running)
        // 跟車機上的按鈕同步
        v<TabsView>(R.id.segLevel).select(Prefs.level(this).ordinal, notify = false)
        v<TabsView>(R.id.segSound).select(Prefs.sound(this), notify = false)
        v<TextView>(R.id.tvStatus).apply { if (text.toString() != status) text = status }
        // 其餘內容沒變就不重畫，停車或定速時省電
        val key = listOf(s, nav, NavBus.icon, fix, running, DriveBus.paused, road?.key, road?.left, road?.note, Prefs.level(this), CarLink.connected, NavBus.blind, System.currentTimeMillis() < demoUntil)
        if (key == shown) return
        shown = key
        v<GaugeView>(R.id.gauge).set(s.speed, s.limit, s.over, fix)
        v<TextView>(R.id.tvLevel).apply {
            visibility = if (running && s.on != null && Prefs.level(this@MainActivity) == AlertEngine.Level.AUTO) View.VISIBLE else View.GONE
            text = "自動判斷：${s.on?.label}"
        }
        // 有接車機時看車機就好，手機螢幕照系統設定關閉
        if (running && !CarLink.connected) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // 前方道路圖：直式時暫時取代儀表，時速移到圖的上方
        v<View>(R.id.cardFork).visibility = if (road == null) View.GONE else View.VISIBLE
        val tall = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        v<View>(R.id.gauge).visibility = if (road != null && tall) View.GONE else View.VISIBLE
        navHint(road != null)
        if (road != null) {
            v<TextView>(R.id.tvForkLeft).text = Texts.distance((road.left + 5) / 10 * 10)
            v<TextView>(R.id.tvForkSpeed).text = if (fix) "${s.speed} km/h" else "--"
            v<TextView>(R.id.tvForkNote).text = road.note
            v<ForkView>(R.id.imgFork).show(road)
        }
        v<View>(R.id.cardNav).visibility = if (nav == null || road != null) View.GONE else View.VISIBLE
        if (nav != null) {
            v<ImageView>(R.id.imgNav).setImageBitmap(ArtRenderer.navTile(nav, NavBus.icon))
            v<TextView>(R.id.tvNav).text = Texts.navTitle(nav)
            v<TextView>(R.id.tvNavPlace).text = nav.place.ifEmpty { if (nav.instruction == nav.raw) "" else nav.raw }
        }

        // 測速：顏色和文字跟車機小卡片一致
        val cam = s.cam
        val sec = s.section
        val demoing = System.currentTimeMillis() < demoUntil
        val pointOver = cam != null && s.over && s.limit != null && s.speed > s.limit
        val color = when {
            pointOver -> ArtRenderer.RED
            cam != null -> ArtRenderer.AMBER
            s.passed != null -> ArtRenderer.GREEN
            !demoing && (!running || DriveBus.paused) -> ArtRenderer.NAVY
            else -> ArtRenderer.BLUE
        }
        v<View>(R.id.cardAlert).visibility = if (cam == null && s.passed == null && sec != null) View.GONE else View.VISIBLE
        block(R.id.cardAlert, color)
        v<TextView>(R.id.tvKind).text = when {
            pointOver -> "超速 ${s.speed - s.limit!!}"
            cam != null -> Texts.distance(s.meters)
            s.passed != null -> "已通過"
            demoing -> "沒有測速"
            !running -> "尚未啟動"
            !fix -> "等待 GPS"
            DriveBus.paused -> "提醒已停止"
            else -> "沒有測速"
        }
        val name = when {
            pointOver -> "請減速・前方 ${Texts.distance(s.meters)}\n${cam!!.name}"
            cam != null -> cam.kind.label + (if (cam.kind == Kind.BAY) "，可能有臨時測速" else "") + "\n${cam.name}"
            s.passed != null -> s.passed.name
            demoing -> ""
            !running -> "往右滑開始提醒"
            DriveBus.paused -> "點這裡開始提醒"
            else -> ""
        }
        v<TextView>(R.id.tvName).apply { text = name; visibility = if (name.isEmpty()) View.GONE else View.VISIBLE }
        v<SignView>(R.id.sign).set(cam?.limit, cam != null)
        // 有速限牌時靠左排在旁邊，其他狀態置中
        val g = if (cam?.limit != null) Gravity.START else Gravity.CENTER_HORIZONTAL
        v<TextView>(R.id.tvKind).gravity = g; v<TextView>(R.id.tvName).gravity = g
        v<BarView>(R.id.barNear).apply {
            visibility = if (cam == null) View.GONE else View.VISIBLE
            if (cam != null) set(1f - s.meters / s.warnMeters.toFloat(), "", color)
        }

        v<View>(R.id.cardSection).visibility = if (sec == null) View.GONE else View.VISIBLE
        if (sec != null) {
            val sc = if (sec.over) ArtRenderer.RED else ArtRenderer.AMBER
            block(R.id.cardSection, sc)
            v<SignView>(R.id.signSection).set(sec.cam.limit, sec.over)
            v<TextView>(R.id.tvSecTitle).text = "平均 ${sec.avg.toInt()}"
            v<TextView>(R.id.tvSecTip).text = when {
                sec.over && sec.keepBelow != null -> "區間超速，請維持 ${sec.keepBelow} 以下"
                sec.over -> "區間超速，請減速"
                else -> "區間測速中，在速限內"
            }
            v<BarView>(R.id.barSection).set(
                (sec.traveled / sec.total).toFloat(),
                String.format(Locale.US, "剩 %.1f / %.1f 公里", sec.remaining / 1000, sec.total / 1000), sc
            )
        }
        ring(cam?.id ?: sec?.cam?.id ?: nav?.takeIf { it.important }?.key)
    }

    private fun block(id: Int, color: Int) {
        val view = v<View>(id)
        val bg = view.background as? GradientDrawable ?: GradientDrawable().also { it.cornerRadius = 22 * resources.displayMetrics.density; view.background = it }
        bg.mutate(); bg.setColor(color); bg.setStroke(0, 0)
        val p = (16 * resources.displayMetrics.density).toInt(); view.setPadding(p, p, p, p)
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
        if (NavListener.enabled(this) && NavBus.blind) {
            AlertDialog.Builder(this).setTitle("讀不到 Google 導航")
                .setMessage("Android 16 以後，有些手機的 Google 地圖改用「即時更新」顯示導航，其他 App 拿不到路名和距離，交流道就不會提示。\n\n把它關掉就能讀：\n1. 按「前往設定」，進入 Google 地圖的通知設定\n2. 關掉「即時更新」或「即時通知」（Live updates）\n3.「允許通知」要留著\n4. 結束導航，再重新開始一次\n\n找不到這個開關的話，請把「通知紀錄」分享出來查原因。")
                .setPositiveButton("前往設定") { _, _ -> open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, NavListener.MAPS)) }
                .setNeutralButton("通知紀錄") { _, _ -> showLog() }
                .setNegativeButton("取消", null).show()
            return
        }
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
            .setMessage(log.ifEmpty { "還沒有紀錄。允許通知存取、開始提醒後，用 Google 地圖導航一次就會出現。" }.takeLast(6000))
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
