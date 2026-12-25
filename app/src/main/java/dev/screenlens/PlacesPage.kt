package dev.screenlens

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Where the reader has been, day by day, with every address in Chinese and ready to paste. */
class PlacesActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private lateinit var controls: LinearLayout
    private lateinit var status: TextView
    private lateinit var days: LinearLayout
    private lateinit var wipe: View
    private var then: (() -> Unit)? = null // what was asked for before Android's question
    private var finding = false

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            val bin = icon(R.drawable.ic_delete, "Delete all places") { wipe() }; wipe = bin
            page.put(head("Places", bin))
            page.put(big("Where am I?", R.drawable.ic_trip, Ui.ACCENT) { whereAmI() }, 16)
            page.put(text("The address, in Chinese when you are in China, to copy or to show to a driver. Asks Google for it.", 14f, Ui.MUTED), 8)
            status = page.put(text("", 15f, Ui.WARN).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; visibility = View.GONE }, 8)
            controls = page.put(card(), 16)
            days = page.put(column(), 8)
            setContentView(ScrollView(context()).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        }
    }

    private fun context(): Context = this
    override fun onStart() { super.onStart(); Front.enter(); PlaceService.changed = ::both; settings(); list(); Lens.places.nameAll(::list) }
    override fun onStop() { super.onStop(); Front.leave(); PlaceService.changed = null }
    private fun both() { if (!isDestroyed) { settings(); list() } }
    override fun onResume() { super.onResume(); PlaceService.ensure(this) }

    private fun tell(s: String, busy: Boolean = false) { status.text = s; status.setTextColor(if (busy) Ui.MUTED else Ui.WARN); status.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }

    private fun settings(): Unit = with(ui) {
        val st = Lens.store
        controls.removeAllViews()
        controls.put(switch("Track where I stop", { st.track }, {
            if (!st.track) "Saves each place you stay 8 minutes or more, also with the screen off."
            else if (!Lens.places.allowed) "Not working: CanDo may not use your location."
            else if (!Lens.places.switchedOn) "Not working: Location is off on this phone."
            else if (!PlaceService.on) "Not running now."
            else if (!getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) "On, but Android may stop it to save battery. In Settings, press Allow it to keep running."
            else if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) "On. Notifications are off for CanDo, so you only see it here."
            else "On. Android shows a notification while it runs."
        }) { on -> if (on) need(true) { st.track = true; PlaceService.ensure(this@PlacesActivity); settings() } else { st.track = false; PlaceService.end(this@PlacesActivity) } })
        controls.put(switch("Add places to my notes", { st.pins }, {
            if (st.pins && !st.trip) "Remember my trip is off, so there are no notes to add to. Turn it on in My trip."
            else "Saves where you translated something or took a photo, only while CanDo is open."
        }) { on -> if (on) need(false) { st.pins = true; settings() } else st.pins = false }, 14)
        controls.put(switch("Find addresses", { st.placeNames }, {
            "Sends the position of saved places to Google for their address, and places to your AI when you ask where you were." + if (st.placeNames) "" else " Off: only positions are saved."
        }) { on -> st.placeNames = on; if (on) Lens.places.nameAll(::list) }, 14)
        Unit
    }

    // ---- permission --------------------------------------------------------------------------------

    private fun need(notice: Boolean, go: () -> Unit): Unit {
        val ask = listOfNotNull(Manifest.permission.ACCESS_FINE_LOCATION.takeIf { !Lens.places.allowed }, Manifest.permission.ACCESS_COARSE_LOCATION.takeIf { !Lens.places.allowed },
            Manifest.permission.POST_NOTIFICATIONS.takeIf { notice && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED })
        then = go
        if (ask.isEmpty()) ready() else requestPermissions(ask.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (p.isEmpty()) { then = null; settings(); return } // the question was closed
        ready()
    }

    private fun ready() {
        val go = then ?: return; then = null
        if (!Lens.places.allowed) {
            settings()
            val rough = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            box { page, d -> with(ui) {
                page.put(text(if (rough) "CanDo needs the precise location. An approximate one can be a kilometre off, so the address would be wrong." else "CanDo needs your location for this.", 17f))
                page.put(text("In App info, open Permissions, then Location. Choose “Allow only while using the app” and turn on “Use precise location”.", 15f, Ui.MUTED))
                page.put(button("Open App info", Ui.ACCENT) { d.dismiss(); startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, 16)
                page.put(button("Not now") { d.dismiss() }, 10)
            } }
            return
        }
        tell(""); go()
    }

    // ---- now ---------------------------------------------------------------------------------------

    private fun whereAmI() = need(false) {
        if (finding) return@need
        if (!Lens.places.switchedOn) { tell("Location is off on this phone."); startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); return@need }
        finding = true; tell("Looking for you. This can take 20 seconds…", busy = true)
        Thread {
            val l = Lens.places.find(sure = true)
            val a = if (l == null) null else runCatching { Lens.places.address(l.latitude, l.longitude) }
            runOnUiThread {
                finding = false
                if (isDestroyed) return@runOnUiThread
                if (l == null) { tell("Could not find where you are. Go near a window or outside and try again."); return@runOnUiThread }
                tell("")
                val now = System.currentTimeMillis(); val at = a?.getOrNull()
                show(Place(0, now, now, l.latitude, l.longitude, l.accuracy, Place.PIN, at?.zh.orEmpty(), at?.en.orEmpty(), at?.name.orEmpty()), if (a?.isFailure == true) "No internet for the address now." else if (at == null) "Google has no address here." else null)
            }
        }.start()
    }

    // ---- the list ----------------------------------------------------------------------------------

    private fun list() = Lens.work.execute {
        val all = Lens.places.all()
        runOnUiThread { if (!isDestroyed) with(ui) {
            wipe.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
            days.removeAllViews()
            if (all.isEmpty()) { days.put(text("Your places will be listed here by day.", 15f, Ui.MUTED), 16); return@with }
            val zone = ZoneId.systemDefault(); val today = LocalDate.now(zone); val current = if (PlaceService.on) all.filter { it.kind == Place.STOP }.maxByOrNull { it.till }?.takeIf { System.currentTimeMillis() - it.till < 50 * 60_000 }?.id else null
            for ((day, list) in all.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }) {
                days.put(text(when (day) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> DAY.format(day) }, 14f, Ui.ACCENT, true).apply { setPadding(dp(4), 0, 0, 0); if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }, 24)
                for (p in list) if (p.kind == Place.GAP) days.put(text("${times(p)}: not tracked. Android had stopped it, or the phone was off.", 14f, Ui.MUTED).apply { setPadding(dp(4), 0, 0, 0) })
                else days.put(tile { open(p) }, 10).apply {
                    put(row()).apply {
                        addView(column().apply {
                            put(text(if (p.id == current) "Since ${CLOCK.format(Instant.ofEpochMilli(p.at).atZone(zone))}, last checked ${CLOCK.format(Instant.ofEpochMilli(p.till).atZone(zone))}" else times(p), 14f, Ui.MUTED))
                            if (p.zh.isEmpty()) put(text(if (Lens.store.placeNames) "No address yet" else "Position saved. Tap for its address", 16f), 4)
                            else { put(text(p.name.ifEmpty { p.zh }, 17f, bold = true), 4); if (p.name.isNotEmpty()) put(text(p.zh, 15f), 2); if (p.en.isNotEmpty() && p.en != p.zh) put(text(p.en, 14f, Ui.MUTED), 2) }
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        if (p.zh.isNotEmpty()) addView(icon(R.drawable.ic_copy, "Copy the address") { Places.copy(this@PlacesActivity, p.zh) }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(12) })
                    }
                }
            }
        } }
    }

    private fun times(p: Place): String {
        val zone = ZoneId.systemDefault(); val a = Instant.ofEpochMilli(p.at).atZone(zone); val b = Instant.ofEpochMilli(p.till).atZone(zone)
        return CLOCK.format(a) + if (p.till - p.at < 60_000) "" else " to " + (if (a.toLocalDate() == b.toLocalDate()) "" else SHORT.format(b) + " ") + CLOCK.format(b)
    }

    private fun open(p: Place) = Lens.work.execute { val seen = Lens.trip.at(p.id); runOnUiThread { if (!isDestroyed) show(p, null, seen) } }

    private fun show(p: Place, trouble: String?, seen: List<Seen> = emptyList()) { box { page, d -> with(ui) {
        val here = p.id == 0L
        page.put(text(if (here) "You are here" else Trip.date(p.at), 14f, Ui.MUTED))
        if (p.zh.isNotEmpty()) {
            page.put(text(p.zh, 22f, bold = true).apply { setTextIsSelectable(true) }, 6)
            if (p.name.isNotEmpty()) page.put(text("Near ${p.name}", 16f).apply { setTextIsSelectable(true) }, 6)
            if (p.en.isNotEmpty() && p.en != p.zh) page.put(text(p.en, 15f, Ui.MUTED), 6)
        } else page.put(text(trouble ?: "Only the position is saved.", 17f), 6)
        val near = if (p.acc > 0) "Right to about ${p.acc.toInt()} m. " else ""
        page.put(text(near + if (p.zh.isEmpty()) "Amap can still show the spot." else "The house number can be a neighbour's. Amap gets the exact spot.", 14f, Ui.MUTED), 6)
        if (p.zh.isNotEmpty()) page.put(pictured(if (TextLogic.hasHan(p.zh)) "Copy Chinese address" else "Copy address", R.drawable.ic_copy, Ui.ACCENT) { Places.copy(this@PlacesActivity, p.zh) }, 16)
        else if (!here) { lateinit var b: android.widget.Button
            b = page.put(button("Ask Google for the address", Ui.ACCENT) { b.isEnabled = false; b.text = "Looking…"; Thread { val ok = Lens.places.name(p.id); val q = Lens.places.get(p.id); runOnUiThread { if (!isDestroyed && d.isShowing) { if (ok && q != null) { d.dismiss(); show(q, null, seen) } else { b.isEnabled = true; b.text = "No answer. Try again" }; list() } } }.start() }, 16) }
        page.put(pictured("Open in Amap", R.drawable.ic_trip) { Places.open(this@PlacesActivity, p.lat, p.lon, p.name.ifEmpty { p.zh.ifEmpty { "CanDo" } }) }, 10)
        page.put(pictured("Copy map link", R.drawable.ic_share) { Places.copy(this@PlacesActivity, PlaceLogic.link(p.lat, p.lon, p.name.ifEmpty { p.zh.ifEmpty { "CanDo" } }), "Link copied. It opens the exact spot.") }, 10)
        if (p.zh.isNotEmpty()) page.put(pictured("Show it to a driver", R.drawable.ic_big) { Big.open(this@PlacesActivity, "请带我去这个地址：\n${p.zh}" + if (p.name.isEmpty()) "" else "\n（${p.name}附近）", "Please take me to this address") }, 10)
        if (seen.isNotEmpty()) {
            page.put(text("What you looked at here", 16f, bold = true), 20)
            for (e in seen) page.put(text("${Trip.date(e.at)} · ${e.app}\n${e.title}", 15f), 8)
        }
        if (here) page.put(button("Save this place") { d.dismiss(); Thread { val id = Lens.places.add(Place.PIN, p.at, p.at, p.lat, p.lon, p.acc); Lens.places.told(id, Address(p.zh, p.en, p.name)); list() }.start() }, 10)
        else page.put(button("Forget this place") { d.dismiss(); Lens.places.delete(p.id); list() }, 10)
        page.put(button("Close") { d.dismiss() }, 10)
    } } }

    private fun wipe() = box { page, d -> with(ui) {
        page.put(text("Delete all saved places? Your notes stay. This cannot be undone.", 17f))
        page.put(button("Delete all places", Ui.CORAL) { d.dismiss(); Lens.places.clear(); list() }, 16)
        page.put(button("Keep them") { d.dismiss() }, 10)
    } }

    private fun box(fill: (LinearLayout, Dialog) -> Unit) {
        val d = Dialog(this)
        d.setContentView(ScrollView(this).apply { addView(ui.card().also { fill(it, d) }) })
        d.window?.setBackgroundDrawable(null); d.window?.setLayout(resources.displayMetrics.widthPixels - ui.dp(32), -2)
        d.show()
    }

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
        val SHORT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    }
}
