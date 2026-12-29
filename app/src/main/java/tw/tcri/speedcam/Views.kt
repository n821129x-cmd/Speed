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

    fun set(speed: Int, limit: Int?, over: Boolean, valid: Boolean) {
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
    private val wave = paint(CRIMSON, Paint.Style.STROKE)
    private var pulsing = false
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100; repeatCount = ValueAnimator.INFINITE
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    fun set(limit: Int?, pulse: Boolean) {
        this.limit = limit
        visibility = if (limit == null) INVISIBLE else VISIBLE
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
    private var hot = false
    private val bg = paint(c(R.color.track))
    private val fg = paint(ORANGE)
    private val tx = paint(Color.WHITE).apply { typeface = BOLD }

    fun set(ratio: Float, text: String = "", hot: Boolean = false) {
        v = ratio.coerceIn(0f, 1f); this.text = text; this.hot = hot; invalidate()
    }

    override fun onDraw(g: Canvas) {
        val h = height.toFloat(); val w = width.toFloat(); val r = if (h > 24 * dp) 14 * dp else h / 2
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW) }
        g.save(); g.clipPath(clip)
        g.drawRect(0f, 0f, w, h, bg)
        fg.shader = if (hot) null else grad(0f, w); fg.color = CRIMSON
        g.drawRect(0f, 0f, w * v, h, fg)
        if (text.isNotEmpty()) {
            tx.textSize = h * 0.42f; tx.textAlign = Paint.Align.LEFT
            val y = h / 2 - (tx.ascent() + tx.descent()) / 2
            tx.color = c(R.color.text); g.drawText(text, 14 * dp, y, tx)
            g.clipRect(0f, 0f, w * v, h)
            tx.color = Color.WHITE; g.drawText(text, 14 * dp, y, tx)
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
        if (grab >= 0 || (on == running && anim?.isRunning == true)) return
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

/** 懸浮窗：平時是小膠囊，接近測速點時變長 */
class IslandView(ctx: Context) : UiView(ctx, null) {
    private var s = DriveState(); private var fix = false
    private var flash = false
    private val bg = paint(0xF2120E0D.toInt()); private val disc = paint(ORANGE)
    private val num = paint(Color.WHITE).apply { typeface = BLACK }
    private val t1 = paint(Color.WHITE).apply { typeface = BOLD; textSize = 15 * dp }
    private val t2 = paint(0xFFC9BBB2.toInt()).apply { textSize = 12 * dp }
    private val hh = 60 * dp

    private var nav: NavStep? = null

    fun set(state: DriveState, hasFix: Boolean, step: NavStep?) {
        s = state; fix = hasFix; flash = !flash
        nav = step?.takeIf { Card.navFirst(state, it) }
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
 * 車機小卡片的圖。畫成圓形，角落透明。
 * Android Auto 會把同一張圖模糊後當背景，所以數字周圍刻意壓暗，
 * 讓「白字＋暗圈」模糊後剛好等於底色，背景就只剩毛玻璃，不會透出數字。
 */
object ArtRenderer {
    private const val N = 320
    private const val RAD = 158f
    private const val C = N / 2f

    private const val GRAY = 0xFF7A808C.toInt()
    private const val AMBER = 0xFFC4581C.toInt()
    private const val RED = 0xFFC22046.toInt()
    private const val GREEN = 0xFF2E8B57.toInt()
    private const val ROAD_GREEN = 0xFF16733A.toInt()
    private const val NEAR = 0xFFFFB020.toInt()

    /** 依目前狀態選擇內容：交流道、測速、時速；停止提醒或尚未開始時只有時速 */
    fun card(ctx: Context): Bitmap {
        val n = NavBus.step; val s = DriveBus.state
        return when {
            n != null && Card.navFirst(s, n) -> nav(n, NavBus.icon, if (DriveBus.hasFix) s.speed else null)
            !DriveBus.running -> speed(null, null)
            s.cam != null || s.section != null -> alert(s, DriveBus.hasFix)
            s.passed != null -> passed(s)
            else -> speed(if (DriveBus.hasFix) s.speed else null, n.takeIf { !DriveBus.paused })
        }
    }

    /** 乾淨背景用：只有底色 */
    fun plain(): Bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also {
        val s = DriveBus.state
        it.eraseColor(if (s.over) RED else if (s.cam != null || s.section != null) AMBER else if (s.passed != null) GREEN else 0xFF2A2D33.toInt())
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

    /** 圓底＋大數字。數字附近依筆畫密度壓暗，見類別說明 */
    private fun disc(g: Canvas, base: Int, t: String, cy: Float, w: Float, from: Float) {
        val p = fit(paint(Color.WHITE).apply { typeface = BLACK }, t, w, from)
        val m = N / 4
        val mask = Bitmap.createBitmap(m, m, Bitmap.Config.ARGB_8888)
        Canvas(mask).apply { scale(0.25f, 0.25f); centerText(t, C, cy, p) }
        val px = IntArray(m * m); mask.getPixels(px, 0, m, 0, 0, m, m)
        var lo = FloatArray(m * m) { (px[it] ushr 24) / 255f }
        repeat(3) { lo = blur(lo, m, 6) }
        val br = Color.red(base); val bg = Color.green(base); val bb = Color.blue(base)
        for (i in px.indices) {
            val k = lo[i] / max(0.25f, 1 - lo[i])
            fun d(v: Int) = (v - (255 - v) * k).toInt().coerceIn(0, 255)
            px[i] = Color.rgb(d(br), d(bg), d(bb))
        }
        mask.setPixels(px, 0, m, 0, 0, m, m)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fill.shader = android.graphics.BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .apply { setLocalMatrix(android.graphics.Matrix().apply { setScale(4f, 4f) }) }
        g.drawCircle(C, C, RAD, fill)
        g.centerText(t, C, cy, p)
    }

    private fun blur(a: FloatArray, m: Int, r: Int): FloatArray {
        val h = FloatArray(a.size); val out = FloatArray(a.size); val w = 2f * r + 1
        for (y in 0 until m) { var s = 0f
            for (x in -r until m) { if (x + r < m) s += a[y * m + x + r]; if (x - r - 1 >= 0) s -= a[y * m + x - r - 1]; if (x >= 0) h[y * m + x] = s / w } }
        for (x in 0 until m) { var s = 0f
            for (y in -r until m) { if (y + r < m) s += h[(y + r) * m + x]; if (y - r - 1 >= 0) s -= h[(y - r - 1) * m + x]; if (y >= 0) out[y * m + x] = s / w } }
        return out
    }

    private fun small(size: Float, c: Int = Color.WHITE) = paint(c).apply { typeface = BOLD; textSize = size }

    /** 只有時速；導航中則在下半部放下一步的箭頭 */
    private fun speed(v: Int?, next: NavStep?): Bitmap {
        val (b, g) = canvas(); val t = v?.toString() ?: "--"
        if (next == null) {
            disc(g, GRAY, t, 146f, 252f, 210f)
            g.centerText("km/h", C, 256f, small(34f))
            return b
        }
        disc(g, GRAY, t, 100f, 214f, 132f)
        g.save()
        g.clipPath(Path().apply { addCircle(C, C, RAD, Path.Direction.CW) })
        g.drawRect(0f, 176f, N.toFloat(), N.toFloat(), paint(if (next.important) ROAD_GREEN else 0xFF33353B.toInt()))
        g.restore()
        g.save(); g.translate(44f, 184f); arrow(g, 96f, next, NavBus.icon, Color.WHITE); g.restore()
        g.centerText(km(next), 214f, 211f, fit(paint(Color.WHITE).apply { typeface = BLACK }, km(next), 136f, 46f))
        // 箭頭已經畫出左右，這裡只寫動作，字才夠大
        val i = next.action.label.ifEmpty { next.instruction }.take(6)
        g.centerText(i, 204f, 256f, fit(small(34f), i, 126f, 34f))
        return b
    }

    private fun km(n: NavStep) = n.meters?.let {
        if (it >= 1000) "%.1f".format(java.util.Locale.US, it / 1000.0).removeSuffix(".0") + " km" else "$it m"
    } ?: ""

    /** 接近測速點或區間測速中；超速時整個變紅 */
    private fun alert(s: DriveState, fix: Boolean): Bitmap {
        val (b, g) = canvas()
        disc(g, if (s.over) RED else AMBER, if (fix) "${s.speed}" else "--", 102f, 210f, 140f)
        val sec = s.section
        val main = if (s.cam != null) "${s.meters} m" else "均 ${sec!!.avg.toInt()}"
        val sub = s.cam?.kind?.label ?: "剩 ${"%.1f".format(java.util.Locale.US, sec!!.remaining / 1000)} km"
        val lim = s.limit
        if (lim != null) g.limitSign(92f, 216f, 44f, lim)
        val x = if (lim != null) 212f else C
        g.centerText(main, x, 200f, fit(paint(Color.WHITE).apply { typeface = BLACK }, main, 144f, 48f))
        g.centerText(sub, x - if (lim != null) 8f else 0f, 250f, fit(small(32f), sub, 122f, 32f))
        return b
    }

    /** 剛通過測速點 */
    private fun passed(s: DriveState): Bitmap {
        val (b, g) = canvas()
        disc(g, GREEN, "${s.speed}", 112f, 220f, 156f)
        val st = paint(Color.WHITE, Paint.Style.STROKE).apply { strokeWidth = 11f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        g.drawPath(Path().apply { moveTo(68f, 226f); lineTo(82f, 241f); lineTo(108f, 210f) }, st)
        g.centerText("已通過", 184f, 227f, small(44f))
        return b
    }

    /** 深灰＝一般轉彎，綠＝交流道或岔路，橘黃＝300 公尺內 */
    fun nav(n: NavStep, icon: Bitmap?, speed: Int?): Bitmap {
        val (b, g) = canvas()
        val near = n.important && (n.meters ?: Int.MAX_VALUE) <= 300
        g.drawCircle(C, C, RAD, paint(if (near) NEAR else if (n.important) ROAD_GREEN else 0xFF33353B.toInt()))
        val fg = if (near) 0xFF1A1413.toInt() else Color.WHITE
        g.save(); g.translate(C - 70f, 14f); arrow(g, 140f, n, icon, fg); g.restore()
        g.centerText(km(n), C, 186f, fit(paint(fg).apply { typeface = BLACK }, km(n), 230f, 58f))
        val t = n.instruction.take(8)
        g.centerText(t, C, 236f, fit(small(38f, fg), t, 240f, 38f))
        speed?.let { g.centerText("$it km/h", C, 277f, small(26f, fg)) }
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
