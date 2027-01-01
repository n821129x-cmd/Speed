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
    /** Google 只寫路名、沒寫出口，由 GPS 位置推得是要下去；要圖資也有這個出口才算數 */
    val guess: Boolean = false
) {
    enum class Action(val label: String) {
        EXIT("下交流道"), RAMP("走匝道"), FORK(""), TURN(""), OTHER(""),
        /** 下交流道之後，匝道上或匝道盡頭要走的路 */
        AFTER("")
    }
    enum class Side { LEFT, RIGHT }

    /** 交流道、匝道、高架上的岔路；一般轉彎不算。能不能提示還要看人在哪裡，見 NavRoad.road */
    val important get() = action == Action.EXIT || action == Action.RAMP || action == Action.FORK || action == Action.AFTER

    /** 例：靠右 下交流道、左轉、直行 */
    val instruction: String
        get() {
            val s = when (side) { Side.LEFT -> "左"; Side.RIGHT -> "右"; null -> null }
            return when (action) {
                Action.RAMP -> (s?.let { "靠$it " } ?: "") + (NavParser.upTarget(raw)?.let { (if (fromUp) "接" else "上") + it } ?: action.label)
                Action.EXIT -> (s?.let { "靠$it " } ?: "") + action.label
                Action.FORK -> s?.let { "靠$it" } ?: raw
                Action.AFTER -> (s?.let { "靠$it " } ?: "") + "往 " + place.substringBefore('、')
                Action.TURN -> if (raw.contains("迴轉")) "迴轉" else s?.let { "${it}轉" } ?: raw
                Action.OTHER -> if (CONTINUE.containsMatchIn(raw)) "繼續直行" else raw
            }
        }

    internal companion object {
        /** 實際格式：「沿著國道1號繼續行駛」 */
        val VERB = Regex("靠[左右]|[左右]轉|向[左右]|匝道|交流道|匯入|併入")
        val CONTINUE = Regex("沿著?(.+?)(?:繼續)?(?:行駛|直行)|繼續直行")
    }

    /** 圖上路名牌的內容：要走哪條路 */
    val sign: NavSign
        get() {
            fun names(s: String) = s.split('/', '／', '、', '，').map { it.trim().removePrefix("前往").trim() }.filter { it.isNotEmpty() && !it.matches(Regex("[\\d甲乙]+")) }
            val ex = NavParser.EXIT_NO.find(raw)
            val all = when {
                ex != null -> listOfNotNull(ex.groupValues[2].trim().ifEmpty { null }) + names(raw.substring(ex.range.last + 1))
                action == Action.RAMP && NavParser.upTarget(raw) != null -> listOf(NavParser.upName(raw)) + names(raw).filter { NavParser.upTarget(it) == null && !VERB.containsMatchIn(it) }
                action == Action.FORK && raw.contains('/') -> names(raw.replace(VERB, " "))
                place.isNotEmpty() -> names(place)
                else -> listOfNotNull(NavParser.upTarget(raw))
            }.distinct()
            return NavSign(ex?.groupValues?.get(1).orEmpty(), all.firstOrNull().orEmpty(), all.drop(1).take(2).joinToString("・"))
        }

    /** 語音用：只念前兩個地名，並略過純數字的路線編號 */
    val spokenPlace: String
        get() {
            if (action == Action.AFTER) return ""
            val m = NavParser.EXIT_NO.find(place)
            if (action == Action.RAMP && NavParser.upTarget(raw) != null) return place.split('、').filter { it.isNotEmpty() && NavParser.upTarget(it) == null && !it.matches(Regex("[\\d甲乙]+")) }.take(2).joinToString("，")
            val names = (if (m != null) place.substring(m.range.last + 1) else place)
                .split('、', '/', '／', '・').map { it.trim() }.filter { it.isNotEmpty() && !it.matches(Regex("[\\d甲乙]+")) }.take(2)
            return (listOfNotNull(m?.let { "${it.groupValues[1]} 號${it.groupValues[2]}出口" }) + names).joinToString("，")
        }

    /** 判斷是否同一個路口 */
    val key get() = raw
}

/** 路名牌：出口編號、要走的路或地名、再往哪裡。例：18、大湳、桃園 */
data class NavSign(val no: String = "", val name: String = "", val toward: String = "") {
    val empty get() = no.isEmpty() && name.isEmpty()
    val text get() = "$no $name".trim()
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

