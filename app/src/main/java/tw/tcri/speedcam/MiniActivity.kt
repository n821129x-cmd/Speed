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

    override fun onStart() { super.onStart(); DriveBus.listeners.add(redraw); redraw() }
    override fun onStop() { DriveBus.listeners.remove(redraw); super.onStop() }

    override fun onResume() {
        super.onResume()
        if (isInPictureInPictureMode) return
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(1, 1)).build())
        } catch (e: Exception) { finish(); return }
    }

    override fun onPictureInPictureModeChanged(pip: Boolean, c: Configuration) {
        super.onPictureInPictureModeChanged(pip, c)
        if (!pip) { startActivity(Intent(this, MainActivity::class.java)); finish() }
    }
}
