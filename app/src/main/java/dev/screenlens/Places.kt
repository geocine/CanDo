package dev.screenlens

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Somewhere the reader was. [lat] and [lon] are what the phone measured, never shifted. */
data class Place(val id: Long, val at: Long, val till: Long, val lat: Double, val lon: Double, val acc: Float, val kind: Int, val zh: String, val en: String, val name: String, val tries: Int = 0, val asked: Long = 0) {
    companion object { const val PIN = 0; const val STOP = 1; const val GAP = 2 }
}

data class Address(val zh: String, val en: String, val name: String)

/** Pure, so it can be tested. */
object PlaceLogic {
    fun metres(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = PI / 180; val h = sin((bLat - aLat) * r / 2).pow(2) + cos(aLat * r) * cos(bLat * r) * sin((bLon - aLon) * r / 2).pow(2)
        return 2 * 6_371_000 * asin(sqrt(h))
    }

    /** Maps of mainland China are drawn some hundred metres off by law (GCJ-02). Only for asking such a map; never saved. */
    fun shifted(lat: Double, lon: Double): Pair<Double, Double> {
        val x = lon - 105; val y = lat - 35; val q = sqrt(abs(x)); val waves = (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        val dLat = -100 + 2 * x + 3 * y + .2 * y * y + .1 * x * y + .2 * q + waves + (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3 + (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3
        val dLon = 300 + x + 2 * y + .1 * x * x + .1 * x * y + .1 * q + waves + (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3 + (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
        val a = 6378245.0; val e = 0.00669342162296594323; val r = lat * PI / 180; val m = 1 - e * sin(r).pow(2)
        return lat + dLat * 180 / (a * (1 - e) / (m * sqrt(m)) * PI) to lon + dLon * 180 / (a / sqrt(m) * cos(r) * PI)
    }

    private val post = Regex("\\s*(?:邮政编码|郵政編碼)\\s*[:：]?\\s*\\d*")
    private val plus = Regex("(?<![A-Z0-9])[23456789CFGHJMPQRVWX]{4,8}\\+[23456789CFGHJMPQRVWX]{2,3}(?![A-Z0-9])") // a code of Google's that no Chinese map knows
    private val number = Regex("([0-9A-Za-z]+(?:-[0-9A-Za-z]+)*)[号號](?!线|線|楼|樓|门|門|出口|院|航站)") // a house, not metro line 1 or building 3
    private val inside = Regex("^[0-9A-Za-z一二三四五六七八九十]+(?:号楼|號樓|栋|棟|幢|座|楼|樓|单元|層|层|室)+")

    /** Google adds whatever is in the building after the house number. A map finds it better without. */
    private fun short(s: String) = number.find(s)?.let { m -> val end = m.range.last + 1; s.take(end) + inside.find(s.substring(end))?.value.orEmpty() } ?: s

    /** The English for the same house, or nothing: another street under the Chinese would mislead. */
    fun english(zh: String, lines: List<String>): String {
        val plain = lines.filter { !TextLogic.hasHan(it) }
        val house = number.find(zh)?.groupValues?.get(1) ?: return plain.firstOrNull().orEmpty()
        return plain.firstOrNull { Regex("(?<![0-9A-Za-z-])" + Regex.escape(house) + "(?![0-9A-Za-z-])").containsMatchIn(it) }.orEmpty()
    }

    /** What a Chinese map can search for: no country, no postcode. */
    fun clean(line: String) = plus.replace(post.replace(line, ""), "").trim().removePrefix("中国").trim(' ', ',', '，').let(::short)

    /** [lines]: whole addresses, best first. [names]: what the map calls each. A house number beats the name of a square nearby. */
    fun pick(lines: List<String>, names: List<String>): Pair<String, String> {
        val all = lines.map(::clean).filter { it.isNotEmpty() }
        val zh = all.firstOrNull { number.containsMatchIn(it) } ?: all.firstOrNull() ?: return "" to ""
        val name = names.firstOrNull { it.length in 3..24 && TextLogic.hasHan(it) && it !in zh && !number.containsMatchIn(it) }.orEmpty()
        return zh to name
    }

    /** Amap takes positions as measured and shifts them itself: dev=1, coordinate=wgs84. */
    fun amap(lat: Double, lon: Double, name: String) = "androidamap://viewMap?sourceApplication=CanDo&poiname=${code(name)}&lat=${six(lat)}&lon=${six(lon)}&dev=1"
    fun amapSearch(words: String) = "androidamap://poi?sourceApplication=CanDo&keywords=${code(words.replace('|', ' '))}&dev=0"
    fun link(lat: Double, lon: Double, name: String) = "https://uri.amap.com/marker?position=${six(lon)},${six(lat)}&name=${code(name)}&src=CanDo&coordinate=wgs84&callnative=1"
    private fun six(v: Double) = "%.6f".format(Locale.ROOT, v)
    private fun code(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Does the question need to know where things were? */
    fun aboutPlaces(q: String) = Regex("(?i)\\b(where|places?|address(?:es)?|locations?|near|nearby|visit(?:ed)?|went|been to|stop(?:ped)? at|districts?|streets?|route|itinerary)\\b").containsMatchIn(q)
}

/**
 * Turns single positions into stops. A stop is eight minutes within [NEAR] metres.
 * One position far off is often a mistake of the phone, so it takes two to leave.
 */
class Walk {
    var lat = 0.0; private set
    var lon = 0.0; private set
    var since = 0L; private set
    var last = 0L; private set
    private var n = 0
    private var away: Triple<Long, Double, Double>? = null
    val known get() = n > 0
    /** The newest position was not here, but one may be a mistake. */
    val doubtful get() = away != null
    val staying get() = n > 0 && last - since >= STAY

    /** Goes on with a stop saved earlier. */
    fun resume(lat: Double, lon: Double, since: Long, last: Long) { this.lat = lat; this.lon = lon; this.since = since; this.last = last; n = 5; away = null }

    /** False when this position begins a new place. */
    fun fix(t: Long, la: Double, lo: Double, acc: Float): Boolean {
        if (acc > WORST) return true
        if (n == 0) { start(t, la, lo); return true }
        if (t - last > LOST) { start(t, la, lo); return false } // nobody knows where they were meanwhile
        if (PlaceLogic.metres(lat, lon, la, lo) <= maxOf(NEAR, acc.toDouble())) {
            if (n < 5) { lat = (lat * n + la) / (n + 1); lon = (lon * n + lo) / (n + 1); n++ }
            last = maxOf(last, t); away = null
            return true
        }
        val a = away
        if (a == null) { away = Triple(t, la, lo); return true }
        if (PlaceLogic.metres(a.second, a.third, la, lo) <= maxOf(NEAR, acc.toDouble())) { start(a.first, a.second, a.third); n = 2; last = t; lat = (la + a.second) / 2; lon = (lo + a.third) / 2 }
        else start(t, la, lo)
        return false
    }

    /** The phone had not moved until [t]. */
    fun still(t: Long) { if (n > 0 && away == null) last = maxOf(last, t) }
    private fun start(t: Long, la: Double, lo: Double) { lat = la; lon = lo; since = t; last = t; n = 1; away = null }

    companion object { const val NEAR = 120.0; const val WORST = 200f; const val STAY = 8 * 60_000L; const val LOST = 3 * 3_600_000L }
}

/** The places of the trip, in the same file as its notes. On this phone only. */
class Places(private val ctx: Context, private val db: () -> SQLiteDatabase) {
    private val desk = Executors.newSingleThreadExecutor() // finds positions
    private val post = Executors.newSingleThreadExecutor() // asks for addresses, which can be slow, so no position waits for one
    private var missed = 0L
    /** Goes up when all is deleted: what began before is not saved after. */
    @Volatile var round = 0; private set
    /** Goes up when anything is deleted, so an answer that used it is not sent on. */
    @Volatile var edits = 0; private set

    val allowed get() = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val switchedOn get() = ctx.getSystemService(LocationManager::class.java).isLocationEnabled

    // ---- where are we ----------------------------------------------------------------------------

    @Volatile private var recent: Location? = null
    private fun age(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000

    /** Wi-Fi and cell towers first, as they cost little; the satellites only when that is not good enough. Blocking. */
    fun find(young: Long = 0, sure: Boolean = false): Location? {
        recent?.takeIf { age(it) < young && it.accuracy <= Walk.WORST }?.let { return it }
        if (!allowed || !switchedOn) return null
        val m = ctx.getSystemService(LocationManager::class.java); val have = m.getProviders(true)
        val easy = listOfNotNull(if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null, LocationManager.NETWORK_PROVIDER).firstOrNull { it in have }
        val sky = LocationManager.GPS_PROVIDER.takeIf { it in have }
        val best = if (sure) ask(m, listOfNotNull(easy, sky), 20, 25f)
        else (easy?.let { ask(m, listOf(it), 10, GOOD) }).let { a -> if (a != null && a.accuracy <= GOOD || sky == null) a else listOfNotNull(a, ask(m, listOf(sky), 30, GOOD)).minByOrNull { it.accuracy } }
        if (best != null) recent = best
        return best
    }

    @Suppress("MissingPermission") // checked in find
    private fun ask(m: LocationManager, from: List<String>, seconds: Long, enough: Float): Location? {
        if (from.isEmpty()) return null
        val got = java.util.concurrent.ConcurrentLinkedQueue<Location>(); val done = CountDownLatch(1); val stop = CancellationSignal(); val left = java.util.concurrent.atomic.AtomicInteger(from.size)
        val direct = java.util.concurrent.Executor { it.run() }
        for (p in from) try {
            val take = java.util.function.Consumer<Location?> { l -> val fresh = l != null && age(l) < 60_000; if (fresh) got += l!!; if (fresh && l!!.accuracy <= enough || left.decrementAndGet() == 0) done.countDown() }
            if (Build.VERSION.SDK_INT >= 31) m.getCurrentLocation(p, LocationRequest.Builder(0).setQuality(if (from.size > 1 || p == LocationManager.GPS_PROVIDER) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY).setDurationMillis(seconds * 1000).build(), stop, direct, take)
            else m.getCurrentLocation(p, stop, direct, take)
        } catch (_: Exception) { if (left.decrementAndGet() == 0) done.countDown() }
        runCatching { done.await(seconds, TimeUnit.SECONDS) }
        stop.cancel()
        return got.minByOrNull { it.accuracy }
    }

    // ---- what is saved ---------------------------------------------------------------------------

    private fun rows(where: String, vararg a: String): List<Place> = db().rawQuery("SELECT id, at, till, lat, lon, acc, kind, zh, en, name, tries, asked FROM place $where", a).use { c ->
        buildList { while (c.moveToNext()) add(Place(c.getLong(0), c.getLong(1), c.getLong(2), c.getDouble(3), c.getDouble(4), c.getFloat(5), c.getInt(6), c.getString(7), c.getString(8), c.getString(9), c.getInt(10), c.getLong(11))) }
    }
    fun all(most: Int = 400) = rows("ORDER BY at DESC, id DESC LIMIT $most")
    fun get(id: Long) = rows("WHERE id=?", "$id").firstOrNull()
    fun lastStop() = rows("WHERE kind=${Place.STOP} ORDER BY till DESC LIMIT 1").firstOrNull()
    fun count() = db().rawQuery("SELECT COUNT(*) FROM place WHERE kind<>${Place.GAP}", null).use { it.moveToFirst(); it.getInt(0) }

    /** 0 when everything was deleted since [was]. */
    @Synchronized fun add(kind: Int, at: Long, till: Long, lat: Double, lon: Double, acc: Float, was: Int = round): Long {
        if (was != round) return 0
        val id = db().insert("place", null, ContentValues().apply { put("kind", kind); put("at", at); put("till", till); put("lat", lat); put("lon", lon); put("acc", acc) })
        db().execSQL("DELETE FROM place WHERE id NOT IN (SELECT id FROM place ORDER BY id DESC LIMIT 5000)")
        return id
    }
    /** False when it was deleted meanwhile. */
    @Synchronized fun stretch(id: Long, till: Long) = db().update("place", ContentValues().apply { put("till", till) }, "id=?", arrayOf("$id")) > 0
    @Synchronized fun delete(id: Long) { edits++; db().delete("place", "id=?", arrayOf("$id")); db().execSQL("UPDATE seen SET place=0 WHERE place=$id") }
    @Synchronized fun clear() { round++; edits++; if (Lens.store.tracked != 0L) Lens.store.tracked = System.currentTimeMillis(); db().delete("place", null, null); db().execSQL("UPDATE seen SET place=0") }

    /** Notes where the trip note [seen] was made. Later, as finding the place takes a while. */
    fun pin(seen: Long) {
        if (!Lens.store.pins || !allowed || !Front.showing) return // a recording put into English at home was not made there
        val was = round; val at = System.currentTimeMillis()
        desk.execute { runCatching {
            if (!Lens.store.pins || System.currentTimeMillis() - at > 2 * 60_000 || SystemClock.elapsedRealtime() < missed) return@runCatching // by now they may be elsewhere; or indoors, where asking for every note only costs battery
            val l = find(young = 2 * 60_000)
            if (l == null || l.accuracy > Walk.WORST) { missed = SystemClock.elapsedRealtime() + 3 * 60_000; return@runCatching }
            val now = System.currentTimeMillis()
            val id = synchronized(this) {
                if (was != round || !Lens.store.pins || db().rawQuery("SELECT 1 FROM seen WHERE id=?", arrayOf("$seen")).use { !it.moveToFirst() }) return@runCatching // deleted or switched off meanwhile
                // Still at the last place, or a new one. Coming back hours later is not having stayed.
                val last = rows("WHERE kind<>${Place.GAP} ORDER BY till DESC LIMIT 1").firstOrNull()?.takeIf {
                    val away = PlaceLogic.metres(it.lat, it.lon, l.latitude, l.longitude)
                    if (it.kind == Place.STOP) away <= Walk.NEAR && now - it.till < 3_600_000 else away <= 60 && now - it.till < 30 * 60_000
                }
                (last?.id?.also { if (last.kind == Place.PIN) stretch(it, now) } ?: add(Place.PIN, now, now, l.latitude, l.longitude, l.accuracy))
                    .also { db().execSQL("UPDATE seen SET place=$it WHERE id=$seen") }
            }
            nameAll { PlaceService.changed?.invoke() }
        } }
    }

    // ---- addresses -------------------------------------------------------------------------------

    /** Looks up what is missing, a few at a time. [done] runs on the main thread when something was found. */
    fun nameAll(done: () -> Unit = {}) {
        if (!Lens.store.placeNames) return
        post.execute { runCatching {
            val now = System.currentTimeMillis(); var found = 0
            for (p in rows("WHERE zh='' AND kind<>${Place.GAP} ORDER BY at DESC LIMIT 40").filter { now - it.asked > min(6 * 3_600_000L, 60_000L shl min(it.tries, 9)) }.take(12)) {
                if (!Lens.store.placeNames) break
                if (name(p.id) { Lens.store.placeNames }) { found++; Lens.main.post(done) } else if (found == 0) break // no way out now; do not try the rest
            }
        } }
    }

    fun told(id: Long, a: Address) { db().update("place", ContentValues().apply { put("zh", a.zh); put("en", a.en); put("name", a.name) }, "id=?", arrayOf("$id")) }

    /** [still] is asked again before every request, as the reader can change their mind. Blocking. */
    fun name(id: Long, still: () -> Boolean = { true }): Boolean {
        val p = get(id) ?: return false
        if (p.zh.isNotEmpty()) return true
        val a = runCatching { address(p.lat, p.lon) { still() && get(id) != null } }.getOrNull()
        db().update("place", ContentValues().apply {
            put("tries", p.tries + 1); put("asked", System.currentTimeMillis())
            if (a != null) { put("zh", a.zh); put("en", a.en); put("name", a.name) }
        }, "id=?", arrayOf("$id"))
        return a != null
    }

    /** The address in Chinese and English, from Google through Android, or null when it has none. Throws without internet. Blocking. */
    fun address(lat: Double, lon: Double, still: () -> Boolean = { true }): Address? {
        if (!Geocoder.isPresent()) return null
        @Suppress("DEPRECATION") fun ask(l: Locale, la: Double, lo: Double) = if (!still()) emptyList() else Geocoder(ctx, l).getFromLocation(la, lo, 3).orEmpty()
        var at = lat to lon
        var zh = ask(Locale.SIMPLIFIED_CHINESE, lat, lon)
        // Unshifted, it answers with a street some 500 m away. Hong Kong, Macau and other countries are not shifted.
        if (zh.firstOrNull()?.countryCode == "CN") { at = PlaceLogic.shifted(lat, lon); zh = ask(Locale.SIMPLIFIED_CHINESE, at.first, at.second) }
        val (line, name) = PlaceLogic.pick(zh.mapNotNull { it.getAddressLine(0) }, zh.mapNotNull { it.featureName })
        if (line.isEmpty()) return null
        // Asked for where Google puts that very house, not for where the phone is.
        val house = zh.firstOrNull { it.getAddressLine(0)?.let(PlaceLogic::clean) == line && it.hasLatitude() }?.let { it.latitude to it.longitude } ?: at
        val en = runCatching { PlaceLogic.english(line, ask(Locale.ENGLISH, house.first, house.second).mapNotNull { it.getAddressLine(0) }) }.getOrNull().orEmpty()
        return Address(line, en, name)
    }

    companion object {
        private const val GOOD = 80f

        fun copy(a: Activity, s: String, what: String = "Copied. Paste it into Amap or any other app.") {
            a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("place", s))
            Toast.makeText(a, what, Toast.LENGTH_SHORT).show()
        }

        /** The exact spot in Amap, or on its web page when the app is not there. */
        fun open(a: Activity, lat: Double, lon: Double, name: String) {
            if (!start(a, PlaceLogic.amap(lat, lon, name), true) && !start(a, PlaceLogic.link(lat, lon, name), false)) copy(a, PlaceLogic.link(lat, lon, name), "Amap is not installed. The map link is copied.")
        }

        /** Looks for Chinese words in Amap. Copies them too, for when another map is wanted. */
        fun search(a: Activity, words: String) {
            val s = words.replace(Regex("\\s+"), " ").trim()
            if (!start(a, PlaceLogic.amapSearch(s), true)) copy(a, s, "Amap is not installed. The Chinese is copied, so you can paste it into another map.")
        }

        private fun start(a: Activity, uri: String, app: Boolean) = runCatching {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_DEFAULT).apply { if (app) setPackage("com.autonavi.minimap") })
        }.isSuccess
    }
}
