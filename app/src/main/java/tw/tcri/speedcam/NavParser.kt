package tw.tcri.speedcam

/** Google Maps 導航的「下一步」 */
data class NavStep(
    val meters: Int?,
    val action: Action,
    val side: Side?,          // null = 通知沒寫清楚；此時顯示 Google 的箭頭圖，不自行猜測
    val place: String,
    val raw: String,
    /** 已經在國道或高架上（例如系統交流道轉接），此時說「接」而不是「上」 */
    val fromUp: Boolean = false,
    /** Google 只寫路名、沒寫出口，因為人在國道或高架上而推得是要下去 */
    val guess: Boolean = false
) {
    enum class Action(val label: String) {
        EXIT("下交流道"), RAMP("走匝道"), FORK(""), TURN(""), OTHER("")
    }
    enum class Side { LEFT, RIGHT }

    /** 交流道或岔路：變色並播語音；一般轉彎只更新畫面 */
    val important get() = action == Action.EXIT || action == Action.RAMP || action == Action.FORK

    /** 例：靠右 下交流道、左轉、直行 */
    val instruction: String
        get() {
            val s = when (side) { Side.LEFT -> "左"; Side.RIGHT -> "右"; null -> null }
            return when (action) {
                Action.RAMP -> (s?.let { "靠$it " } ?: "") + (NavParser.upTarget(raw)?.let { (if (fromUp) "接" else "上") + it } ?: action.label)
                Action.EXIT -> (s?.let { "靠$it " } ?: "") + action.label
                Action.FORK -> s?.let { "靠$it" } ?: raw
                Action.TURN -> if (raw.contains("迴轉")) "迴轉" else s?.let { "${it}轉" } ?: raw
                Action.OTHER -> if (CONTINUE.containsMatchIn(raw)) "繼續直行" else raw
            }
        }

    internal companion object {
        /** 實際格式：「沿著國道1號繼續行駛」 */
        val CONTINUE = Regex("沿著?(.+?)(?:繼續)?(?:行駛|直行)|繼續直行")
    }

    /** 語音用：只念前兩個地名，並略過純數字的路線編號 */
    val spokenPlace: String
        get() {
            val m = NavParser.EXIT_NO.find(place)
            if (action == Action.RAMP && NavParser.upTarget(raw) != null) return place.split('、').filter { it.isNotEmpty() && NavParser.upTarget(it) == null && !it.matches(Regex("[\\d甲乙]+")) }.take(2).joinToString("，")
            val names = (if (m != null) place.substring(m.range.last + 1) else place)
                .split('、', '/', '／', '・').map { it.trim() }.filter { it.isNotEmpty() && !it.matches(Regex("[\\d甲乙]+")) }.take(2)
            return (listOfNotNull(m?.let { "${it.groupValues[1]} 號${it.groupValues[2]}出口" }) + names).joinToString("，")
        }

    /** 判斷是否同一個路口 */
    val key get() = raw
}

/**
 * 解析導航通知文字。格式已用 Google 地圖（繁中、國1南向往台南）實際錄到的通知核對；測試放在 NavParserTest。
 */
object NavParser {
    private val DIST = Regex("(\\d{1,3}(?:,\\d{3})+|\\d+(?:\\.\\d+)?)\\s*(公里|公尺|km|m)(?![a-zA-Z])", RegexOption.IGNORE_CASE)
    private val ROUNDABOUT = Regex("圓環|roundabout", RegexOption.IGNORE_CASE)
    private val EXIT = Regex("下交流道|交流道出口|(?<!個)出口|駛出|駛離|take (the )?exit|\\bexit\\b", RegexOption.IGNORE_CASE)
    private val RAMP = Regex("上交流道|匝道|匯入|併入|\\bramp\\b|\\bmerge\\b", RegexOption.IGNORE_CASE)
    private val FORK = Regex("靠左|靠右|靠中間|keep (left|right)", RegexOption.IGNORE_CASE)
    private val TURN = Regex("左轉|右轉|迴轉|向左|向右|turn (left|right)|u-turn", RegexOption.IGNORE_CASE)
    private val LEFT = Regex("靠左|左轉|向左|左側|\\bleft\\b", RegexOption.IGNORE_CASE)
    private val RIGHT = Regex("靠右|右轉|向右|右側|\\bright\\b", RegexOption.IGNORE_CASE)
    private val PLACE = Regex("[^\\s，,。・·:：（）()／/]{1,12}?(?:系統)?(?:交流道|服務區|休息站|端)")
    private val TOWARD = Regex("(?:往|朝|走|進入|接)([^，,。]{1,16})")