    /** 路牌上的寫法：「福爾摩沙高速公路」→ 國道3號，「建國高架道路」→ 建國高架 */
    internal fun upName(raw: String): String {
        val t = raw.substringBefore('/').replace(NavStep.VERB, " ").trim(' ', '，', ',', '上', '接', '往', '走')
        NavMatch.ALIAS[t.split(' ')[0]]?.takeIf { it.startsWith("國道") }?.let { return it }
        return if (upTarget(raw) == "高架" && t.length in 3..10) t.removeSuffix("道路") else upTarget(raw) ?: t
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

/** 由導航的連續步驟推得目前在國道／高架上還是平面，並決定哪些步驟要提示。看不出來就回傳 null，不猜 */
class NavRoad {
    /** 剛下交流道，還沒走完匝道盡頭的路口 */
    private var left = false
    /** 下交流道之後走到第幾個路口 */
    private var after = 0
    /** 依 Google 前後說過的話，它認為現在在上面（true）還是平面（false）；剛開始或重新規劃後是 null */
    private var high: Boolean? = null
    private var now: NavStep? = null
    /** 這一步最近一次報的距離；快到時 Google 會把距離拿掉 */
    private var close = 9999
    /** 目前走的路，取自「沿著國道1號繼續行駛」或剛走上的國道 */
    var name = ""; private set

    private fun plain(s: NavStep) = (s.action == NavStep.Action.OTHER || s.action == NavStep.Action.TURN) && (s.meters ?: 0) > 0 &&
        !s.raw.startsWith("前往") && !s.raw.contains("重新規劃") && !s.raw.contains("目的地") && !s.raw.contains("圓環") &&
        !NavStep.CONTINUE.containsMatchIn(s.raw) && NavParser.upTarget(s.raw) == null

    /**
     * 補上 Google 沒寫明的動作：
     * 人在國道、快速道路、高架上時，有些出口只寫路名（實際錄到「2.4 公里｜辛亥路二段」），下一步一定是要下去，當成下交流道。
     * 只有 GPS 覺得在上面、Google 沒提過時標成 guess：高架下面的平面道路也會是這樣，要圖資也有這個出口才算。
     * 剛下交流道時，接下來兩個路口（實際錄到「230 公尺｜新屋」「50 公尺｜青年路」）就是下去之後要走的路。
     */
    fun real(s: NavStep, on: RoadSense.On?): NavStep {
        if (!plain(s)) return s
        val names = s.place.ifEmpty { s.raw.replace(NavStep.VERB, " ").split('/').map { it.trim(' ', '，', ',', '走', '往') }.filter { it.isNotEmpty() }.joinToString("、") }
        if (left) return if (after in 1..2 && names.isNotEmpty()) s.copy(action = NavStep.Action.AFTER, place = names) else s
        if (on == RoadSense.On.GROUND || high == false || (high == null && on != RoadSense.On.EXPRESS)) return s
        return s.copy(action = NavStep.Action.EXIT, place = names, guess = high != true)
    }

    /** 要不要提示這一步：只有國道、快速道路、高架的上下與岔路，以及剛下來要走哪條。平面道路的轉彎、靠左靠右都不提示 */
    fun road(s: NavStep, on: RoadSense.On?): NavStep? {
        if (s.meters == null || s.raw.startsWith("前往") || s.raw.contains("重新規劃")) return null
        val r = real(s, on); val up = high ?: (on == RoadSense.On.EXPRESS)
        val ok = when (r.action) {
            NavStep.Action.EXIT -> up || r.raw.contains("交流道") || NavParser.EXIT_NO.containsMatchIn(r.raw)
            NavStep.Action.RAMP -> up || NavParser.upTarget(r.raw) != null || r.raw.contains("交流道") || r.raw.contains("匝道")
            NavStep.Action.FORK -> up || left || NavParser.upTarget(r.raw) != null
            NavStep.Action.AFTER -> true
            else -> false
        }
        return if (ok) r else null
    }

    /** sense：GPS 判斷目前在上面還是平面 */
    fun next(s: NavStep?, sense: RoadSense.On?) {
        val p = now
        if (s == null) { left = false; after = 0; name = ""; high = null }
        else {
            val said = NavStep.CONTINUE.find(s.raw)?.groupValues?.get(1)?.trim().orEmpty()
            if (p != null && s.raw != p.raw) {
                val done = close <= 500             // 開到了才換下一步；還很遠就換掉的是重新規劃
                val was = real(p, sense)
                when {
                    s.raw.contains("重新規劃") -> { left = false; after = 0; high = null }
                    !done -> {}
                    left -> if (++after > 2) { left = false; after = 0; high = false }
                    was.action == NavStep.Action.EXIT && !was.guess -> { left = true; after = 1; high = false; name = "" }
                    was.action == NavStep.Action.RAMP && NavParser.upTarget(p.raw) != null -> { high = true; name = NavParser.upName(p.raw) }
                    plain(p) -> { high = false; name = "" }
                }
            }
            if (said.isNotEmpty()) { high = NavParser.upTarget(said) != null; name = said.split(' ')[0] }
            if (NavParser.EXIT_NO.containsMatchIn(s.raw)) high = true
            if (said.isNotEmpty() || NavParser.upTarget(s.raw) != null || NavParser.EXIT_NO.containsMatchIn(s.raw)) { left = false; after = 0 }
        }
        if (s?.raw != p?.raw) close = 9999
        s?.meters?.let { close = it }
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
        if (!s.important || (s.action == NavStep.Action.AFTER && d > 300)) return null
        val t = STAGES.firstOrNull { d <= it } ?: return null
        if (t in said) return null
        said.addAll(STAGES.filter { it >= t })
        val what = s.instruction.replace("往 ", "往").replace(" ", "，") + if (s.spokenPlace.isEmpty()) "" else "，${s.spokenPlace}"
        return when (t) {
            300 -> what
            else -> "前方 ${if (d >= 1000) "%.1f".format(java.util.Locale.US, d / 1000.0).removeSuffix(".0") + " 公里" else "$d 公尺"}，$what"
        }
    }

    private companion object { val STAGES = listOf(300, 800, 2000) }
}
