package tw.tcri.speedcam

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import android.widget.ImageView

/** 手機小視窗（子母畫面），不需要懸浮視窗權限 */
class MiniActivity : Activity() {
    private lateinit var img: ImageView
    private val redraw = { img.setImageBitmap(ArtRenderer.card(this)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xFF1B1615.toInt()) }
        setContentView(img)
    }

    private var visible = false

    override fun onStart() { super.onStart(); visible = true; current = this; DriveBus.miniVisible = true; DriveBus.listeners.add(redraw); redraw() }
    override fun onStop() { visible = false; DriveBus.miniVisible = false; DriveBus.listeners.remove(redraw); super.onStop() }

    override fun onResume() {
        super.onResume()
        if (isInPictureInPictureMode) return
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(1, 1)).build())
        } catch (e: Exception) { finish(); return }
    }

    override fun onPictureInPictureModeChanged(pip: Boolean, c: Configuration) {
        super.onPictureInPictureModeChanged(pip, c)
        if (pip) return
        // 放大 → 開主畫面；按 X 關閉（此時已不可見）→ 直接結束
        if (visible) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onDestroy() { if (current === this) current = null; super.onDestroy() }

    companion object {
        private var current: MiniActivity? = null
        fun close() { current?.finish() }
    }
}
