package tw.tcri.speedcam

/**
 * 判斷車子是不是停著沒動，用來自動結束、停掉 GPS。不依賴 Android，可單獨測試。
 * 時間一律用開機後的毫秒數。
 */
class IdleWatch {
    private var la = Double.NaN
    private var lo = Double.NaN
    private var movedAt = 0L
    private var lastFix = -1L
    private var fixSince = 0L

    /** 重新計時：啟動、切換暫停、接著車機時 */
    fun reset(now: Long) { movedAt = now; la = Double.NaN }

    /** 離開上次的位置才算有動；停車時 GPS 會小幅飄移，不能只看時速 */
    fun fix(now: Long, lat: Double, lon: Double, kmh: Double) {
        if (lastFix < 0 || now - lastFix > GAP_MS) fixSince = now
        lastFix = now
        val d = if (la.isNaN()) Double.MAX_VALUE else Geo.distance(la, lo, lat, lon)
        if ((d > 100 && kmh >= 5) || d > 300) { la = lat; lo = lon; movedAt = now }
    }

    fun expired(now: Long, paused: Boolean): Boolean {
        val idle = now - movedAt
        if (paused) return idle > PAUSED_MS
        if (idle > NO_FIX_MS) return true
        // 剛從地下室開出來、GPS 才恢復時先不結束，等訊號穩定兩分鐘
        return idle > PARKED_MS && lastFix >= 0 && now - lastFix < GAP_MS && now - fixSince > STEADY_MS
    }

    companion object {
        const val PARKED_MS = 15 * 60_000L
        const val PAUSED_MS = 10 * 60_000L
        /** 收不到 GPS 時分不出是地下停車場還是長隧道塞車，等久一點 */
        const val NO_FIX_MS = 45 * 60_000L
        private const val STEADY_MS = 2 * 60_000L
        private const val GAP_MS = 5000L
    }
}
