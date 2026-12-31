package tw.tcri.speedcam

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val ORANGE = 0xFFF0641E.toInt()
private const val CRIMSON = 0xFFD81F4B.toInt()
private const val SIGN_RED = 0xFFD32F2F.toInt()

private val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
private val BLACK: Typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)

private fun paint(c: Int, style: Paint.Style = Paint.Style.FILL) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; this.style = style }

private fun Canvas.centerText(t: String, x: Float, cy: Float, p: Paint) {
    p.textAlign = Paint.Align.CENTER
    drawText(t, x, cy - (p.ascent() + p.descent()) / 2, p)
}

/** 速限圓牌 */
private fun Canvas.limitSign(cx: Float, cy: Float, r: Float, limit: Int) {
    drawCircle(cx, cy, r, paint(Color.WHITE))
    drawCircle(cx, cy, r * 0.86f, paint(SIGN_RED, Paint.Style.STROKE).apply { strokeWidth = r * 0.22f })
    val p = paint(0xFF1A1413.toInt()).apply { typeface = BOLD; textSize = r * if (limit >= 100) 0.72f else 0.95f }
    centerText("$limit", cx, cy, p)
}

abstract class UiView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {
    protected val dp = resources.displayMetrics.density
    protected fun c(id: Int) = ContextCompat.getColor(context, id)
    protected fun grad(x0: Float, x1: Float) =
        LinearGradient(x0, 0f, x1, 0f, ORANGE, CRIMSON, Shader.TileMode.CLAMP)
}

/** 半圓時速表；接近測速點時，超過速限的範圍以紅色標示 */
class GaugeView(ctx: Context, a: AttributeSet? = null) : UiView(ctx, a) {
    private val maxV = 160f
    private var shown = 0f
    private var anim: ValueAnimator? = null
    private var limit: Int? = null
    private var over = false
    private var valid = false
    private var target = 0

    private val track = paint(c(R.color.track), Paint.Style.STROKE).apply { strokeCap = Paint.Cap.ROUND }
    private val arc = paint(ORANGE, Paint.Style.STROKE).apply { strokeCap = Paint.Cap.ROUND }
    private val zone = paint(SIGN_RED, Paint.Style.STROKE)
    private val tick = paint(c(R.color.muted), Paint.Style.STROKE)
    private val label = paint(c(R.color.muted)).apply { typeface = BOLD }
    private val num = paint(c(R.color.text)).apply { typeface = BLACK }
    private val unit = paint(c(R.color.muted)).apply { typeface = BOLD }

