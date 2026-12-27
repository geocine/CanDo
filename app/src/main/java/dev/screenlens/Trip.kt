package dev.screenlens

import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/** One thing the reader looked at: a screen, a photo, or a question and its answer. */
data class Seen(val id: Long, val at: Long, val app: String, val title: String, val body: String, val place: Long = 0)

/** Finding things again. Pure, so it can be tested. */
object TripLogic {
    private val idle = "the a an i my me we our was were is are did do does to of in on at it that this what which where when who how much many for and or with from have had has there show tell see saw seen look looked looking find found about can could you today yesterday ago day days trip any some one".split(' ').toSet()

    /** The words that matter, without endings, and pairs of Chinese characters. */
    fun words(s: String): Set<String> {
        val latin = Regex("[a-z0-9]+").findAll(s.lowercase()).map { it.value }.filter { it !in idle && (it.length > 2 || it[0].isDigit()) }.map(::stem)
        val han = Regex("[\\p{IsHan}]+").findAll(s).flatMap { m -> if (m.value.length == 1) listOf(m.value) else m.value.windowed(2) }
        return (latin + han).toSet()
    }

    private fun stem(w: String) = if (w.length < 5) w.removeSuffix("s") else w.removeSuffix("ing").removeSuffix("es").removeSuffix("ed").removeSuffix("s")

    /** Best first. A rare word counts for more than one found everywhere; a newer entry wins a draw. */
    fun search(all: List<Seen>, question: String): List<Seen> {
        val want = words(question)
        if (want.isEmpty()) return emptyList()
        val has = all.associateWith { e -> words(e.app + " " + e.title + "\n" + e.body).let { w -> want.filter { it in w } } }
        val weight = want.associateWith { w -> Math.log(1.0 + all.size.toDouble() / (1 + has.values.count { w in it })) }
        return all.filter { has[it]!!.isNotEmpty() }.sortedWith(compareByDescending<Seen> { e -> has[e]!!.sumOf { weight[it]!! } }.thenByDescending { it.at })
    }

    /** The days a question is about, or null for the whole trip. */
    fun days(q: String, today: LocalDate): ClosedRange<LocalDate>? {
        val s = q.lowercase()
        Regex("\\b(\\d{1,2}|two|three|four|five|six) days? ago\\b").find(s)?.let { m -> val n = m.groupValues[1].let { it.toLongOrNull() ?: (listOf("two", "three", "four", "five", "six").indexOf(it) + 2L) }; return today.minusDays(n).let { it..it } }
        if (Regex("\\byesterday\\b|\\blast night\\b").containsMatchIn(s)) return today.minusDays(1).let { it..it }
        if (Regex("\\btoday\\b|\\bthis (?:morning|afternoon|evening)\\b|\\btonight\\b").containsMatchIn(s)) return today..today
        if (Regex("\\b(?:this|past|last) week\\b").containsMatchIn(s)) return today.minusDays(7)..today
        for (d in DayOfWeek.entries) if (Regex("\\b(?:on|last) ${d.name.lowercase()}\\b").containsMatchIn(s)) {
            var day = today.minusDays(1); while (day.dayOfWeek != d) day = day.minusDays(1)
            return day..day
        }
        return null
    }

    /** The same page a little further down, or a moment later: one entry, with every line once. Null when it is another page. */
    fun merge(old: String, new: String): String? {
        val a = old.lines(); val b = new.lines(); val had = a.toSet()
        val same = b.count { it in had }
        if (same < 2 || same * 10 < minOf(a.size, b.size) * 3) return null
        val clocks = a.map(::still).toSet()
        val both = a + b.filter { it !in had && still(it) !in clocks }
        return both.joinToString("\n").takeIf { both.size <= 150 && it.length <= 8000 } // full: the page starts an entry of its own, so nothing is lost
    }

    private val clock = Regex("\\d{1,2}[:：]\\d{2}(?:[:：]\\d{2})")
    const val WECHAT = "com.tencent.mm"
    /** Whether WeChat shows a mini program, from the page it has just opened. A dialog or a menu says nothing about the page under it. */
    fun mini(page: String, was: Boolean) = when { ".plugin.appbrand." in page -> true; !page.startsWith("$WECHAT.") || ".widget." in page || page.endsWith("Dialog") -> was; else -> false }
    /** The same for a countdown at every tick. */
    fun still(s: String) = clock.replace(s, "#")