    /** 實際格式有兩種：「324 號出口」「18 平鎮系統 號出口」 */
    internal val EXIT_NO = Regex("(\\d+[A-Za-z]?)\\s*([^\\d\\s/]{0,8}?)\\s*號出口")

    private val UP_ROAD = Regex("國道\\s*\\d+\\s*號?\\s*甲?|高速公路|高架|快速道路|快速公路|[台臺]\\s*(?:61|62|64|65|66|68|72|74|76|78|82|84|86|88)\\s*[甲乙]?\\s*線")
    /** 下一步的道路是國道、高架或快速道路時，回傳要怎麼稱呼 */
    internal fun upTarget(raw: String): String? {
        val m = UP_ROAD.find(raw.substringBefore('/')) ?: return null
        return when {
            m.value.startsWith("國道") -> m.value.replace(" ", "")
            m.value == "高速公路" -> "國道"
            m.value == "高架" -> "高架"
            m.value.startsWith("快速") -> "快速道路"
            else -> m.value.replace(" ", "").replace('臺', '台')
        }
    }

    /** 剩餘時間、抵達時間那一類，不是路線指示 */
    private val ETA = Regex("分鐘|小時|預計|\\d:\\d\\d|\\bmin\\b|\\bhr\\b|\\bETA\\b|arriv", RegexOption.IGNORE_CASE)
    fun isEta(s: String) = ETA.containsMatchIn(s)

    /**
     * 從通知的各個欄位挑出標題與內文。一般放在標題與內文；Android 16 以後 Google 改用「即時更新」，
     * 有些版本那兩欄是空的，改從其他欄位找，但不拿剩餘時間、抵達時間來充數。都沒有就回傳 null。
     */
    fun pick(title: String?, text: String?, others: List<String?>): Pair<String?, String?>? {
        fun ok(s: String?) = !s.isNullOrBlank() && !isEta(s)
        if (ok(title) || ok(text)) return (if (ok(title)) title else null) to (if (ok(text)) text else null)
        val r = others.filter { ok(it) }.map { it!!.trim() }.distinct()
        if (r.isEmpty()) return null
        val d = r.firstOrNull { (DIST.find(it)?.range?.first ?: 99) <= 4 }
        return d to r.filter { it != d }.joinToString("，").ifEmpty { null }
    }

    fun distance(text: String): Int? {
        val m = DIST.find(text) ?: return null
        val v = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        return if (m.groupValues[2].lowercase().let { it == "公里" || it == "km" }) (v * 1000).toInt() else v.toInt()
    }

    /** title、text 為通知標題與內文；兩者順序因版本而異 */
    fun parse(title: String?, text: String?, fromUp: Boolean = false): NavStep? {
        val parts = listOfNotNull(title, text).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var meters: Int? = null
        val rest = ArrayList<String>()
        for (p in parts) {
            val m = if (meters == null) DIST.find(p) else null
            // 只有開頭的距離才是到下一步的距離，避免誤用總里程
            if (m != null && m.range.first <= 4) {
                meters = distance(p)
                val left = p.removeRange(m.range).trim(' ', '·', '•', '・', '-', '–', '—', '|', '後', '，', ',')
                if (left.isNotEmpty()) rest.add(left)
            } else rest.add(p)
        }
        val raw = rest.joinToString("，")
        if (raw.isEmpty()) return null

        val action = when {
            ROUNDABOUT.containsMatchIn(raw) -> NavStep.Action.OTHER
            EXIT.containsMatchIn(raw) -> NavStep.Action.EXIT
            RAMP.containsMatchIn(raw) -> NavStep.Action.RAMP
            FORK.containsMatchIn(raw) -> NavStep.Action.FORK
            // 只寫路名、沒寫「匝道」：「900 公尺｜國道1號」。0 公尺是導航剛開始時報目前道路，不算
            NavStep.CONTINUE.find(raw) == null && meters != 0 && upTarget(raw) != null -> NavStep.Action.RAMP
            TURN.containsMatchIn(raw) -> NavStep.Action.TURN
            else -> NavStep.Action.OTHER
        }
        val l = LEFT.containsMatchIn(raw); val r = RIGHT.containsMatchIn(raw)
        val side = if (action == NavStep.Action.OTHER || l == r) null else if (l) NavStep.Side.LEFT else NavStep.Side.RIGHT
        val cleaned = raw.replace(Regex("下交流道|上交流道|交流道出口"), " ")
        // 實際格式：「324 號出口 大灣 / 臺南 / 180」
        val exitNo = EXIT_NO.find(raw)
        val road = NavStep.CONTINUE.find(raw)?.groupValues?.get(1)?.trim().orEmpty()
        val place = if (exitNo != null) (listOf("${exitNo.groupValues[1]} 號${exitNo.groupValues[2]}出口 " + raw.substring(exitNo.range.last + 1).trim().trimStart('，', ','))
                .first().split('/').joinToString("、") { it.trim() }).trim()
            else if (action == NavStep.Action.OTHER) road
            else if (action == NavStep.Action.RAMP && upTarget(raw) != null && !RAMP.containsMatchIn(raw))
                raw.removePrefix("前往").split('/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("、")
            else PLACE.find(cleaned)?.value?.replace(Regex("^(靠[左右]|前往|往|朝|走|從|在|於|進入)+"), "")
            ?: TOWARD.find(cleaned)?.groupValues?.get(1)?.trim() ?: ""
        return NavStep(meters, action, side, place, raw, fromUp)
    }
}

/** 由導航的連續步驟推得目前在國道／高架上還是平面。看不出來就回傳 null，不猜 */
class NavRoad {
    /** 剛下交流道，接下來的路名是匝道盡頭要走的路，不是下一個出口 */
    private var left = false
    private var now: NavStep? = null