    /** 內容沒變就不動，停車時才不會每秒重畫 */
    fun set(speed: Int, limit: Int?, over: Boolean, valid: Boolean) {
        if (contentDescription != null && target == speed && this.limit == limit && this.over == over && this.valid == valid) return
        this.limit = limit; this.over = over; this.valid = valid; target = speed
        contentDescription = if (valid) "時速 $speed 公里" else "尚無時速"
        anim?.cancel()
        val to = if (valid) speed.toFloat() else 0f
        if (!isAttachedToWindow) { shown = to; invalidate(); return }
        anim = ValueAnimator.ofFloat(shown, to).apply {
            duration = 700; interpolator = DecelerateInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        var ww = MeasureSpec.getSize(w)
        if (MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) ww = min(ww, (MeasureSpec.getSize(h) / 0.80f).toInt())
        ww = min(ww, (380 * dp).toInt())
        ww = min(ww, ((resources.displayMetrics.heightPixels - 110 * dp) / 0.80f).toInt())   // 橫式時不超出畫面
        setMeasuredDimension(if (MeasureSpec.getMode(w) == MeasureSpec.EXACTLY) MeasureSpec.getSize(w) else ww, (ww * 0.80f).toInt())
    }

    private fun deg(v: Float) = 150f + 240f * min(v, maxV) / maxV

    override fun onDraw(g: Canvas) {
        val s = min(width.toFloat(), height / 0.80f)
        val cx = width / 2f; val cy = s * 0.50f; val r = s * 0.42f
        val sw = s * 0.055f
        val box = RectF(cx - r, cy - r, cx + r, cy + r)
        track.strokeWidth = sw; arc.strokeWidth = sw; zone.strokeWidth = sw * 0.32f
        g.drawArc(box, 150f, 240f, false, track)
        limit?.let {
            val o = r + sw * 0.82f
            g.drawArc(RectF(cx - o, cy - o, cx + o, cy + o), deg(it.toFloat()), 390f - deg(it.toFloat()), false, zone)
        }
        if (shown > 0.5f) {
            arc.shader = grad(cx - r, cx + r)
            g.drawArc(box, 150f, deg(shown) - 150f, false, arc)
        }
        label.textSize = s * 0.034f; tick.strokeWidth = s * 0.004f
        for (v in 0..160 step 10) {
            val t = Math.toRadians(deg(v.toFloat()).toDouble())
            val r1 = r - sw * 0.85f; val r2 = r1 - s * if (v % 20 == 0) 0.022f else 0.012f
            g.drawLine(cx + r1 * cos(t).toFloat(), cy + r1 * sin(t).toFloat(), cx + r2 * cos(t).toFloat(), cy + r2 * sin(t).toFloat(), tick)
            if (v % 20 == 0) {
                val r3 = r2 - s * 0.032f
                g.centerText("$v", cx + r3 * cos(t).toFloat(), cy + r3 * sin(t).toFloat(), label)
            }
        }
        num.textSize = s * 0.27f
        num.color = if (over) CRIMSON else c(R.color.text)
        g.centerText(if (valid) "$target" else "--", cx, cy + s * 0.01f, num)
        unit.textSize = s * 0.05f
        g.centerText("km/h", cx, cy + s * 0.175f, unit)
    }
}

/** 速限牌；警示時往外發送波紋 */
class SignView(ctx: Context, a: AttributeSet? = null) : UiView(ctx, a) {
    private var limit: Int? = null
    private var phase = 0f
    private val wave = paint(Color.WHITE, Paint.Style.STROKE)
    private var pulsing = false
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100; repeatCount = ValueAnimator.INFINITE
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    fun set(limit: Int?, pulse: Boolean) {
        this.limit = limit
        visibility = if (limit == null) GONE else VISIBLE
        contentDescription = limit?.let { "速限 $it" }
        pulsing = pulse && limit != null
        if (pulsing && isAttachedToWindow) { if (!anim.isStarted) anim.start() } else anim.cancel()
        invalidate()
    }

    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(g: Canvas) {
        val l = limit ?: return
        val cx = width / 2f; val cy = height / 2f; val r = min(width, height) * 0.36f
        if (pulsing) for (k in 0..1) {
            val p = (phase + k * 0.5f) % 1f
            wave.strokeWidth = 2 * dp; wave.alpha = ((1 - p) * 170).toInt()
            g.drawCircle(cx, cy, r + p * min(width, height) * 0.14f, wave)
        }
        g.limitSign(cx, cy, r, l)
    }
}

/** 漸層進度條；區間測速時顯示走了多少，並標出文字 */
class BarView(ctx: Context, a: AttributeSet? = null) : UiView(ctx, a) {
    private var v = 0f
    private var text = ""
    private var base = Color.BLACK
    private val bg = paint(0x40FFFFFF)
    private val fg = paint(Color.WHITE)
    private val tx = paint(Color.WHITE).apply { typeface = BOLD }

    /** 放在色塊上：白色填滿，base 為色塊底色 */
    fun set(ratio: Float, text: String, base: Int) {
        v = ratio.coerceIn(0f, 1f); this.text = text; this.base = base; invalidate()
    }

    override fun onDraw(g: Canvas) {
        val h = height.toFloat(); val w = width.toFloat(); val r = if (h > 24 * dp) 14 * dp else h / 2
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW) }
        g.save(); g.clipPath(clip)
        g.drawRect(0f, 0f, w, h, bg)
        g.drawRect(0f, 0f, w * v, h, fg)
        if (text.isNotEmpty()) {
            tx.textSize = h * 0.42f; tx.textAlign = Paint.Align.LEFT
            val y = h / 2 - (tx.ascent() + tx.descent()) / 2
            tx.color = Color.WHITE; g.drawText(text, 14 * dp, y, tx)
            g.clipRect(0f, 0f, w * v, h)
            tx.color = base; g.drawText(text, 14 * dp, y, tx)
        }
        g.restore()
    }
}

/** 滑動啟動／滑動停止 */
class SlideView(ctx: Context, a: AttributeSet? = null) : UiView(ctx, a) {
    var onToggle: ((Boolean) -> Unit)? = null
    private var on = false
    private var pos = 0f            // 0 = 左, 1 = 右
    private var grab = -1f
    private var anim: ValueAnimator? = null
    private val bg = paint(c(R.color.track))
    private val fill = paint(ORANGE)
    private val knob = paint(Color.WHITE)
    private val tx = paint(c(R.color.text)).apply { typeface = BOLD }
    private val ic = paint(CRIMSON, Paint.Style.STROKE).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    init { isClickable = true; isFocusable = true; describe() }

    private fun describe() { contentDescription = if (on) "偵測中，點兩下停止" else "開始偵測，點兩下啟動" }

    fun set(running: Boolean) {
        if (grab >= 0 || (on == running && (anim?.isRunning == true || pos == (if (on) 1f else 0f)))) return
        on = running; describe(); settle()
    }

    private fun settle() {
        anim?.cancel()
        val to = if (on) 1f else 0f
        if (!isAttachedToWindow) { pos = to; invalidate(); return }
        if (pos == to) { invalidate(); return }
        anim = ValueAnimator.ofFloat(pos, to).apply {
            duration = 280; interpolator = OvershootInterpolator(1.1f)
            addUpdateListener { pos = (it.animatedValue as Float).coerceIn(0f, 1f); invalidate() }
            start()
        }
    }