    /** Only the lines that matter to the question and their neighbours, so an answer costs few tokens. */
    fun clip(body: String, question: String, most: Int): String {
        if (body.length <= most) return body
        val want = words(question); val rows = body.lines()
        val near = rows.indices.filter { i -> words(rows[i]).any { it in want } }.flatMap { it - 2..it + 3 }.filter { it in rows.indices }.toSet()
        val order = near.sorted() + rows.indices.filter { it !in near }
        val out = sortedSetOf<Int>(); var size = 0
        for (i in order) { if (size + rows[i].length + 1 > most) break; out += i; size += rows[i].length + 1 }
        return out.joinToString("\n") { rows[it] }
    }

    fun body(lines: List<Line>) = lines.filter { !it.state.startsWith("icon") && it.text.any(Char::isLetterOrDigit) }.map { l ->
        val en = l.english?.takeIf { it != l.text }
        if (en == null) l.text else "${l.text} = $en"
    }.distinct().take(150).joinToString("\n").take(8000)

    /** The largest words near the top are usually what the page is about. */
    fun title(lines: List<Line>): String {
        val l = lines.filter { TextLogic.hasHan(it.text) && !it.state.startsWith("icon") && it.text.length > 1 }
        val low = (l.maxOfOrNull { it.bottom } ?: 0) * 2 / 3
        return l.filter { it.top <= low }.maxByOrNull { it.bottom - it.top }?.let { it.english ?: it.text }?.take(60).orEmpty()
    }

    fun ids(answer: String) = Regex("#(\\d+)").findAll(answer).mapNotNull { it.groupValues[1].toLongOrNull() }.distinct().toList()
}

