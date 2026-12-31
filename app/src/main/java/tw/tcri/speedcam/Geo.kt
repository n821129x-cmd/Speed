package tw.tcri.speedcam

import kotlin.math.*

object Geo {
    private const val R = 6371000.0

    /** 兩點間距離（公尺） */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(a)))
    }

    /** 由點1指向點2的方位角（0~360，正北為0） */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** 兩方位角的最小夾角（0~180） */
    fun angleDiff(a: Double, b: Double): Double {
        var d = abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }
}

/**
 * 行進方向。部分手機的 GPS 會回報錯誤或固定為 0 的方位，
 * 因此以實際移動軌跡核對，兩者差太多就採用軌跡。
 */
class HeadingFilter {
    private var lat = 0.0
    private var lon = 0.0
    private var at = 0L
    private var course: Double? = null

    fun update(timeMs: Long, la: Double, lo: Double, kmh: Double, gps: Double?): Double? {
        if (at == 0L || timeMs - at > 10_000) { lat = la; lon = lo; at = timeMs; course = null }
        else if (Geo.distance(lat, lon, la, lo) >= 12) {
            course = Geo.bearing(lat, lon, la, lo)
            lat = la; lon = lo; at = timeMs
        }
        if (kmh <= 4) return null
        val c = course
        if (kmh <= 12) return c          // 塞車慢慢走：GPS 方位不可靠，只信實際移動的軌跡
        return if (gps != null && (c == null || Geo.angleDiff(gps, c) <= 45)) gps else c
    }
}