    private fun travel() = width - height.toFloat()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val kx = pos * travel()
                if (e.x < kx - 8 * dp || e.x > kx + height + 8 * dp) return false
                anim?.cancel(); grab = e.x - kx
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (grab >= 0) { pos = ((e.x - grab) / travel()).coerceIn(0f, 1f); invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (grab >= 0) {
                grab = -1f
                val want = if (on) pos > 0.25f else pos > 0.75f
                val changed = want != on && e.actionMasked == MotionEvent.ACTION_UP
                if (changed) { on = want; describe() }
                settle()
                if (changed) { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onToggle?.invoke(on) }
            }
        }
        return true
    }

    /** 給 TalkBack 等輔助功能使用 */
    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_CLICK) {
            on = !on; describe(); settle(); onToggle?.invoke(on); return true
        }
        return super.performAccessibilityAction(action, args)
    }

    override fun onDraw(g: Canvas) {
        val h = height.toFloat(); val w = width.toFloat(); val r = h / 2
        val all = RectF(0f, 0f, w, h)
        g.drawRoundRect(all, r, r, bg)
        val kx = pos * travel()
        fill.shader = grad(0f, w)
        fill.alpha = 255
        g.drawRoundRect(RectF(0f, 0f, kx + h, h), r, r, fill)
        tx.textSize = h * 0.29f
        tx.color = c(R.color.text); tx.alpha = ((1 - pos * 2).coerceIn(0f, 1f) * 255).toInt()
        g.centerText("滑動開始偵測", (w + h) / 2, h / 2, tx)
        tx.color = Color.WHITE; tx.alpha = ((pos * 2 - 1).coerceIn(0f, 1f) * 255).toInt()
        g.centerText("偵測中・往左滑停止", (w - h) / 2, h / 2, tx)
        val k = h * 0.40f; val cx = kx + r; val cy = h / 2
        g.drawCircle(cx, cy, k, knob)
        ic.strokeWidth = h * 0.055f
        val q = k * 0.34f
        if (on) {
            g.drawLine(cx - q, cy, cx - q * 0.2f, cy + q * 0.8f, ic); g.drawLine(cx - q * 0.2f, cy + q * 0.8f, cx + q * 1.1f, cy - q * 0.7f, ic)
        } else {
            g.drawLine(cx - q, cy, cx + q, cy, ic); g.drawLine(cx + q, cy, cx + q * 0.2f, cy - q * 0.8f, ic); g.drawLine(cx + q, cy, cx + q * 0.2f, cy + q * 0.8f, ic)
        }
    }
}

/** 分段選擇：分頁、道路層級、提醒方式都用同一個元件 */
class TabsView(ctx: Context, a: AttributeSet? = null) : UiView(ctx, a) {
    private var items = listOf("行車", "設定")
    var onSelect: ((Int) -> Unit)? = null
    var index = 0; private set
    private var pos = 0f
    private val bg = paint(c(R.color.track)); private val pill = paint(ORANGE)
    private val tx = paint(c(R.color.text)).apply { typeface = BOLD }

    init { isFocusable = true; isClickable = true; describe() }

    private fun describe() { contentDescription = "目前選擇${items[index]}，點兩下切換到${items[(index + 1) % items.size]}" }

    fun setup(names: List<String>, selected: Int, onPick: (Int) -> Unit) {
        items = names; index = selected.coerceIn(0, names.size - 1); pos = index.toFloat()
        onSelect = onPick; describe(); invalidate()
    }

    fun select(i: Int, notify: Boolean = true) {
        if (i == index) return
        index = i; describe()
        if (isAttachedToWindow) ValueAnimator.ofFloat(pos, i.toFloat()).apply {
            duration = 260; interpolator = OvershootInterpolator(1.3f)
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }; start()
        } else { pos = i.toFloat(); invalidate() }
        if (notify) onSelect?.invoke(i)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) select((e.x / width * items.size).toInt().coerceIn(0, items.size - 1))
        return true
    }
    override fun performClick(): Boolean { super.performClick(); select((index + 1) % items.size); return true }

    override fun onDraw(g: Canvas) {
        val h = height.toFloat(); val w = width.toFloat(); val r = h / 2; val m = 4 * dp; val seg = (w - 2 * m) / items.size
        g.drawRoundRect(RectF(0f, 0f, w, h), r, r, bg)
        val x = m + pos.coerceIn(0f, items.size - 1f) * seg
        pill.shader = grad(x, x + seg)
        g.drawRoundRect(RectF(x, m, x + seg, h - m), r - m, r - m, pill)
        tx.textSize = min(h * 0.36f, 16 * dp)
        while (items.maxOf { tx.measureText(it) } > seg - 6 * dp && tx.textSize > 8 * dp) tx.textSize -= dp / 2
        items.forEachIndexed { i, t ->
            tx.color = if (i == index) Color.WHITE else c(R.color.muted)
            g.centerText(t, m + seg * (i + 0.5f), h / 2, tx)
        }
    }
}

