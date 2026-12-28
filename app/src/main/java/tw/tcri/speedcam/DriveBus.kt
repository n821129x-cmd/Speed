package tw.tcri.speedcam

/** 服務與畫面之間的狀態。只在主執行緒使用。 */
object DriveBus {
    var running = false
    /** 主畫面正在前景 */
    var appVisible = false
    /** 小視窗開著 */
    var miniVisible = false
    var state = DriveState()
    var status = "尚未啟動"
    /** 有有效的 GPS 訊號 */
    var hasFix = false
    val listeners = LinkedHashSet<() -> Unit>()
    fun notifyChanged() = listeners.toList().forEach { it() }
}

/** 小卡片現在該顯示哪一種內容 */
object Card {
    /** 超速 > 即將到的交流道 > 測速點 > 一般導航 > 時速 */
    fun navFirst(s: DriveState, n: NavStep?): Boolean {
        if (n == null) return false
        if (!DriveBus.running) return true
        if (s.over) return false
        val d = n.meters ?: Int.MAX_VALUE
        if (n.important && d <= 300) return true
        if (s.cam != null || s.section != null) return n.important && d <= 1000 && d < (if (s.cam != null) s.meters else Int.MAX_VALUE)
        return true
    }
}

/** 畫面、懸浮窗、Android Auto 共用的文字 */
object Texts {
    fun distance(m: Int) = if (m >= 1000) String.format(java.util.Locale.US, "%.1f 公里", m / 1000.0) else "$m 公尺"

    fun navTitle(n: NavStep) = (n.meters?.let { distance(it) + " " } ?: "") + n.instruction

    /** Android Auto 第二行 */
    fun line(s: DriveState, hasFix: Boolean): String {
        if (!hasFix) return "等待 GPS 訊號"
        val c = s.cam
        if (c != null) return "${c.kind.label} ${distance(s.meters)}" + (c.limit?.let { "・限 $it" } ?: "")
        s.section?.let {
            return "區間平均 ${it.avg.toInt()}" + (it.cam.limit?.let { l -> "／限 $l" } ?: "") + "・剩 ${distance(it.remaining.toInt())}"
        }
        return "附近沒有測速點"
    }
}
