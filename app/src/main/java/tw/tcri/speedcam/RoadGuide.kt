package tw.tcri.speedcam

import kotlin.math.abs
import kotlin.math.max

/**
 * 前方交流道要顯示的內容。車機、手機畫面、膠囊都用這一份。
 * mark 是要走的那一條；sign 是要走哪條路；title 是動作，例如「靠右 下交流道」；road 是目前走的路
 */
data class RoadPic(val fork: Fork, val left: Int, val mark: Int, val sign: NavSign, val title: String, val road: String) {
    /** 底圖只在這個值改變時才需要重畫 */
    val key get() = "${fork.id}|${fork.branches.size}|$mark|$sign"
    val side get() = if (fork.branches.size < 2 || mark < 0) null else if (mark == 0) NavStep.Side.LEFT else if (mark == fork.branches.size - 1) NavStep.Side.RIGHT else null
    val meters get() = (left + 5) / 10 * 10
}

/**
 * 決定現在要不要顯示交流道，以及圖上畫什麼。
 *
 * 只有 Google 地圖正在導航，而且下一步是國道、快速道路、高架的上下或岔路時才有內容（由 NavRoad.road 篩選）。
 * 圖資對得上就畫真實的路形；對不上就畫示意圖。兩種都一樣：綠色箭頭往要走的方向跑，路牌寫要走哪條路。
 */
class RoadGuide(forks: ForkNet, net: RoadNet) {
    private val tracker = ForkTracker(forks, net)
    /** 幾公尺前出現：國道主線、其他 */
    var freewayFrom = 800
    var otherFrom = 400
    private var old: RoadPic? = null

    fun reset() { tracker.reset(); old = null }

    /** step：要提示的下一步，沒有就是 null；seconds：幾秒前收到的；side：從 Google 箭頭圖看出的左右；road：目前走的路 */
    fun update(f: Fix, on: RoadSense.On, level: AlertEngine.Level, step: NavStep?, seconds: Long, side: NavStep.Side? = null, road: String = ""): RoadPic? {
        tracker.freewayFrom = freewayFrom; tracker.otherFrom = otherFrom
        tracker.step = step; tracker.seconds = seconds
        val k = tracker.update(f, on, level)
        old = real(k, step, seconds * f.kmh / 3.6, side, road) ?: sketch(k, step, seconds, f.kmh, side, road)
        return old
    }

    private fun real(k: Fork?, s: NavStep?, moved: Double, side: NavStep.Side?, road: String): RoadPic? {
        if (k == null) return null
        val same = old?.takeIf { it.fork === k }
        // 快到路口時 Google 會提早換成下一步：距離對得上才是在說這個路口，否則保留原本的內容
        if (s?.meters != null && abs(s.meters - moved - tracker.left) <= (if (s.guess) 800 else 300)) {
            val m = NavMatch.match(k, tracker.left, s, 0, check = false)
            if (s.guess && m.result != NavMatch.Result.SAME) return same?.copy(left = tracker.left)
            val mark = when (m.result) {
                NavMatch.Result.SAME -> m.branch
                NavMatch.Result.DIFFERENT -> -1
                else -> same?.mark ?: guess(k, s, s.side ?: side)
            }
            if (mark >= 0) {
                // Google 沒寫路名時，用圖資的路名
                val b = k.branches[mark]
                val sign = s.sign.let { if (it.name.isEmpty() && b.known) it.copy(no = it.no.ifEmpty { b.exit }, name = b.name) else it }
                return RoadPic(k, tracker.left, mark, sign, s.instruction, k.road.ifEmpty { road })
            }
        }
        return same?.copy(left = tracker.left)
    }

    /** 路名對不上時，看得出是哪一條才標：左右明確，或要離開主線而旁邊只有一條岔路 */
    private fun guess(k: Fork, s: NavStep, side: NavStep.Side?): Int {
        if (k.branches.size != 2) return -1
        val out = k.branches.indexOfFirst { !it.main }.takeIf { k.branches.count { b -> b.main } == 1 }
        val by = side?.let { if (it == NavStep.Side.LEFT) 0 else 1 }
        if (s.action == NavStep.Action.EXIT || (s.action == NavStep.Action.RAMP && s.fromUp)) return if (out == null) by ?: -1 else if (by == null || by == out) out else -1
        return by ?: -1
    }

    private fun sketch(k: Fork?, s: NavStep?, seconds: Long, kmh: Double, side: NavStep.Side?, road: String): RoadPic? {
        if (s?.meters == null || seconds > 60 || s.guess) return null
        val d = s.meters - seconds * kmh / 3.6
        val far = NavParser.EXIT_NO.containsMatchIn(s.raw) || (s.action != NavStep.Action.AFTER && road.startsWith("國道")) || (k != null && k.freeway && !k.ramp)
        // 慢 60 公尺：圖資算的距離和 Google 差一點，先等真實路形，免得示意圖閃一下就換掉
        if (d > (if (far) freewayFrom else otherFrom) - (if (old == null) 60 else 0) || d < -40) return null
        val w = s.side ?: side
        val same = old?.takeIf { it.fork.id == SKETCH && it.side == w && it.fork.road == road }
        return RoadPic(same?.fork ?: Fork.sketch(road, w), max(0.0, d).toInt(), Fork.sketchMark(w), s.sign, s.instruction, road)
    }

    private companion object { const val SKETCH = "0,0,0" }
}