/** 懸浮膠囊：接近測速點時變長；點一下展開「開啟 App」和「關閉」 */
class IslandView(ctx: Context) : UiView(ctx, null) {
    private var s = DriveState(); private var fix = false
    private var flash = false
    private val bg = paint(0xF2120E0D.toInt()); private val disc = paint(ORANGE)
    private val num = paint(Color.WHITE).apply { typeface = BLACK }
    private val t1 = paint(Color.WHITE).apply { typeface = BOLD; textSize = 15 * dp }
    private val t2 = paint(0xFFC9BBB2.toInt()).apply { textSize = 12 * dp }
    private val hh = 60 * dp

    private var nav: NavStep? = null
    private var pic: Bitmap? = null

    private var menu = false
    var touchX = 0f
    private val collapse = Runnable { menu = false; requestLayout(); invalidate() }
    private val btnW = 78 * dp
    private val btn = paint(Color.WHITE)
    private val bt = paint(Color.WHITE).apply { typeface = BOLD; textSize = 15 * dp }

    init { contentDescription = "測速提醒膠囊，點一下可開啟 App 或關閉" }

    /** 回傳按到什麼；第一次點只展開選單，5 秒沒動作就收回 */
    fun tap(): Int {
        removeCallbacks(collapse)
        if (!menu) { menu = true; requestLayout(); invalidate(); postDelayed(collapse, 5000); return NONE }
        val x = touchX - hh - 6 * dp
        collapse.run()
        return if (x < 0) NONE else if (x < btnW + 4 * dp) OPEN else CLOSE
    }

    companion object { const val NONE = 0; const val OPEN = 1; const val CLOSE = 2 }

    fun set(state: DriveState, hasFix: Boolean, step: NavStep?) {
        val n = step?.takeIf { Card.road(state) == null && Card.navFirst(state, it) }
        if (state == s && hasFix == fix && n == nav && NavBus.icon === pic && !state.over) return      // 沒變就不重畫；超速要閃，照樣更新
        s = state; fix = hasFix; nav = n; pic = NavBus.icon; flash = !flash
        requestLayout(); invalidate()
    }

    private fun lines(): Pair<String, String>? {
        nav?.let { return ((it.meters?.let { m -> Texts.distance(m) } ?: "") to it.instruction.take(12)) }
        if (!fix) return "等待 GPS" to "訊號中斷"
        s.cam?.let { return Texts.distance(s.meters) to it.kind.label }
        s.passed?.let { return "已通過" to "測速點" }
        s.section?.let { return "平均 ${it.avg.toInt()}" to "剩 ${Texts.distance(it.remaining.toInt())}" }
        return null
    }

    override fun onMeasure(w: Int, h: Int) {
        if (menu) { setMeasuredDimension((hh + 6 * dp + btnW * 2 + 8 * dp + 10 * dp).toInt(), hh.toInt()); return }
        val l = lines()
        var ww = hh + 44 * dp
        if (l != null) {
            ww = hh + 14 * dp + max(t1.measureText(l.first), t2.measureText(l.second)) + 18 * dp
            if (s.limit != null || nav != null) ww += 46 * dp
        }
        setMeasuredDimension(ww.toInt(), hh.toInt())
    }

    override fun onDraw(g: Canvas) {
        val w = width.toFloat(); val r = hh / 2
        bg.color = if (s.over && flash) 0xF2B3123A.toInt() else 0xF2120E0D.toInt()
        g.drawRoundRect(RectF(0f, 0f, w, hh), r, r, bg)
        disc.shader = if (s.over) null else grad(0f, hh); disc.color = CRIMSON
        g.drawCircle(r, r, r - 5 * dp, disc)
        val t = if (fix) "${s.speed}" else "--"
        num.textSize = if (t.length > 2) 20 * dp else 25 * dp
        g.centerText(t, r, r, num)
        if (menu) {
            listOf("開啟 App" to 0xFF4A413C.toInt(), "關閉" to CRIMSON).forEachIndexed { i, (label, c) ->
                val x = hh + 6 * dp + i * (btnW + 8 * dp)
                btn.color = c
                g.drawRoundRect(RectF(x, 8 * dp, x + btnW, hh - 8 * dp), 22 * dp, 22 * dp, btn)
                g.centerText(label, x + btnW / 2, r, bt)
            }
            return
        }
        val l = lines()
        t2.textAlign = Paint.Align.LEFT; t1.textAlign = Paint.Align.LEFT
        if (l == null) { g.drawText("km/h", hh, r + 4 * dp, t2); return }
        g.drawText(l.first, hh + 8 * dp, r - 2 * dp, t1)
        g.drawText(l.second, hh + 8 * dp, r + 15 * dp, t2)
        val n = nav
        if (n != null) {
            g.save(); g.translate(w - 54 * dp, r - 22 * dp)
            ArtRenderer.arrow(g, 44 * dp, n, NavBus.icon, Color.WHITE)
            g.restore()
        } else s.limit?.let { g.limitSign(w - 32 * dp, r, 20 * dp, it) }
    }
}

