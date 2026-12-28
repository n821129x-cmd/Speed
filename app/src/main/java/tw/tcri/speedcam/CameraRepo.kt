package tw.tcri.speedcam

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import kotlin.concurrent.thread
import kotlin.math.floor

enum class Kind(val label: String) {
    FIXED("固定測速"), SECTION("區間測速"), BAY("避車彎")
}

/** UP 高架路段、EXPRESS 國道／快速道路主線、GROUND 一般平面道路 */
enum class Road { UP, EXPRESS, GROUND }

data class Cam(
    val id: String,
    val kind: Kind,
    val name: String,
    val lat: Double,
    val lon: Double,
    val limit: Int?,
    val bearing: Float?,          // 車輛行進方位角；null = 雙向或方向不明，不過濾
    val tolerance: Double = 65.0,
    val endLat: Double? = null,   // 以下三欄只有區間測速才有
    val endLon: Double? = null,
    val lengthM: Int? = null,
    val road: Road = Road.GROUND,
    val stacked: Boolean = false  // 同一位置上下（或緊鄰）另有高架／平面道路，GPS 分不出來
)

/**
 * 測速點資料庫。
 * 以 0.01 度（約 1.1 km）為單位建立網格索引，查詢時只掃描周圍 3x3 格。
 */
object CameraRepo {

    /** 專案內的最新資料；由 GitHub Actions 從警政署開放資料產生 */
    const val DEFAULT_URL =
        "https://raw.githubusercontent.com/n821129x-cmd/Speed/main/app/src/main/assets/cameras.csv"

    private val grid = HashMap<Long, MutableList<Cam>>()
    var count: Int = 0; private set
    var counts: Map<Kind, Int> = emptyMap(); private set
    var sourceNote: String = "未載入"; private set

    private const val CELL = 0.01
    private const val ASSET = "cameras.csv"
    private const val FILE_NAME = "cameras_v2.csv"
    private const val PREF_VER = "data_ver"
    private const val PREF_CHECK = "data_checked"
    private const val CHECK_EVERY_MS = 24 * 3600_000L
    @Volatile private var checking = false

    private fun key(lat: Double, lon: Double): Long {
        val a = floor(lat / CELL).toLong() + 100000L
        val b = floor(lon / CELL).toLong() + 100000L
        return a * 1000000L + b
    }