/** What the reader looked at on this trip. On this phone only, and only while they want it. */
class Trip(ctx: Context) {
    private val db = object : SQLiteOpenHelper(ctx, "trip.db", null, 2) {
        override fun onCreate(d: SQLiteDatabase) = d.execSQL("CREATE TABLE seen(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, app TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, place INTEGER NOT NULL DEFAULT 0)").also { places(d) }
        override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) { if (a < 2) { d.execSQL("ALTER TABLE seen ADD COLUMN place INTEGER NOT NULL DEFAULT 0"); places(d) } }
        /** See [Places]. at and till: from when until when; kind: see [Place]. */
        private fun places(d: SQLiteDatabase) = d.execSQL("CREATE TABLE place(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, till INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, acc REAL NOT NULL, kind INTEGER NOT NULL, zh TEXT NOT NULL DEFAULT '', en TEXT NOT NULL DEFAULT '', name TEXT NOT NULL DEFAULT '', tries INTEGER NOT NULL DEFAULT 0, asked INTEGER NOT NULL DEFAULT 0)")
    }
    internal val file: SQLiteDatabase get() = db.writableDatabase
    private val desk = Executors.newSingleThreadExecutor()

    /** [app] is the package, or "photo" or "picture". Everything is kept while this is on: that is what it is for. */
    fun saw(app: String, lines: List<Line>) {
        if (!Lens.store.trip || app == "dev.screenlens") return
        val copy = lines.map { it.copy() }
        desk.execute { runCatching {
            val body = TripLogic.body(copy)
            if (!TextLogic.hasHan(body)) return@runCatching
            val name = name(app); val now = System.currentTimeMillis()
            for (e in rows("WHERE app=? AND at>? ORDER BY id DESC LIMIT 4", name, "${now - 15 * 60_000}")) {
                val both = TripLogic.merge(e.body, body) ?: continue
                db.writableDatabase.update("seen", ContentValues().apply { put("body", both); put("at", now) }, "id=?", arrayOf("${e.id}"))
                return@runCatching
            }
            add(name, TripLogic.title(copy), body)
        } }
    }

    /** Something said, written, pasted or asked. What follows within 15 minutes goes into the same entry when [join]. */
    fun note(kind: String, title: String, body: String, join: Boolean = false) {
        if (!Lens.store.trip || body.isBlank()) return
        desk.execute { runCatching {
            val now = System.currentTimeMillis()
            val last = if (join) rows("WHERE app=? AND at>? ORDER BY id DESC LIMIT 1", kind, "${now - 15 * 60_000}").firstOrNull()?.takeIf { it.body.length < 6000 } else null
            if (last == null) add(kind, title.take(80), body.take(8000))
            else db.writableDatabase.update("seen", ContentValues().apply { put("body", last.body + "\n" + body); put("at", now) }, "id=?", arrayOf("${last.id}"))
        } }
    }

    fun asked(app: String, question: String, answer: String) = note("Question in ${name(app)}", question, answer.take(1500))

    private fun add(app: String, title: String, body: String) {
        val id = db.writableDatabase.insert("seen", null, ContentValues().apply { put("at", System.currentTimeMillis()); put("app", app); put("title", title); put("body", body) })
        db.writableDatabase.execSQL("DELETE FROM seen WHERE id NOT IN (SELECT id FROM seen ORDER BY id DESC LIMIT 3000)")
        if (id > 0) Lens.places.pin(id)
    }

    private fun rows(where: String, vararg a: String): List<Seen> = db.readableDatabase.rawQuery("SELECT id, at, app, title, body, place FROM seen $where", a).use { c ->
        buildList { while (c.moveToNext()) add(Seen(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5))) }
    }

    fun all() = rows("ORDER BY at DESC")
    fun at(place: Long) = rows("WHERE place=? ORDER BY at DESC LIMIT 30", "$place")
    fun delete(id: Long) { db.writableDatabase.delete("seen", "id=?", arrayOf("$id")) }
    /** In turn with what is still being noted, so nothing is written back afterwards. Blocking. */
    fun clear() { desk.submit { Lens.places.clear(); db.writableDatabase.run { delete("seen", null, null); runCatching { execSQL("VACUUM") } } }.get() }
    fun size(): Pair<Int, Long> = db.readableDatabase.rawQuery("SELECT COUNT(*), IFNULL(SUM(LENGTH(CAST(body AS BLOB)) + 60), 0) FROM seen", null).use { it.moveToFirst(); it.getInt(0) to (it.getLong(1) + 1023) / 1024 }

    /** From memory, with the AI: first the entries that fit best, then once more if it asks to open others. Blocking. */
    /** Whether the last answer may name places: then it is not sent on once they are deleted or no longer shared. */
    @Volatile var usedPlaces = false; private set

    fun ask(question: String, earlier: List<String>): Triple<String, List<Seen>, Reply> {
        val zone = ZoneId.systemDefault(); val all = all(); val places = if (PlaceLogic.aboutPlaces(question)) Lens.places.all() else emptyList()
        if (all.isEmpty() && places.isEmpty()) throw LlmError("Nothing is remembered yet. Look at some screens or take a photo first.", false)
        val range = TripLogic.days(question, LocalDate.now(zone))
        val pool = if (range == null) all else all.filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() in range }
        val spots = (if (range == null) places else places.filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() <= range.endInclusive && Instant.ofEpochMilli(it.till).atZone(zone).toLocalDate() >= range.start }).filter { it.kind == Place.GAP || it.zh.isNotEmpty() }
        val seenAt = if (places.isEmpty()) emptyMap() else places.filter { it.zh.isNotEmpty() }.associateBy { it.id }
        usedPlaces = spots.isNotEmpty() || seenAt.isNotEmpty()
        fun where(most: Int) = if (spots.isEmpty()) "" else "\n\nPLACES\n" + spots.take(most).reversed().joinToString("\n") { p -> "${date(p.at)} to ${date(p.till)}: " + if (p.kind == Place.GAP) "not tracked" else TextLogic.mask(p.zh) + (if (p.name.isEmpty()) "" else ", near ${p.name}") + (if (p.en.isEmpty()) "" else " = ${p.en}") }
        val edits = Lens.places.edits
        // Otherwise only the AI on this phone may know. Asked again for the second request.
        fun share() = Lens.store.placeNames && edits == Lens.places.edits
        // "And how much was it?" only makes sense with the question before it.
        val about = question + " " + earlier.lastOrNull { it.startsWith("Q ") }.orEmpty().drop(2)
        val best = (TripLogic.search(pool, question) + TripLogic.search(pool, about) + pool).distinct().take(6)
        fun show(e: Seen, most: Int) = "#${e.id} ${date(e.at)} ${e.app}: ${TextLogic.mask(e.title)}${seenAt[e.place]?.takeIf { share() }?.let { ", at ${it.zh}" }.orEmpty()}\n" + TextLogic.mask(TripLogic.clip(e.body, about, most))
        val index = pool.filter { it !in best }.take(40).joinToString("\n") { "#${it.id} ${date(it.at)} ${it.app}: ${TextLogic.mask(it.title).take(40)}" }
        fun send(notes: List<Seen>, most: Int, last: Boolean) = Lens.llm.trip(
            "NOW ${date(System.currentTimeMillis())}\nNOTES\n" + notes.joinToString("\n\n") { show(it, most) } +
                (if (index.isEmpty() || last) "" else "\n\nMORE NOTES, titles only\n$index") + (if (share()) where(40) else "") + (if (earlier.isEmpty()) "" else "\n\nEARLIER\n" + earlier.takeLast(4).joinToString("\n")) + "\n\nQUESTION ${TextLogic.mask(question)}") {
                // For the phone's AI: fewer notes, and nothing hidden, as nothing leaves the phone.
                "NOW ${date(System.currentTimeMillis())}\nNOTES\n" + notes.take(4).joinToString("\n\n") { "#${it.id} ${date(it.at)} ${it.app}: ${it.title}\n${TripLogic.clip(it.body, about, 450)}" } + where(10) + (earlier.lastOrNull { it.startsWith("Q ") }?.let { "\n\nEARLIER QUESTION ${it.drop(2)}" } ?: "") + "\n\nQUESTION $question"
            }
        var r = send(best, 700, false); var used = best; var tokens = r.tokens
        val open = Regex("^\\s*OPEN\\b(.*)").find(r.text)?.let { TripLogic.ids(it.groupValues[1]) }
        if (open != null) {
            used = (pool.filter { it.id in open }.take(5) + best.take(2)).distinct()
            r = send(used, 1500, true); tokens += r.tokens
        }
        val answer = r.text.trim().removePrefix("OPEN").trim().ifEmpty { "No answer came back. Try again." }
        val cited = TripLogic.ids(answer).mapNotNull { i -> used.firstOrNull { it.id == i } }.take(4)
        return Triple(answer.replace(Regex("\\s*[\\[(]#\\d+(?:,\\s*#\\d+)*[\\])]"), "").trim(), cited, r.copy(tokens = tokens))
    }

    companion object {
        private val format = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)
        fun date(at: Long): String = format.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

        private val names = mapOf("photo" to "Photo", "picture" to "Saved picture", "" to "Unknown app", "com.tencent.mm" to "WeChat", Lens.MINI to "WeChat mini program", "com.whatsapp" to "WhatsApp", "com.taobao.taobao" to "Taobao", "com.tmall.wireless" to "Tmall", "com.jingdong.app.mall" to "JD", "com.xunmeng.pinduoduo" to "Pinduoduo",
            "com.sankuai.meituan" to "Meituan", "com.sankuai.meituan.takeoutnew" to "Meituan Waimai", "com.dianping.v1" to "Dianping", "me.ele" to "Ele.me", "com.eg.android.AlipayGphone" to "Alipay",
            "com.autonavi.minimap" to "Amap", "com.baidu.BaiduMap" to "Baidu Maps", "com.sdu.didi.psnger" to "DiDi", "ctrip.android.view" to "Ctrip", "com.MobileTicket" to "12306", "com.Qunar" to "Qunar",
            "com.xingin.xhs" to "RedNote", "com.ss.android.ugc.aweme" to "Douyin", "com.android.chrome" to "Chrome")
        /** Shops, maps and the like: apps for looking things up, not for writing to people. */
        fun known(app: String) = app in names && !Lens.isPrivate(app) && app.isNotEmpty() && app != "picture"
        fun name(app: String) = names[app] ?: app.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}