/**
 * 車機小卡片的圖（方形滿版、純色底、白字無陰影）。
 * 圖上只放一直在變、要一眼看到的數字；是什麼狀況、在哪裡，寫在框框下方的文字（CarSession.carText）。
 * 平常是藍底大時速；快到交流道才換成箭頭加小時速。
 * 實車測得：Android Auto 只取 ALBUM_ART 這一張，前景和毛玻璃背景用的是同一張圖。
 */
object ArtRenderer {
    private const val N = 320
    private const val C = N / 2f

    const val BLUE = 0xFF1E63D6.toInt()
    const val NAVY = 0xFF22385F.toInt()      // 沒在提醒時用較暗的藍，和「沒有測速」分得開
    const val AMBER = 0xFFC4581C.toInt()
    const val RED = 0xFFC22046.toInt()
    const val GREEN = 0xFF2E8B57.toInt()
    private const val ROAD_GREEN = 0xFF16733A.toInt()
    private const val NEAR = 0xFFFFB020.toInt()

    /** 依目前狀態選擇內容：交流道、測速、時速；停止提醒或尚未開始時只有時速 */
    fun card(ctx: Context): Bitmap {
        val n = NavBus.step; val s = DriveBus.state
        val road = if (DriveBus.running && DriveBus.hasFix) Card.road(s) else null
        val t = (android.os.SystemClock.elapsedRealtime() / 1000).toInt()
        return when {
            road != null -> fork(road, N, N, 1f).frame((frameNow() + .5f) / FRAMES)
            n != null && Card.navFirst(s, n) -> navCard(ctx, Prefs.cardStyle(ctx, CardPart.NAV), n, NavBus.icon, if (DriveBus.hasFix) s.speed else null, t)
            !DriveBus.running -> idle(ctx, null, "按 START", true, t)
            !DriveBus.hasFix -> idle(ctx, null, "等待 GPS", DriveBus.paused, t)
            DriveBus.paused -> idle(ctx, s.speed, "已停止", true, t)
            s.cam != null || s.section != null || s.passed != null -> camCard(ctx, Prefs.cardStyle(ctx, CardPart.CAM), s, t)
            else -> idle(ctx, s.speed, "沒有測速", false, t)
        }
    }

    private fun idle(ctx: Context, v: Int?, word: String, dim: Boolean, tick: Int, style: CardStyle = Prefs.cardStyle(ctx, CardPart.IDLE)) =
        if (style == CardStyle.PLAIN) speed(v, if (dim) NAVY else BLUE) else scene(ctx, CardModel.idle(v, word, tick, dim), style)

    private fun camCard(ctx: Context, style: CardStyle, s: DriveState, tick: Int) = when {
        style != CardStyle.PLAIN -> scene(ctx, CardModel.of(s, tick), style)
        s.cam != null || s.section != null -> alert(s)
        else -> passed(s)
    }

    private fun navCard(ctx: Context, style: CardStyle, n: NavStep, icon: Bitmap?, v: Int?, tick: Int) =
        if (style == CardStyle.PLAIN) nav(n, icon, v) else scene(ctx, CardModel.of(n, v, tick), style, n, icon)

    /** 設定頁的預覽圖 */
    fun sample(ctx: Context, p: CardPart, style: CardStyle): Bitmap = when (p) {
        CardPart.IDLE -> idle(ctx, 98, "沒有測速", false, 0, style)
        CardPart.CAM -> camCard(ctx, style, DriveState(98, Cam("p", Kind.FIXED, "", 0.0, 0.0, 110, null), 200, 500, false, 110), 0)
        CardPart.NAV -> navCard(ctx, style, NavParser.parse("800 公尺", "靠右下交流道 18 號出口 大湳")!!, null, 92, 0)
    }

    // ---------- 環形、路牌、道路三種樣式：CardScene 排好，這裡只負責畫 ----------

    private val faces = HashMap<CardStyle, Typeface>()
    private fun face(ctx: Context, s: CardStyle) = faces.getOrPut(s) {
        try { Typeface.createFromAsset(ctx.assets, "fonts/${s.name.lowercase(java.util.Locale.US)}.ttf") } catch (e: Exception) { BLACK }
    }

