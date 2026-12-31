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
    /** 交流道圖；null = Google 沒有要在前方上下交流道，或設定用 Google 箭頭 */
    var road: RoadPic? = null
    val listeners = LinkedHashSet<() -> Unit>()
    fun notifyChanged() = listeners.toList().forEach { it() }
}

/** 目前要顯示的交流道、還有多遠、和 Google 比對的結果；title 是 Google 要你做的動作，例如「靠右 下交流道」 */
class RoadPic(val fork: Fork, val left: Int, val match: NavMatch.Match, val title: String = "") {
    /** 圖只在這個值改變時才需要重畫 */
    val key get() = "${fork.id}|${match.result}|${match.branch}"
    /** 圖下方的字 */
    val note get() = if (match.result == NavMatch.Result.DIFFERENT) "和 Google 不同，看路標" else title.ifEmpty { "前方交流道" }
}

/** 小卡片現在該顯示哪一種內容 */
object Card {
    /** 前方道路圖：排在超速與 300 公尺內的測速點之後，其他都讓給它 */
    fun road(s: DriveState): RoadPic? = DriveBus.road?.takeIf { !DriveBus.paused && !s.over && !(s.cam != null && s.meters <= 300) }

    /** 交流道、匝道、岔路在這個距離內，才取代時速 */
    const val NAV_FROM_M = 2000

    /** 超速 > 300 公尺內的交流道 > 測速點 > 2 公里內的交流道 > 時速。一般轉彎不佔用卡片 */
    fun navFirst(s: DriveState, n: NavStep?): Boolean {
        if (n == null || DriveBus.paused || s.over || !n.important) return false
        val d = n.meters ?: return false
        if (d <= 300) return true
        if (s.cam != null) return d <= 1000 && d < s.meters
        if (s.section != null) return d <= 1000
        return d <= NAV_FROM_M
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
