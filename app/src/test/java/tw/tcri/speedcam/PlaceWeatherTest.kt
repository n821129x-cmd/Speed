package tw.tcri.speedcam

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PlaceWeatherTest {
    @Test fun roughNames() {
        for ((a, b) in listOf(
            "國道一號南向306.1公里" to "國道一號 306K", "國道3號 345.4K 避車彎（往北）" to "國道3號 345K",
            "國道五號北向21.1公里(雪山隧道科技執法)" to "國道五號 21K", "宜蘭縣台2線131k+121m外澳段南下" to "台2線 131K",
            "臺東縣臺11線84.13K（長光段）" to "台11線 84K", "桃園市高鐵南路八段與民有路一段口" to "高鐵南路八段",
            "高雄市路竹區復興路327巷口" to "復興路", "桃園市介壽路二段陸軍218營站前" to "介壽路二段",
            "臺北市建國高架道和平東路上方" to "建國高架道", "桃園市春日路與民光東路口" to "春日路"
        )) assertEquals(b, PlaceName.rough(a))
        val all = CameraRepo.parse(File("src/main/assets/cameras.csv").readText().removePrefix("\uFEFF")).map { it.name to PlaceName.rough(it.name) }
        println("簡寫過長：" + all.filter { it.second.length > 11 })
        assertTrue(all.none { it.second.isBlank() || it.second.length > 16 })
    }

    private fun json(code: Int, p: List<Int>) = """{"latitude":24.9,"current_units":{"temperature_2m":"°C","weather_code":"wmo code"},"current":{"time":1000000,"interval":900,"temperature_2m":23.6,"weather_code":$code},"hourly_units":{"time":"unixtime"},"hourly":{"time":[998800,1002400,1006000,1009600],"precipitation_probability":[${p.joinToString(",")}]}}"""

    @Test fun weatherLines() {
        fun l(c: Int, vararg p: Int) = WeatherText.line(WeatherText.parse(json(c, p.toList()), 1000000)!!)
        assertEquals("多雲 24°・降雨 30%", l(2, 90, 30, 80, 90))
        assertEquals("1 小時內可能下雨・24°", l(3, 0, 75, 0, 0))
        assertEquals("雷雨 24°・降雨 95%", l(95, 0, 95, 0, 0))
        assertNull(WeatherText.parse("{\"error\":true}", 0))
    }
}
