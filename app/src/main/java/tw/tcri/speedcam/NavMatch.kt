package tw.tcri.speedcam

import kotlin.math.abs

/**
 * 拿 Google 導航寫的路名，和道路圖上的路名互相確認。只比對「距離、路名、出口編號」。
 * 路名沒對上不等於不一致（兩邊用詞常不同），所以只有明確矛盾才算不一致。
 */
object NavMatch {
    enum class Result { NONE, SAME, DIFFERENT }
    class Match(val result: Result, val branch: Int = -1)
    val NONE = Match(Result.NONE)

    private const val NEAR_M = 150
    private val USELESS = Regex("重新規劃|迴轉|繼續直行|沿著?.+(?:行駛|直行)")
    /** Google 用詞 -> 圖資用詞 */
    internal val ALIAS = mapOf(
        "福爾摩沙高速公路" to "國道3號", "中山高速公路" to "國道1號", "建國高架道路" to "建國快速道路",
        "蔣渭水高速公路" to "國道5號", "水沙連高速公路" to "國道6號"
    )
    private val NUM = "零一二三四五六七八九十"

    fun norm(s: String): String {
        var t = s.map { c -> if (c in '！'..'～') c - 0xFEE0 else c }.joinToString("").replace('臺', '台').replace(" ", "")
        t = t.removePrefix("前往").replace(Regex("出口匝道|入口匝道|交流道|號出口|\\([東西南北]\\)"), "")
        t = Regex("國道([一二三四五六八十]+)號").replace(t) { "國道${NUM.indexOf(it.groupValues[1])}號" }
        t = Regex("^台(\\d+[甲乙]?)$").replace(t) { "台${it.groupValues[1]}線" }
        return ALIAS[t] ?: t
    }

    /** seconds：這則通知是幾秒前收到的；left：到路口的距離。check = false 時只比路名，距離由呼叫端先確認 */
    fun match(f: Fork, left: Int, s: NavStep?, seconds: Long, check: Boolean = true): Match {
        if (s == null || USELESS.containsMatchIn(s.raw)) return NONE
        if (check) {
            val d = s.meters ?: return NONE
            if (seconds > 10 || f.crowded || abs(d - left) > NEAR_M) return NONE
        }
        val ex = NavParser.EXIT_NO.find(s.raw)
        val no = ex?.groupValues?.get(1)?.uppercase()
        val words = (listOfNotNull(ex?.groupValues?.get(2)) + (if (ex != null) s.raw.removeRange(ex.range) else s.raw).split('/', '、', '，').flatMap { p ->
            // 「國道1號 福爾摩沙高速公路」「台4線 春日路」：編號和路名都算
            val t = p.trim(); listOf(t) + t.split(' ')
        }).map { norm(it) }.filter { it.length >= 2 && !it.matches(Regex("\\d+[甲乙]?")) }.toSet()
        val hit = f.branches.indices.filter { i ->
            val b = f.branches[i]
            (no != null && b.exit.isNotEmpty() && b.exit.uppercase() == no) || (b.alts + b.name).any { it != Fork.LOOK && norm(it) in words }
        }
        if (hit.size == 1) {
            val i = hit[0]
            val wrongSide = f.branches.size == 2 && s.side != null && (s.side == NavStep.Side.LEFT) != (i == 0)
            return Match(if (wrongSide) Result.DIFFERENT else Result.SAME, i)
        }
        // 雙方都有出口編號卻不同
        val mine = f.branches.map { it.exit }.filter { it.isNotEmpty() }
        if (hit.isEmpty() && no != null && mine.isNotEmpty() && mine.none { it.uppercase() == no }) return Match(Result.DIFFERENT)
        return NONE
    }
}