    private fun scene(ctx: Context, m: CardModel, style: CardStyle, n: NavStep? = null, icon: Bitmap? = null): Bitmap {
        val (b, g) = canvas()
        val f = face(ctx, style)
        for (o in CardScene(m, style).build()) when (o) {
            is Op.Num -> text(g, f, o.s, o.x, o.cy, o.maxW, o.size, o.color, o.align)
            is Op.Chip -> {
                val q = fitRuns(f, o.s, o.maxW - 24, o.size); val w = runs(f, o.s, q, 0).sumOf { it.second.measureText(it.first).toDouble() }.toFloat() + 24
                val x = when (o.align) { 0 -> o.x - w / 2; 1 -> o.x; else -> o.x - w }; val h = q * 1.16f
                g.drawRoundRect(RectF(x, o.cy - h / 2, x + w, o.cy + h / 2), 10f, 10f, paint(o.back))
                text(g, f, o.s, x + 12, o.cy, o.maxW, q, o.color, 1)
            }
            is Op.Arrow -> if (n != null) { g.save(); g.translate(o.x, o.y); arrow(g, o.size, n, icon, o.color); g.restore() }
            else -> op(g, o)
        }
        return b
    }

    /** 數字和英文用樣式自己的字型，中文用系統粗體 */
    private fun runs(f: Typeface, s: String, size: Float, c: Int): List<Pair<String, Paint>> =
        LATIN.findAll(s).map { r -> r.value to paint(c).apply { typeface = if (r.value[0].code < 0x2000) f else BOLD; textSize = if (r.value[0].code < 0x2000) size else size * .94f } }.toList()
    private val LATIN = Regex("[ -~]+|[^ -~]+")

    private fun fitRuns(f: Typeface, s: String, w: Float, from: Float): Float {
        val now = runs(f, s, from, 0).sumOf { it.second.measureText(it.first).toDouble() }.toFloat()
        return if (now <= w) from else max(16f, from * w / now)
    }

    private fun text(g: Canvas, f: Typeface, s: String, x: Float, cy: Float, w: Float, size: Float, c: Int, align: Int) {
        val q = fitRuns(f, s, w, size); val rs = runs(f, s, q, c)
        val tw = rs.sumOf { it.second.measureText(it.first).toDouble() }.toFloat()
        val box = android.graphics.Rect(); paint(c).apply { typeface = f; textSize = q }.getTextBounds("0", 0, 1, box)
        var at = when (align) { 0 -> x - tw / 2; 1 -> x; else -> x - tw }
        for ((t, p) in rs) { p.textAlign = Paint.Align.LEFT; g.drawText(t, at, cy + box.height() / 2f, p); at += p.measureText(t) }
    }

    /** 畫好的道路圖與它的場景；箭頭另外疊上去 */
    class ForkArt(val scene: ForkScene, val base: Bitmap, val scale: Float) {
        /** 把跑到 p（0～1）的箭頭畫在 g 上，座標為設計尺寸 */
        fun arrows(g: Canvas, p: Float) { for (o in scene.arrows(p)) op(g, o) }
        /** 車機用：底圖加上這一格的箭頭 */
        fun frame(p: Float): Bitmap = if (!scene.moving) base else base.copy(Bitmap.Config.ARGB_8888, true).also { b -> val g = Canvas(b); g.scale(scale, scale); arrows(g, p) }
    }

    /** 車機一秒換一格，五格跑完一趟；手機上是連續的 */
    const val FRAMES = 5
    fun frameNow() = (android.os.SystemClock.elapsedRealtime() / 1000 % FRAMES).toInt()

    private val forkCache = LinkedHashMap<String, ForkArt>()

    /** 前方道路圖。w、h 為設計尺寸，scale 為輸出倍率；底圖同一個路口只畫一次 */
    fun fork(r: RoadPic, w: Int, h: Int, scale: Float): ForkArt = forkCache.getOrPut("${r.key}|$w|$h|$scale") {
        while (forkCache.size >= 6) forkCache.remove(forkCache.keys.first())
        val same = r.match.result == NavMatch.Result.SAME; val diff = r.match.result == NavMatch.Result.DIFFERENT
        val b = Bitmap.createBitmap((w * scale).toInt(), (h * scale).toInt(), Bitmap.Config.ARGB_8888)
        val g = Canvas(b); g.scale(scale, scale)
        val scene = ForkScene(r.fork, w, h, if (same) r.match.branch else -1, if (diff) "和 Google 不同，看路標" else null, ForkScene.RED)
        for (o in scene.build()) op(g, o)
        ForkArt(scene, b, scale)
    }

    private fun ink(i: Ink) = paint(if (i.solid) i.stops[0].second else Color.BLACK).apply {
        if (!i.solid) shader = LinearGradient(0f, i.y0, 0f, i.y1, i.stops.map { it.second }.toIntArray(), i.stops.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)
    }

