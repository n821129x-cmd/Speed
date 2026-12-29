package tw.tcri.speedcam

/** 服務與畫面之間的狀態。只在主執行緒使用。 */
object DriveBus {
    var running = false
    /** 提醒暫停：GPS 照跑、只顯示時速，不提醒也不出聲 */
    var paused = false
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
    /** 超速 > 300 公尺內的交流道 > 測速點 > 2 公里內的交流道、500 公尺內的轉彎 > 時速 */
    fun navFirst(s: DriveState, n: NavStep?): Boolean {
        if (n == null || DriveBus.paused) return false
        if (!DriveBus.running) return true
        if (s.over) return false
        val d = n.meters ?: return false
        if (n.important && d <= 300) return true
        if (s.cam != null) return n.important && d <= 1000 && d < s.meters
        if (s.section != null) return n.important && d <= 1000
        return if (n.important) d <= 2000 else n.action == NavStep.Action.TURN && d <= 500
    }
}

/** 畫面、懸浮窗、Android Auto 共用的文字 */
object Texts {
    fun distance(m: Int) = if (m >= 1000) String.format(java.util.Locale.US, "%.1f", m / 1000.0).removeSuffix(".0") + " 公里" else "$m 公尺"

    fun navTitle(n: NavStep) = (n.meters?.let { distance(it) + " " } ?: "") + n.instruction

    /** Android Auto 第二行 */
    fun line(s: DriveState, hasFix: Boolean): String {
        if (!hasFix) return "等待 GPS 訊號"
        if (DriveBus.paused) return "提醒已停止，按 START 開始"
        val c = s.cam
        if (c != null) return "${c.kind.label} ${distance(s.meters)}" + (c.limit?.let { "・限 $it" } ?: "")
        if (s.passed != null) return "已通過測速點"
        s.section?.let {
            return "區間平均 ${it.avg.toInt()}" + (it.cam.limit?.let { l -> "／限 $l" } ?: "") + "・剩 ${distance(it.remaining.toInt())}"
        }
        // 還遠時，時速優先，下一步放在第二行
        NavBus.step?.let { return "下一步 ${navTitle(it)}" }
        return "附近沒有測速點"
    }
}
