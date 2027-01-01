package tw.tcri.speedcam

import android.graphics.Bitmap
import android.graphics.Color

/** 從 Google 通知上的箭頭圖看出靠左還是靠右。看不清楚就回傳 null，不猜。計算在 ArrowShape（可直接測試） */
object ArrowSide {
    fun of(b: Bitmap): NavStep.Side? {
        val n = 40; val s = Bitmap.createScaledBitmap(b, n, n, true); val px = IntArray(n * n); s.getPixels(px, 0, n, 0, 0, n, n)
        return ArrowShape.side(FloatArray(n * n) { Color.alpha(px[it]) / 255f }, n)
    }
}