/** Ask about anything seen on the trip. */
class TripActivity : android.app.Activity() {
    private val ui by lazy { Ui(this) }
    private lateinit var rows: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var type: EditText
    private lateinit var status: TextView
    private lateinit var keep: LinearLayout
    private var size = ""
    private lateinit var wipe: Button
    private var busy = false
    private val mic by lazy { Dictation(this, ui, "Speak", { hideKeys(); status.text = "Ask about anything you looked at." }, { status.text = "“$it”" }, { status.text = it }, ::ask) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val head = column().apply { setPadding(dp(16), dp(16), dp(16), dp(8)) }
            wipe = icon(R.drawable.ic_delete, "Delete all") { wipe() }
            head.put(head("My trip", wipe))
            head.put(LinearLayout(context()), 12).apply {
                background = box(Ui.PANEL, 20, Ui.LINE); setPadding(dp(16), dp(10), dp(16), dp(10))
                orientation = LinearLayout.VERTICAL
                addView(switch("Remember my trip", { Lens.store.trip }, { size }) { on -> Lens.store.trip = on; paint(); status.text = if (on) ON else "New screens are not remembered now. What was saved is still here." }.also { keep = it }, LinearLayout.LayoutParams(-1, -2))
                addView(pictured("Places I went", R.drawable.ic_trip) { startActivity(android.content.Intent(context(), PlacesActivity::class.java)) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(6) })
            }
            rows = column().apply { setPadding(dp(16), dp(8), dp(16), dp(16)) }
            scroll = ScrollView(context()).apply { addView(rows) }
            type = style(EditText(context())).apply {
                hint = "Or type, like: which hotel had breakfast?"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_ACTION_SEND
                setOnEditorActionListener { _, _, _ -> ask(text.toString()); true }
            }
            status = text("", 14f, Ui.MUTED).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            val bar = column().apply { setPadding(dp(16), dp(12), dp(16), dp(12)); setBackgroundColor(Ui.PANEL) }
            bar.put(status); bar.put(brain(), 0); bar.put(type, 8); bar.put(mic.button, 8)
            setContentView(LinearLayout(context()).apply {
                orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Ui.BACK)
                addView(head); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar)
            })
        }
        paint()
        status.text = if (Lens.store.trip) "Your question and the notes that fit it go to your AI." else "Turn on Remember my trip, then everything you translate is saved on this phone."
        if (talk.isEmpty()) empty() else talk.forEach { bubble(it) }
        toEnd()
    }

    private fun context(): Context = this
    override fun onStart() { super.onStart(); Front.enter(); paint(); Lens.llm.wake() }
    override fun onStop() { super.onStop(); Front.leave(); mic.stop() }
    override fun onDestroy() { mic.close(); super.onDestroy() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(code, p, r); mic.allowed(r) }
    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(type.windowToken, 0); type.clearFocus() }
    private fun toEnd() { scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }

    private fun paint() {
        Lens.work.execute {
            val (n, kb) = Lens.trip.size()
            runOnUiThread { size = if (n == 0) "Nothing saved yet" else "%,d %s saved, %s".format(n, if (n == 1) "note" else "notes", Ui.size(kb * 1024)); ((keep.getChildAt(0) as LinearLayout).getChildAt(1) as TextView).text = size; wipe.visibility = if (n > 0) View.VISIBLE else View.GONE; wipe.isEnabled = true }
        }
    }

    private fun empty() = with(ui) {
        rows.put(text("Ask about anything you translated, days later too.", 16f, Ui.MUTED))
        for (q in listOf("What did I look at today?", "Which restaurants did I see, and what did they cost?", "What did I want to buy?")) rows.put(button(q) { ask(q) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; minHeight = dp(56) }, 10)
    }

    private fun wipe() = box { page, d -> with(page) {
        put(text("Delete everything remembered from this trip, places too? This cannot be undone.", 17f))
        put(button("Delete all", Ui.CORAL) { d.dismiss(); wipe.isEnabled = false; round++; busy = false; talk.clear(); rows.removeAllViews(); empty(); Lens.work.execute { Lens.trip.clear(); runOnUiThread { paint(); status.text = "Deleted." } } }, 16)
        put(button("Keep it") { d.dismiss() }, 10)
    } }

    private fun box(fill: Ui.(LinearLayout, Dialog) -> Unit) {
        val d = Dialog(this)
        d.setContentView(ScrollView(this).apply { addView(ui.card().also { ui.fill(it, d) }) })
        d.window?.setBackgroundDrawable(null); d.window?.setLayout(resources.displayMetrics.widthPixels - ui.dp(32), -2)
        d.show()
    }

    private fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty() || busy) return
        hideKeys(); type.setText("")
        if (talk.isEmpty()) rows.removeAllViews()
        val before = talk.takeLast(4).filter { it.edits < 0 || Lens.store.placeNames && it.edits == Lens.places.edits }.map { (if (it.mine) "Q " else "A ") + TextLogic.mask(it.text).take(300) }
        val said = Said(true, q); talk += said; bubble(said); toEnd()
        val edits = Lens.places.edits
        busy = true; status.text = "Looking through your trip…"
        val mine = round
        Lens.net.execute {
            val r = runCatching { Lens.trip.ask(q, before) }
            // Without the AI, the entries themselves are still useful.
            val found = if (r.isSuccess) emptyList() else runCatching { TripLogic.search(Lens.trip.all(), q).take(4) }.getOrDefault(emptyList())
            runOnUiThread {
                if (mine != round) return@runOnUiThread // everything was deleted meanwhile
                busy = false
                val a = r.fold({ Said(false, it.first, it.second, if (Lens.trip.usedPlaces) edits else -1) }, { Said(false, (it.message ?: "Something went wrong.") + if (found.isEmpty()) "" else "\n\nThese fit your question:", found) })
                talk += a
                if (isDestroyed) return@runOnUiThread
                status.text = r.getOrNull()?.third?.note("your question and the notes that fit").orEmpty()
                bubble(a); toEnd()
            }
        }
    }

    private fun bubble(s: Said) = with(ui) {
        rows.put(card(), 12).apply {
            if (s.mine) { background = box(Ui.RAISED, 20); (layoutParams as LinearLayout.LayoutParams).marginStart = dp(40) } // a chat: mine to the right
            put(text(if (s.mine) "You" else "CanDo", 13f, Ui.MUTED))
            put(text(s.text, 17f).apply { setTextIsSelectable(true) }, 4)
            for (e in s.from) put(button("${Trip.date(e.at)} · ${e.app}\n${e.title}") { open(e) }, 10)
        }
        Unit
    }

    private fun open(e: Seen) = box { page, d -> with(page) {
        put(text(e.title.ifEmpty { e.app }, 19f, bold = true))
        put(text("${Trip.date(e.at)} · ${e.app}", 14f, Ui.MUTED), 4)
        put(text(e.body.lines().joinToString("\n\n") { it.replaceFirst(" = ", "\n") }, 15f).apply { setTextIsSelectable(true) }, 12)
        val at = if (e.place == 0L) null else Lens.places.get(e.place)
        if (at != null) {
            if (at.zh.isNotEmpty()) { put(text(listOf(at.name, at.zh, at.en).filter { it.isNotEmpty() }.joinToString("\n"), 15f).apply { setTextIsSelectable(true) }, 16); put(pictured("Copy Chinese address", R.drawable.ic_copy) { Places.copy(this@TripActivity, at.zh) }, 10) }
            put(pictured("Open in Amap", R.drawable.ic_trip) { Places.open(this@TripActivity, at.lat, at.lon, at.name.ifEmpty { at.zh.ifEmpty { "CanDo" } }) }, 10)
        }
        put(button("Close", Ui.ACCENT) { d.dismiss() }, 16)
        put(button("Forget this one") { d.dismiss(); Lens.trip.delete(e.id); paint(); status.text = "Forgotten." }, 10)
    } }

    class Said(val mine: Boolean, val text: String, val from: List<Seen> = emptyList(), val edits: Int = -1) // edits: of the places it may name, or -1
    private companion object {
        var round = 0 // goes up when all is deleted
        val talk = mutableListOf<Said>() // this chat, until the app is closed
        const val ON = "Everything you translate is now saved on this phone as text: screens, chats, photos, Talk and replies. Notes that fit a question go to your AI when you ask. Turn this off for anything private."
    }
}
