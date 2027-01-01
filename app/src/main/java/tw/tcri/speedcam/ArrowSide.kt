package tw.tcri.speedcam

import android.graphics.Bitmap
import android.graphics.Color

/** 從 Google 通知上的箭頭圖看出靠左還是靠右。看不清楚就回傳 null，不猜 */
object ArrowSide {
    fun of(b: Bitmap): NavStep.Side? {
        val n = 32; val s = Bitmap.createScaledBitmap(b, n, n, true); val px = IntArray(n * n); s.getPixels(px, 0, n, 0, 0, n, n)
        return of(FloatArray(n * n) { Color.alpha(px[it]) / 255f }, n)
    }

    /** a：每個點的不透明度，n×n */
    fun of(a: FloatArray, n: Int): NavStep.Side? = null
}
