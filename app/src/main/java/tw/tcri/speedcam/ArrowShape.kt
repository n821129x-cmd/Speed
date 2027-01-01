package tw.tcri.speedcam

/**
 * 箭頭圖的左右。尾巴在下面，箭頭在上面：比較兩邊的重心，箭頭偏左就是靠左、偏右就是靠右。
 * 直走、兩條匯成一條的圖左右對稱，回傳 null。Google 把不走的那條畫成半透明，所以只看不透明的部分。
 */
object ArrowShape {
    /** a：每個點的不透明度 0～1，n×n，由上往下 */
    fun side(a: FloatArray, n: Int): NavStep.Side? {
        val on = { x: Int, y: Int -> a[y * n + x] >= .8f }
        val rows = (0 until n).filter { y -> (0 until n).any { on(it, y) } }
        if (rows.size < n / 4) return null
        val top = rows.first(); val h = rows.last() - top + 1
        fun mid(from: Int, to: Int): Double? { var c = 0; var s = 0.0; for (y in from until to) for (x in 0 until n) if (on(x, y)) { c++; s += x }; return if (c == 0) null else s / c }
        val head = mid(top, top + h * 2 / 5) ?: return null
        val tail = mid(top + h * 4 / 5, top + h) ?: return null
        val d = (head - tail) / n
        return if (d > .07) NavStep.Side.RIGHT else if (d < -.07) NavStep.Side.LEFT else null
    }
}
