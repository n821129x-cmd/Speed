package tw.tcri.speedcam

import kotlin.math.roundToInt

/**
 * 測速點地點的簡寫，給車機小卡片用：瞄一眼知道大概在哪就好。
 *   國道一號南向306.1公里 -> 國道一號 306K；桃園市高鐵南路八段與民有路一段口 -> 高鐵南路八段
 */
object PlaceName {
    private val PAREN = Regex("[（(【][^）)】]*[）)】]?")
    private val HIGHWAY = Regex("國道\\s*[\\d一二三四五六七八九十]+\\s*(?:號\\s*甲?|甲)|[台臺]\\s*\\d+\\s*[甲乙丙丁戊己庚]?\\s*線?|(?:縣道|市道)?\\s*\\d+\\s*[甲乙丙丁]?\\s*(?:線|縣道|市道|鄉道)")
    private val KM = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:[Kk]|公里)(?:\\s*\\+\\s*(\\d+))?")
    private val AREA = Regex("^\\S{2}[縣市]")
    private val TOWN = Regex("^\\S{1,3}?[區鄉鎮市](?!\\S?[路街])")
    private val STREET = Regex("^(.{1,9}?(?:大道|高架道路|高架道|高架橋|快速道路|快速公路|公路|隧道|大橋|路|街|橋))(\\s*(?:東|西|南|北)?[一二三四五六七八九十\\d]+\\s*段)?")

    fun rough(name: String): String {
        val s = name.replace(PAREN, " ").trim()
        val hw = HIGHWAY.find(s)
        val km = KM.find(s)?.let { (it.groupValues[1].toDouble() + (it.groupValues[2].toDoubleOrNull() ?: 0.0) / 1000).roundToInt() }
        if (hw != null && (km != null || hw.value.contains("國道"))) {
            val road = hw.value.replace(" ", "").replace('臺', '台')
            return if (km == null) road else "$road ${km}K"
        }
        val local = s.replace(AREA, "").trim().let { t -> t.replace(TOWN, "").trim().ifEmpty { t } }
        STREET.find(local)?.let { return it.value.replace(" ", "") }
        if (hw != null) return hw.value.replace(" ", "").replace('臺', '台')
        return local.split('與', '、', '/', '-', '往', '，').first().trim().take(10).ifEmpty { name.take(10) }
    }
}