    private fun op(g: Canvas, o: Op) {
        when (o) {
            is Op.Poly -> g.drawPath(Path().apply { moveTo(o.pts[0], o.pts[1]); for (i in 2 until o.pts.size step 2) lineTo(o.pts[i], o.pts[i + 1]); close() }, ink(o.ink))
            is Op.Box -> {
                val r = RectF(o.x, o.y, o.x + o.w, o.y + o.h)
                g.drawRoundRect(r, o.r, o.r, ink(o.ink))
                o.line?.let { g.drawRoundRect(r, o.r, o.r, paint(it, Paint.Style.STROKE).apply { strokeWidth = o.lineW }) }
            }
            is Op.Disc -> g.drawCircle(o.cx, o.cy, o.r, paint(o.color))
            is Op.Arc -> g.drawArc(RectF(o.cx - o.r, o.cy - o.r, o.cx + o.r, o.cy + o.r), o.from, o.sweep, false, paint(o.color, Paint.Style.STROKE).apply { strokeWidth = o.w; strokeCap = Paint.Cap.ROUND })
            is Op.Frame -> g.drawRoundRect(RectF(o.x, o.y, o.x + o.w, o.y + o.h), o.r, o.r, paint(o.color, Paint.Style.STROKE).apply { strokeWidth = o.line })
            is Op.Num, is Op.Chip, is Op.Arrow -> {}                      // scene() 自己畫
            is Op.Label -> { val p = small(o.size, o.color); while (p.measureText(o.s) > o.maxW && p.textSize > o.min) p.textSize -= 1; g.centerText(o.s, o.cx, o.cy, p) }
            is Op.Pill -> {
                val p = small(o.size, 0xFF1B2432.toInt()); val w = p.measureText(o.s) + 30
                g.drawRoundRect(RectF(o.cx - w / 2 + 1, o.y + 3, o.cx + w / 2 + 1, o.y + 3 + o.h), o.h / 2, o.h / 2, paint(0x590D1A33))
                g.drawRoundRect(RectF(o.cx - w / 2, o.y, o.cx + w / 2, o.y + o.h), o.h / 2, o.h / 2, paint(Color.WHITE))
                g.centerText(o.s, o.cx, o.y + o.h / 2, p)
            }
        }
    }