    /**
     * 人在國道、快速道路、高架上時，Google 有些出口只寫路名（實際錄到「2.4 公里｜辛亥路二段」「230 公尺｜新屋」），
     * 沒有「出口」兩個字。這時下一步一定是要下去，當成下交流道提醒。
     */
    fun real(s: NavStep, on: RoadSense.On?): NavStep {
        if (on != RoadSense.On.EXPRESS || left || (s.meters ?: 0) <= 0 || s.raw.startsWith("前往") || s.raw.contains("重新規劃") || s.raw.contains("目的地")) return s
        if (s.action != NavStep.Action.OTHER || NavStep.CONTINUE.containsMatchIn(s.raw) || NavParser.upTarget(s.raw) != null || s.raw.contains("圓環")) return s
        return s.copy(action = NavStep.Action.EXIT, place = s.raw.split('/').joinToString("、") { it.trim() }, guess = true)
    }

    /** sense：GPS 判斷目前在上面還是平面 */
    fun next(s: NavStep?, sense: RoadSense.On?) {
        val p = now
        if (s == null) left = false
        else if (p != null && s.raw != p.raw && !s.raw.contains("重新規劃")) {
            if (real(p, sense).action == NavStep.Action.EXIT) left = true
            if (NavStep.CONTINUE.containsMatchIn(s.raw) || NavParser.upTarget(s.raw) != null || NavParser.EXIT_NO.containsMatchIn(s.raw) || sense == RoadSense.On.GROUND) left = false
        }
        now = s
        next(s)
    }

    var on: RoadSense.On? = null; private set
    val up get() = on == RoadSense.On.EXPRESS

    fun next(s: NavStep?) {
        val road = s?.let { NavStep.CONTINUE.find(it.raw)?.groupValues?.get(1).orEmpty() }.orEmpty()
        on = when {
            s == null -> null
            // 「N 號出口」「沿著國道1號繼續行駛」只有已經在上面才會出現
            NavParser.EXIT_NO.containsMatchIn(s.raw) || s.action == NavStep.Action.EXIT -> RoadSense.On.EXPRESS
            road.isNotEmpty() && NavParser.upTarget(road) != null -> RoadSense.On.EXPRESS
            s.action == NavStep.Action.TURN -> RoadSense.On.GROUND
            else -> null
        }
    }
}

/** 三段語音：2 公里、800、300 公尺，各只講一次；中途進入時不補講較遠的 */
class NavAnnouncer {
    private var key = ""
    private var last = Int.MAX_VALUE
    private val said = HashSet<Int>()

    fun next(s: NavStep): String? {
        val d = s.meters
        if (s.key != key || (d != null && last != Int.MAX_VALUE && d > last + 500)) {
            key = s.key; said.clear(); last = Int.MAX_VALUE
            if (d != null && d < 30) said.addAll(STAGES)      // 重新規劃後已經在路口上，來不及提醒
        }
        if (d == null) return null
        last = d
        if (!s.important) return null
        val t = STAGES.firstOrNull { d <= it } ?: return null
        if (t in said) return null
        said.addAll(STAGES.filter { it >= t })
        val what = s.instruction.replace(" ", "，") + if (s.spokenPlace.isEmpty()) "" else "，${s.spokenPlace}"
        return when (t) {
            300 -> what
            else -> "前方 ${if (d >= 1000) "%.1f".format(java.util.Locale.US, d / 1000.0).removeSuffix(".0") + " 公里" else "$d 公尺"}，$what"
        }
    }

    private companion object { val STAGES = listOf(300, 800, 2000) }
}
