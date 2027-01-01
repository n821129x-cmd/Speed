package tw.tcri.speedcam

/** 服務與畫面之間的狀態。只在主執行緒使用。 */
object DriveBus {
    @Volatile var running = false       // 通知執行緒會讀
    /** 開始提醒的時間（elapsedRealtime） */
    var startedAt = 0L
    /** 提醒暫停：GPS 照跑、只顯示時速，不提醒也不出聲 */
    var paused = false
    /** 主畫面正在前景 */
    var appVisible = false
    var state = DriveState()
    var status = "尚未啟動"
    /** 有有效的 GPS 訊號 */
    var hasFix = false
    /** 前方交流道；null = Google 地圖沒有在導航，或前方沒有要上下交流道 */
    var road: RoadPic? = null
    val listeners = LinkedHashSet<() -> Unit>()
    fun notifyChanged() = listeners.toList().forEach { it() }
}

/** 小卡片現在該顯示哪一種內容 */
object Card {
    /** 交流道：排在超速與 300 公尺內的測速點之後，其他都讓給它 */
    fun road(s: DriveState): RoadPic? = DriveBus.road?.takeIf { DriveBus.running && DriveBus.hasFix && !DriveBus.paused && !s.over && !(s.cam != null && s.meters <= 300 && s.meters < it.left) }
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
        return "附近沒有測速點"
    }
}