    private fun canvas(): Pair<Bitmap, Canvas> {
        val b = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888)
        return b to Canvas(b)
    }

    private fun fit(p: Paint, t: String, w: Float, from: Float): Paint {
        p.textSize = from
        while (p.measureText(t) > w && p.textSize > 16) p.textSize -= 2
        return p
    }

    /** 純色底＋大數字 */
    private fun tile(g: Canvas, base: Int, t: String, cy: Float, w: Float, from: Float) {
        g.drawColor(base)
        g.centerText(t, C, cy, fit(paint(Color.WHITE).apply { typeface = BLACK }, t, w, from))
    }

    private fun small(size: Float, c: Int = Color.WHITE) = paint(c).apply { typeface = BOLD; textSize = size }

    /** 只有大時速，放到最大 */
    private fun speed(v: Int?, base: Int): Bitmap {
        val (b, g) = canvas()
        tile(g, base, v?.toString() ?: "--", C, 292f, 270f)
        return b
    }

    private fun km(n: NavStep) = n.meters?.let {
        if (it >= 1000) "%.1f".format(java.util.Locale.US, it / 1000.0).removeSuffix(".0") + " km" else "$it m"
    } ?: ""

    /** 接近測速點或區間測速中；超速時整個變紅 */
    private fun alert(s: DriveState): Bitmap {
        val (b, g) = canvas()
        tile(g, if (s.over) RED else AMBER, "${s.speed}", 98f, 290f, 172f)
        val sec = s.section
        val main = if (s.cam != null) "${s.meters} m" else "均 ${sec!!.avg.toInt()}"
        val sub = if (s.cam != null) "" else "剩 ${"%.1f".format(java.util.Locale.US, sec!!.remaining / 1000)} km"
        val lim = s.limit
        if (lim != null) g.limitSign(72f, 244f, 56f, lim)
        val x = if (lim != null) 224f else C
        val w = if (lim != null) 180f else 290f
        g.centerText(main, x, if (sub.isEmpty()) 246f else 216f, fit(paint(Color.WHITE).apply { typeface = BLACK }, main, w, if (sub.isEmpty()) 84f else 58f))
        if (sub.isNotEmpty()) g.centerText(sub, x, 274f, fit(small(40f), sub, w, 40f))
        return b
    }

    /** 剛通過測速點 */
    private fun passed(s: DriveState): Bitmap {
        val (b, g) = canvas()
        tile(g, GREEN, "${s.speed}", 108f, 290f, 190f)
        val st = paint(Color.WHITE, Paint.Style.STROKE).apply { strokeWidth = 14f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        g.drawPath(Path().apply { moveTo(46f, 254f); lineTo(66f, 275f); lineTo(100f, 234f) }, st)
        g.centerText("已通過", 204f, 255f, small(58f))
        return b
    }

    /** 深灰＝一般轉彎，綠＝交流道或岔路，橘黃＝300 公尺內 */
    fun nav(n: NavStep, icon: Bitmap?, speed: Int?): Bitmap {
        val (b, g) = canvas()
        val near = n.important && (n.meters ?: Int.MAX_VALUE) <= 300
        g.drawColor(if (near) NEAR else if (n.important) ROAD_GREEN else 0xFF33353B.toInt())
        val fg = if (near) 0xFF1A1413.toInt() else Color.WHITE
        g.save(); g.translate(C - 84f, 4f); arrow(g, 168f, n, icon, fg); g.restore()
        g.centerText(km(n), C, 204f, fit(paint(fg).apply { typeface = BLACK }, km(n), 290f, 62f))
        val t = n.instruction.take(8)
        g.centerText(t, C, 256f, fit(small(44f, fg), t, 300f, 44f))
        speed?.let { g.centerText("$it km/h", C, 298f, small(30f, fg)) }
        return b
    }

    /** 手機畫面上的箭頭方塊 */
    fun navTile(n: NavStep, icon: Bitmap?): Bitmap {
        val b = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888); val g = Canvas(b)
        val near = n.important && (n.meters ?: Int.MAX_VALUE) <= 300
        g.drawColor(if (near) 0xFFFFB020.toInt() else if (n.important) 0xFF16733A.toInt() else 0xFF2B2B2E.toInt())
        g.translate(24f, 24f); arrow(g, 192f, n, icon, if (near) 0xFF1A1413.toInt() else Color.WHITE)
        return b
    }

    /**
     * 岔路圖：要走的那條粗而亮，不走的變淡。
     * 左右不明時改用 Google 的箭頭圖，不自行猜方向。
     */
    fun arrow(g: Canvas, s: Float, n: NavStep, icon: Bitmap?, color: Int) {
        val side = n.side
        if (side == null) {
            if (icon != null) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                p.colorFilter = android.graphics.PorterDuffColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN)
                g.drawBitmap(icon, null, RectF(s * 0.08f, s * 0.08f, s * 0.92f, s * 0.92f), p)
            } else {
                g.centerText("!", s / 2, s / 2, paint(color).apply { typeface = BLACK; textSize = s * 0.7f })
            }
            return
        }
        g.save()
        if (side == NavStep.Side.LEFT) g.scale(-1f, 1f, s / 2, 0f)      // 以靠右為基準，靠左就鏡射
        val st = paint(color, Paint.Style.STROKE).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        fun head(x: Float, y: Float, deg: Float) {
            g.save(); g.translate(x, y); g.rotate(deg)
            g.drawPath(Path().apply { moveTo(0f, -s * 0.17f); lineTo(s * 0.17f, s * 0.08f); lineTo(-s * 0.17f, s * 0.08f); close() }, paint(color))
            g.restore()
        }
        if (n.action == NavStep.Action.TURN) {
            st.strokeWidth = s * 0.13f
            g.drawPath(Path().apply { moveTo(s * 0.32f, s * 0.90f); lineTo(s * 0.32f, s * 0.50f); quadTo(s * 0.32f, s * 0.32f, s * 0.50f, s * 0.32f); lineTo(s * 0.68f, s * 0.32f) }, st)
            head(s * 0.76f, s * 0.32f, 90f)
        } else {
            st.strokeWidth = s * 0.09f; st.alpha = 95
            g.drawLine(s * 0.36f, s * 0.60f, s * 0.36f, s * 0.12f, st)     // 不走的主線
            st.strokeWidth = s * 0.14f; st.alpha = 255
            g.drawPath(Path().apply { moveTo(s * 0.36f, s * 0.92f); lineTo(s * 0.36f, s * 0.70f); quadTo(s * 0.38f, s * 0.54f, s * 0.52f, s * 0.44f); lineTo(s * 0.68f, s * 0.31f) }, st)
            head(s * 0.75f, s * 0.255f, 51f)
        }
        g.restore()
    }

    fun appIcon(ctx: Context): Bitmap = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888).also {
        ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher)?.run { setBounds(0, 0, N, N); draw(Canvas(it)) }
    }
}

/** 手機上的前方道路圖：底圖不變，只有箭頭一直往要走的方向跑。看不到時不動，省電 */
class ForkView(c: Context, a: AttributeSet?) : androidx.appcompat.widget.AppCompatImageView(c, a) {
    private var art: ArtRenderer.ForkArt? = null

    fun show(r: RoadPic) {
        val n = ArtRenderer.fork(r, 360, 440, resources.displayMetrics.density.coerceAtMost(3f))
        if (n !== art) { art = n; setImageBitmap(n.base) }
    }

    override fun onDraw(g: Canvas) {
        super.onDraw(g)
        val k = art ?: return
        if (!k.scene.moving) return
        g.save()
        g.scale(width / 360f, width / 360f)
        k.arrows(g, android.os.SystemClock.uptimeMillis() % LAP_MS / LAP_MS.toFloat())
        g.restore()
        if (isShown) postInvalidateDelayed(40)
    }

    private companion object { const val LAP_MS = 1900L }
}
