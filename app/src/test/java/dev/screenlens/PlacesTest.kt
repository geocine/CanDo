package dev.screenlens

import org.junit.Assert.*
import org.junit.Test

class PlacesTest {
    private fun pick(vararg l: Pair<String, String>) = PlaceLogic.pick(l.map { it.first }, l.map { it.second })

    // What Google really answered on 25 December 2026.
    @Test fun addressesCanBePasted() {
        assertEquals("上海市黄浦区外滩南京东路30号" to "和平饭店", pick("中国上海市黄浦区大世界和平饭店 邮政编码: 200002" to "和平饭店", "中国上海市黄浦区外滩南京东路30号 邮政编码: 200002" to "30"))
        assertEquals("北京市东城区东长安街35号" to "北京贵宾楼饭店", pick("中国北京市东城区双井北京贵宾楼饭店 邮政编码: 100006" to "北京贵宾楼饭店", "中国北京市东城区东长安街35号 邮政编码: 100006" to "35"))
        assertEquals("陕西省西安市碑林区南大街110号" to "", pick("中国陕西省西安市碑林区南大街110号 邮政编码: 710007" to "110"))
        assertEquals("深圳市福田区中心城中海华庭" to "", pick("中国深圳市福田区中心城中海华庭 邮政编码: 518046" to "中海华庭"))
        assertEquals("广东省深圳市福田区中心城福华三路" to "", pick("中国广东省深圳市福田区中心城福华三路G3J5+7XW 邮政编码: 518017" to "G3J5+7XW"))
        assertEquals("香港九龍尖沙咀梳士巴利道22號" to "", pick("香港九龍尖沙咀梳士巴利道22號" to "22"))
        assertEquals("" to "", pick())
        assertEquals("陕西省西安市雁塔区大雁塔南路1号" to "观音殿", pick("中国陕西省西安市雁塔区大雁塔南路1号西安市客货运输服务处大雁塔客运站 邮政编码: 710064" to "观音殿"))
        assertEquals("上海市静安区南京西路1601号3号楼" to "", pick("中国上海市静安区南京西路1601号3号楼某某公司" to "1601"))
        assertEquals("上海市黄浦区地铁1号线人民广场站", pick("中国上海市黄浦区地铁1号线人民广场站" to "人民广场站").first)
    }

    @Test fun englishIsForTheSameHouse() {
        assertEquals("", PlaceLogic.english("西安市雁塔区大雁塔南路1号", listOf("6-1 Fu Rong Dong Lu, Yan Ta Qu, Xi An Shi, China, 710064")))
        assertEquals("1 Dayanta S Rd, Xi An Shi", PlaceLogic.english("西安市雁塔区大雁塔南路1号", listOf("6-1 Fu Rong Dong Lu", "1 Dayanta S Rd, Xi An Shi")))
        assertEquals("People's Square", PlaceLogic.english("黄浦区人民广场", listOf("人民广场", "People's Square")))
    }

    @Test fun shiftsLikeChineseMaps() { // the landmarks as measured, and where Google knows them
        for ((a, b) in listOf((39.9075768 to 116.4010483) to (39.9089967 to 116.4073088), (34.2601987 to 108.9415258) to (34.258653 to 108.946228), (31.2411331 to 121.4846079) to (31.2391542 to 121.4890871))) {
            val s = PlaceLogic.shifted(a.first, a.second)
            assertTrue(PlaceLogic.metres(s.first, s.second, b.first, b.second) < 15); assertTrue(PlaceLogic.metres(a.first, a.second, b.first, b.second) > 400)
        }
    }

    @Test fun linksCarryThePositionAsMeasured() {
        assertEquals("androidamap://viewMap?sourceApplication=CanDo&poiname=%E5%92%8C%E5%B9%B3%20A%26B&lat=31.241133&lon=121.484608&dev=1", PlaceLogic.amap(31.2411331, 121.4846079, "和平 A&B"))
        assertTrue(PlaceLogic.link(31.2411331, 121.4846079, "x").contains("position=121.484608,31.241133&")); assertTrue("coordinate=wgs84" in PlaceLogic.link(1.0, 2.0, ""))
    }

    @Test fun knowsWhenPlacesMatter() {
        assertTrue(PlaceLogic.aboutPlaces("Where did we eat on Tuesday?")); assertTrue(PlaceLogic.aboutPlaces("which places did I visit")); for (q in listOf("How much was the hotpot?", "How much have we been charged?", "What time does it stop?", "Should I go around noon?")) assertFalse(q, PlaceLogic.aboutPlaces(q))
    }

    private val min = 60_000L; private val m = 1 / 111_195.0 // a metre north
    @Test fun findsStops() {
        val w = Walk(); val stops = mutableMapOf<Long, Long>()
        fun go(t: Int, north: Double, acc: Float = 20f) { w.fix(t * min, 31.0 + north * m, 121.0, acc); if (w.staying) stops[w.since] = w.last }
        for (t in 0..12 step 3) go(t, t * 250.0) // walking
        assertTrue(stops.isEmpty())
        for (t in 15..45 step 3) go(t, 4000.0 + t % 2 * 40) // lunch, with some wobble
        go(48, 4900.0) // one wild position
        go(51, 4010.0)
        for (t in 54..66 step 3) go(t, 4000.0 + (t - 51) * 80) // leaves
        for (t in 69..90 step 3) go(t, 9000.0)
        assertEquals(2, stops.size)
        val (lunch, shop) = stops.entries.sortedBy { it.key }
        assertEquals(15 * min, lunch.key); assertEquals(51 * min, lunch.value); assertEquals(69 * min, shop.key); assertEquals(90 * min, shop.value)
    }

    @Test fun ignoresUselessPositionsAndResumes() {
        val w = Walk(); w.resume(31.0, 121.0, 0, 10 * min)
        assertTrue(w.fix(20 * min, 31.5, 121.0, 3000f)); assertEquals(10 * min, w.last)
        assertTrue(w.fix(60 * min, 31.0, 121.0, 30f)); assertEquals(60 * min, w.last); assertEquals(0L, w.since)
        w.still(70 * min); assertEquals(70 * min, w.last)
        assertTrue(w.fix(80 * min, 31.1, 121.0, 30f)); assertTrue(w.doubtful); w.still(90 * min); assertEquals(70 * min, w.last)
        assertFalse(w.fix(83 * min, 31.1, 121.0, 30f)); assertFalse(w.staying); assertEquals(80 * min, w.since)
        assertFalse(w.fix(83 * min + Walk.LOST + 1, 31.1, 121.0, 30f)); assertFalse(w.staying) // hours without a word are not a stay
    }
}