    private fun appVersion(ctx: Context): Long =
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))

    @Synchronized
    fun load(ctx: Context) {
        val local = File(ctx.filesDir, FILE_NAME)
        val sp = ctx.getSharedPreferences("speedcam", Context.MODE_PRIVATE)
        // 裝了新版 App 後，內建資料比舊的下載檔新，捨棄下載檔
        if (local.exists() && sp.getLong(PREF_VER, 0) != appVersion(ctx)) local.delete()
        if (local.exists()) {
            sourceNote = "更新於 " + day(local.lastModified())
            if (ingest(decode(local.readBytes())) > 0) return
            local.delete()
        }
        sourceNote = "內建"
        ingest(decode(ctx.assets.open(ASSET).use { it.readBytes() }))
    }

    private fun day(ms: Long) = java.text.SimpleDateFormat("M/d", java.util.Locale.US).format(java.util.Date(ms))

    /**
     * 自動更新：開啟 App 或開始偵測時呼叫，每天最多檢查一次，失敗就下次再試。
     * 偵測中只先存檔，下次啟動才換用，避免行車途中資料變動。
     */
    fun autoUpdate(ctx: Context, onDone: () -> Unit = {}) {
        val app = ctx.applicationContext
        val sp = app.getSharedPreferences("speedcam", Context.MODE_PRIVATE)
        val since = System.currentTimeMillis() - sp.getLong(PREF_CHECK, 0)
        if (checking || since in 0 until CHECK_EVERY_MS) return
        checking = true
        thread {
            val ok = try { update(app, Prefs.url(app), guard = true, apply = { !DriveBus.running }); true }
            catch (e: Exception) { false }
            checking = false
            if (ok) Handler(Looper.getMainLooper()).post(onDone)
        }
    }

    /**
     * 從網路下載 CSV，解析成功才覆蓋本機檔。請在背景執行緒呼叫。
     * guard：筆數比現有資料少太多時視為異常，不採用。
     */
    fun update(ctx: Context, urlStr: String, guard: Boolean = false, apply: () -> Boolean = { true }): Int {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "SpeedCam/2.0")
        }
        val text = try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("伺服器回應 ${conn.responseCode}")
            decode(conn.inputStream.use { it.readBytes() })
        } finally {
            conn.disconnect()
        }
        val n = parse(text).size
        if (n == 0) throw IllegalStateException("解析後 0 筆，請確認欄位名稱")
        if (guard && n < count * 0.7) throw IllegalStateException("只有 $n 筆，疑似不完整")
        synchronized(this) {
            File(ctx.filesDir, FILE_NAME).writeBytes(text.toByteArray(Charsets.UTF_8))
            ctx.getSharedPreferences("speedcam", Context.MODE_PRIVATE)
                .edit().putLong(PREF_VER, appVersion(ctx)).putLong(PREF_CHECK, System.currentTimeMillis()).apply()
            if (apply()) {
                sourceNote = "更新於 " + day(System.currentTimeMillis())
                ingest(text)
            }
        }
        return n
    }

    @Synchronized
    fun ingest(text: String): Int {
        val list = parse(text)
        grid.clear()
        for (c in list) grid.getOrPut(key(c.lat, c.lon)) { mutableListOf() }.add(c)
        count = list.size
        counts = list.groupingBy { it.kind }.eachCount()
        return count
    }

    /** 取出目前位置周圍 3x3 格內的測速點 */
    @Synchronized
    fun near(lat: Double, lon: Double): List<Cam> {
        val out = ArrayList<Cam>()
        for (dy in -1..1) for (dx in -1..1) {
            grid[key(lat + dy * CELL, lon + dx * CELL)]?.let { out.addAll(it) }
        }
        return out
    }

    // ---------- CSV ----------

    /** 政府開放資料常見 Big5(MS950) 編碼，UTF-8 解不開就換 */
    private fun decode(bytes: ByteArray): String {
        var s = String(bytes, Charsets.UTF_8)
        if (s.contains('\uFFFD')) {
            s = try { String(bytes, Charset.forName("MS950")) } catch (e: Exception) { s }
        }
        return s.removePrefix("\uFEFF")
    }

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var q = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && q && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                ch == '"' -> q = !q
                ch == ',' && !q -> { out.add(sb.toString().trim()); sb.setLength(0) }
                else -> sb.append(ch)
            }
            i++
        }
        out.add(sb.toString().trim())
        return out
    }

    private fun idxOf(header: List<String>, vararg keys: String): Int {
        for (k in keys) {
            val i = header.indexOfFirst { it.contains(k, ignoreCase = true) }
            if (i >= 0) return i
        }
        return -1
    }

    private val DIRS = listOf(
        "東北" to 45f, "東南" to 135f, "西南" to 225f, "西北" to 315f,
        "北" to 0f, "東" to 90f, "南" to 180f, "西" to 270f
    )

    /** 「南往北」「北向南」「往東」「180」都吃得下；雙向或往某地回 null（不做方向過濾） */
    internal fun parseBearing(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        raw.trim().toFloatOrNull()?.let { return ((it % 360f) + 360f) % 360f }
        if (raw.contains("雙向")) return null
        val t = raw.trim()
        val last = Regex("^(?:東北|東南|西南|西北|東|西|南|北)?[往向]?(東北|東南|西南|西北|東|西|南|北)(?:向|方向|車道)*$")
            .find(t)?.groupValues?.get(1) ?: return null
        return DIRS.first { it.first == last }.second
    }

    fun parse(text: String): List<Cam> {
        val lines = text.split('\n').map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        if (lines.size < 2) return emptyList()
        val header = splitCsv(lines[0])

        val iLat = idxOf(header, "緯度", "lat")
        val iLon = idxOf(header, "經度", "lon", "lng")
        if (iLat < 0 || iLon < 0) return emptyList()
        val iName = idxOf(header, "設置地點", "設置位置", "地點", "位置", "name", "location")
        val iLimit = idxOf(header, "速限", "limit", "speed")
        val iDir = idxOf(header, "行進方位", "拍攝方向", "取締方向", "方向", "bearing", "direction")
        val iId = idxOf(header, "設備編號", "編號", "id")
        val iKind = header.indexOf("類型")
        val iTol = header.indexOf("方向容差")
        val iELat = header.indexOf("終點緯度")
        val iELon = header.indexOf("終點經度")
        val iLen = header.indexOf("區間長度")
        val iRoad = header.indexOf("道路")
        val iStack = header.indexOf("高架並行")

        val out = ArrayList<Cam>(lines.size)
        for (n in 1 until lines.size) {
            val c = splitCsv(lines[n])
            if (c.size <= maxOf(iLat, iLon)) continue
            val lat = c[iLat].toDoubleOrNull() ?: continue
            val lon = c[iLon].toDoubleOrNull() ?: continue
            if (lat < 21.0 || lat > 26.5 || lon < 118.0 || lon > 123.0) continue  // 台澎金馬範圍
            fun g(i: Int) = if (i >= 0 && i < c.size) c[i].takeIf { it.isNotBlank() } else null
            out.add(
                Cam(
                    id = g(iId) ?: "$n",
                    kind = g(iKind)?.let { k -> Kind.values().firstOrNull { it.name == k } } ?: Kind.FIXED,
                    name = g(iName) ?: "測速照相",
                    lat = lat,
                    lon = lon,
                    limit = g(iLimit)?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() },
                    bearing = parseBearing(g(iDir)),
                    tolerance = g(iTol)?.toDoubleOrNull() ?: 65.0,
                    endLat = g(iELat)?.toDoubleOrNull(),
                    endLon = g(iELon)?.toDoubleOrNull(),
                    lengthM = g(iLen)?.toIntOrNull(),
                    road = g(iRoad)?.let { k -> Road.values().firstOrNull { it.name == k } } ?: Road.GROUND,
                    stacked = g(iStack) == "1"
                )
            )
        }
        return out
    }
}
