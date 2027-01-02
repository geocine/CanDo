package dev.screenlens

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.hypot

/** How the pictures of a card stand. */
enum class Look(val label: String) { AUTO("Automatic"), SIDE("Side by side"), STACK("One below the other"), GRID("Grid of two") }

/** Where things go on an order card, and what it says. Nothing here needs Android. */
object CardLogic {
    const val MOST = 6
    class Say(val id: String, val english: String, val zh: String)
    /** Fixed and checked sentences, never machine translated. */
    val SAYS = listOf(
        Say("wechat", "My WeChat doesn't work", "我的微信用不了，没法扫码点餐。"),
        Say("one", "One of each", "每样来一份。"),
        Say("two", "Two of each", "每样来两份。"),
        Say("pay", "Can we pay you directly?", "可以直接付款给您吗？"),
        Say("cash", "Can I pay cash?", "可以付现金吗？"),
        Say("alipay", "Can I pay with Alipay?", "可以用支付宝付款吗？"),
        Say("total", "How much in total?", "一共多少钱？麻烦写给我看一下。"),
        Say("here", "We eat here", "我们在店里吃。"),
        Say("away", "Takeaway", "麻烦帮我们打包带走。"),
    )
    val FIRST = setOf("wechat", "pay")
    private val EITHER = listOf("here" to "away", "one" to "two")
    /** Eating here and taking it away rule each other out, and so do one and two. */
    fun toggle(now: Set<String>, id: String) = if (id in now) now - id else now - EITHER.mapNotNull { (a, b) -> if (id == a) b else if (id == b) a else null }.toSet() + id

    fun words(says: Set<String>, pictures: Int, circled: Boolean, wishes: List<String>, own: List<String>): List<String> {
        fun zh(id: String) = SAYS.first { it.id == id }.zh
        return listOf("您好！" + (if ("wechat" in says) zh("wechat") else "") + "麻烦您帮我们点" + (if (pictures == 0) "餐" else if (circled) "图中圈出来的这些" else "图中的这些") + "，谢谢！") +
            listOf("one", "two").filter { it in says }.map(::zh) + wishes.map { it.trimEnd('。') + "。" } + own + SAYS.filter { it.id !in listOf("wechat", "one", "two") && it.id in says }.map { it.zh }
    }

    class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) { val width get() = right - left; val height get() = bottom - top }

    /** Pictures of these [shapes] (width through height), whole and in their order, as large as [w] by [h] allows. */
    fun place(shapes: List<Float>, w: Float, h: Float, gap: Float, look: Look): List<Box> {
        val n = shapes.size
        if (n == 0) return emptyList()
        val ways = when (look) {
            Look.SIDE -> listOf(listOf(n))
            Look.STACK -> listOf(List(n) { 1 })
            Look.GRID -> listOf(List((n + 1) / 2) { if (it * 2 + 1 < n) 2 else 1 })
            Look.AUTO -> (0 until (1 shl (n - 1))).map { cuts -> val rows = mutableListOf(1); for (i in 0 until n - 1) if (cuts shr i and 1 == 1) rows += 1 else rows[rows.size - 1]++; rows }
        }
        return ways.map { rows(shapes, it, w, h, gap) }.maxBy { l -> l.sumOf { (it.width * it.height).toDouble() } }
    }

    private fun rows(shapes: List<Float>, rows: List<Int>, w: Float, h: Float, gap: Float): List<Box> {
        val out = mutableListOf<Box>(); var at = 0
        val sets = rows.map { k -> shapes.subList(at, at + k).also { at += k } }
        val tall = sets.map { (w - gap * (it.size - 1)) / it.sum() }
        val k = minOf(1f, (h - gap * (rows.size - 1)) / tall.sum())
        var y = 0f
        for ((i, set) in sets.withIndex()) {
            val high = tall[i] * k; var x = (w - set.sum() * high - gap * (set.size - 1)) / 2
            for (s in set) { out += Box(x, y, x + s * high, y + high); x += s * high + gap }
            y += high + gap
        }
        return out
    }

    // A crop is left, top, right, bottom, each from 0 to 1 of the picture.
    const val LEAST = .08f
    /** Which sides of [c] a finger at ([x], [y]) takes hold of: 1 left, 2 top, 4 right, 8 bottom. 0: none, so it moves the whole. */
    fun hold(c: FloatArray, x: Float, y: Float, rx: Float, ry: Float): Int {
        if (x < c[0] - rx || x > c[2] + rx || y < c[1] - ry || y > c[3] + ry) return 0
        fun near(a: Float, lo: Float, hi: Float, r: Float, one: Int, two: Int) = if (minOf(Math.abs(a - lo), Math.abs(a - hi)) > r) 0 else if (Math.abs(a - lo) <= Math.abs(a - hi)) one else two
        return near(x, c[0], c[2], rx, 1, 4) or near(y, c[1], c[3], ry, 2, 8)
    }
    fun drag(c: FloatArray, sides: Int, dx: Float, dy: Float): FloatArray {
        val o = c.copyOf()
        if (sides == 0) { val x = dx.coerceIn(-c[0], 1 - c[2]); val y = dy.coerceIn(-c[1], 1 - c[3]); o[0] += x; o[2] += x; o[1] += y; o[3] += y; return o }
        if (sides and 1 != 0) o[0] = (c[0] + dx).coerceIn(0f, c[2] - LEAST)
        if (sides and 4 != 0) o[2] = (c[2] + dx).coerceIn(c[0] + LEAST, 1f)
        if (sides and 2 != 0) o[1] = (c[1] + dy).coerceIn(0f, c[3] - LEAST)
        if (sides and 8 != 0) o[3] = (c[3] + dy).coerceIn(c[1] + LEAST, 1f)
        return o
    }
    /** Spreading two fingers ([by] over 1) looks closer. */
    fun zoom(c: FloatArray, by: Float): FloatArray {
        val w = c[2] - c[0]; val h = c[3] - c[1]
        val k = (1 / by).coerceIn(LEAST / minOf(w, h), 1 / maxOf(w, h)) // keeps its shape
        val nw = w * k; val nh = h * k
        val l = ((c[0] + c[2] - nw) / 2).coerceIn(0f, maxOf(0f, 1 - nw)); val t = ((c[1] + c[3] - nh) / 2).coerceIn(0f, maxOf(0f, 1 - nh))
        return floatArrayOf(l, t, minOf(1f, l + nw), minOf(1f, t + nh))
    }
}

/** One picture of a card. What is cut off or circled is only remembered, so it can always be undone. */
class Pic(val id: Long, val bitmap: Bitmap, var crop: FloatArray = floatArrayOf(0f, 0f, 1f, 1f), val rings: MutableList<FloatArray> = mutableListOf()) {
    val shape get() = (crop[2] - crop[0]) * bitmap.width / ((crop[3] - crop[1]) * bitmap.height)

    /** The part inside [crop], filling [box]. */
    fun draw(c: Canvas, box: RectF, line: Float) {
        val w = box.width() / (crop[2] - crop[0]); val h = box.height() / (crop[3] - crop[1])
        val x = box.left - crop[0] * w; val y = box.top - crop[1] * h
        c.save(); c.clipRect(box)
        c.drawBitmap(bitmap, null, RectF(x, y, x + w, y + h), SMOOTH)
        for (r in rings) ring(c, r, x, y, w, h, line)
        c.restore()
    }

    companion object {
        val SMOOTH = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        fun ring(c: Canvas, r: FloatArray, x: Float, y: Float, w: Float, h: Float, line: Float, closed: Boolean = true) {
            val p = Path().apply { for (i in r.indices step 2) if (i == 0) moveTo(x + r[0] * w, y + r[1] * h) else lineTo(x + r[i] * w, y + r[i + 1] * h); if (closed) close() }
            pen.color = Color.WHITE; pen.strokeWidth = line * 1.9f; c.drawPath(p, pen) // seen on a red menu too
            pen.color = Color.rgb(226, 32, 32); pen.strokeWidth = line; c.drawPath(p, pen)
        }
    }
}

/** The card being made. It outlives the app, because the menu is fetched from WeChat or the camera in between. Main thread. */
object Tray {
    private const val LONG = 2000
    private const val OLD = 3 * 3_600_000L // the next meal is another card
    private lateinit var dir: File
    private var read = false
    val pics = mutableListOf<Pic>()
    val own = mutableListOf<Pair<String, String>>() // English, Chinese
    var look = Look.AUTO
    private var at = 0L

    private fun file(id: Long) = File(dir, "$id.jpg")
    fun open(ctx: Context) {
        dir = File(ctx.cacheDir, "card")
        if (!read) { read = true; runCatching { load() } }
        if (at > 0 && System.currentTimeMillis() - at > OLD) clear()
    }
    private fun load() {
        val j = JSONObject(File(dir, "card.json").readText()); at = j.getLong("at"); look = Look.entries.firstOrNull { it.name == j.optString("look") } ?: Look.AUTO
        fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
        j.getJSONArray("pics").let { a -> for (i in 0 until a.length()) { val p = a.getJSONObject(i); val id = p.getLong("id")
            val b = android.graphics.BitmapFactory.decodeFile(file(id).path) ?: continue // closed before it was written
            pics += Pic(id, b, floats(p.getJSONArray("crop")), p.getJSONArray("rings").let { r -> MutableList(r.length()) { floats(r.getJSONArray(it)) } }) } }
        j.getJSONArray("own").let { a -> for (i in 0 until a.length()) own += a.getJSONArray(i).let { it.getString(0) to it.getString(1) } }
    }
    fun save() {
        at = System.currentTimeMillis()
        fun list(f: FloatArray) = JSONArray(f.map { it.toDouble() })
        val s = JSONObject().put("at", at).put("look", look.name).put("own", JSONArray(own.map { JSONArray(listOf(it.first, it.second)) }))
            .put("pics", JSONArray(pics.map { JSONObject().put("id", it.id).put("crop", list(it.crop)).put("rings", JSONArray(it.rings.map(::list))) })).toString()
        val keep = pics.map { "${it.id}.jpg" }.toSet() + "card.json"
        Lens.grab.execute { runCatching { dir.mkdirs(); File(dir, "card.json").writeText(s); dir.listFiles()?.forEach { if (it.name !in keep) it.delete() } } }
    }
    /** False when the card is full. */
    fun add(b: Bitmap): Boolean {
        if (pics.size >= CardLogic.MOST) return false
        val k = LONG / maxOf(b.width, b.height).toFloat()
        val small = if (k < 1) Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true) else b
        small.setHasMipMap(true)
        val id = maxOf(System.currentTimeMillis(), (pics.maxOfOrNull { it.id } ?: 0) + 1)
        pics += Pic(id, small)
        Lens.grab.execute { runCatching { dir.mkdirs(); file(id).outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 92, it) } } }
        save(); return true
    }
    fun clear() { pics.clear(); own.clear(); Lens.store.says -= setOf("one", "two") // how many is for this meal only
        look = Look.AUTO; save(); at = 0 }

    fun words() = CardLogic.words(Lens.store.says, pics.size, pics.any { it.rings.isNotEmpty() }, OrderActivity.WISHES.map { it.second }.filter { it in Lens.store.wishes }, own.map { it.second })
}

/** The finished card, drawn the same way on the page, held up, and in the saved picture. Only Chinese: it is for the staff. */
class Sheet(private val pics: List<Pic>, look: Look, words: List<String>) {
    val w = 1440; val h: Int
    private val text: List<StaticLayout>
    private val below: Float
    private val boxes: List<RectF>

    init {
        val wide = w - 2 * EDGE
        text = words.mapIndexed { i, s ->
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = if (i == 0) 96f else 80f; textLocale = java.util.Locale.SIMPLIFIED_CHINESE; if (i == 0) typeface = Typeface.DEFAULT_BOLD }
            StaticLayout.Builder.obtain(s, 0, s.length, p, wide).setLineSpacing(0f, 1.12f).build()
        }
        val tall = text.sumOf { it.height } + GAP * (text.size - 1)
        val room = maxOf(1000f, TALL - tall - 3f * EDGE)
        boxes = CardLogic.place(pics.map { it.shape }, wide.toFloat(), room, GAP.toFloat(), look).map { RectF(EDGE + it.left, EDGE + it.top, EDGE + it.right, EDGE + it.bottom) }
        below = (boxes.maxOfOrNull { it.bottom } ?: 0f) + EDGE
        h = (below + tall + EDGE).toInt()
    }
    fun under(x: Float, y: Float) = boxes.indexOfFirst { it.contains(x, y) }
    fun draw(c: Canvas) {
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), white)
        pics.forEachIndexed { i, p -> p.draw(c, boxes[i], 10f); c.drawRect(boxes[i], thin) }
        var y = below
        for (t in text) { c.save(); c.translate(EDGE.toFloat(), y); t.draw(c); c.restore(); y += t.height + GAP }
    }
    fun picture(): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private companion object {
        const val EDGE = 48; const val GAP = 24; const val TALL = 2850 // whole on one upright screen
        val white = Paint().apply { color = Color.WHITE }
        val thin = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.LTGRAY }
    }
}

/** Cards saved as pictures, among the phone's other photos. Only our own are seen here, which needs no permission. */
object Saved {
    private val all: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    fun write(ctx: Context, b: Bitmap): Uri? {
        val r = ctx.contentResolver
        val name = "CanDo order " + java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date()) + ".jpg"
        val uri = r.insert(all, ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg"); put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CanDo"); put(MediaStore.Images.Media.IS_PENDING, 1) }) ?: return null
        return runCatching {
            check(r.openOutputStream(uri)!!.use { b.compress(Bitmap.CompressFormat.JPEG, 94, it) })
            r.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null); uri
        }.getOrElse { runCatching { r.delete(uri, null, null) }; null }
    }
    fun list(ctx: Context): List<Uri> = runCatching {
        ctx.contentResolver.query(all, arrayOf(MediaStore.Images.Media._ID), "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ?", arrayOf("Pictures/CanDo/", ctx.packageName), "${MediaStore.Images.Media.DATE_ADDED} DESC")!!
            .use { c -> buildList { while (c.moveToNext() && size < 12) add(ContentUris.withAppendedId(all, c.getLong(0))) } }
    }.getOrDefault(emptyList())
}

/** Pictures of what you want and a request in Chinese under them, as one picture to hold up to the staff. */
class CardActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private lateinit var top: LinearLayout
    private lateinit var below: LinearLayout
    private lateinit var saved: LinearLayout
    private lateinit var keep: Button
    private lateinit var send: Button
    private var sheet: Sheet? = null
    private var busy = false

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Tray.open(this)
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(head("Order card", icon(R.drawable.ic_delete, "Start a new card") { renew() }))
            top = page.put(column(), 12); below = page.put(column(), 20); saved = page.put(column(), 20)
            setContentView(ScrollView(this@CardActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        }
        if (s == null) shared(intent)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); Tray.open(this); shared(i) }
    override fun onStart() { super.onStart(); Front.enter() }
    override fun onResume() { super.onResume(); show(); shelf() }
    override fun onStop() { super.onStop(); Front.leave() }

    private var sure = 0L
    private fun renew() {
        if (Tray.pics.isEmpty() && Tray.own.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - sure > 3000) { sure = now; say("Press again to start a new card") } else { sure = 0; Tray.clear(); show() }
    }
    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun show() {
        val n = Tray.pics.size; val st = Lens.store
        val sheet = Sheet(Tray.pics.toList(), Tray.look, Tray.words()).also { this.sheet = it }
        top.removeAllViews(); below.removeAllViews()
        with(ui) {
            top.put(text(if (n == 0) "Add the WeChat screen and a photo of the menu. The Chinese below asks the staff to order it for you." else "Tap a picture to crop it or circle a dish.", 15f, Ui.MUTED))
            top.addView(Preview(this@CardActivity, sheet, resources.displayMetrics.heightPixels * (if (n == 0) 30 else 55) / 100) { i ->
                if (i >= 0) startActivity(Intent(this@CardActivity, PicActivity::class.java).putExtra("id", Tray.pics[i].id)) else hold()
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12); gravity = Gravity.CENTER_HORIZONTAL })
            if (n < CardLogic.MOST) top.put(two(pictured("Camera", R.drawable.ic_camera) { @Suppress("DEPRECATION") startActivityForResult(Intent(this@CardActivity, CameraActivity::class.java).putExtra("card", true), CAMERA) },
                pictured("Photos", R.drawable.ic_photos) { pick() }), 12)
            if (n > 1) top.put(button("Layout: ${Tray.look.label}") { Tray.look = Look.entries[(Tray.look.ordinal + 1) % Look.entries.size]; Tray.save(); show() }, 8)
            top.put(big("Show to staff", R.drawable.ic_big, Ui.ACCENT) { hold() }, 12)
            keep = pictured("Save picture", R.drawable.ic_save) { store { say("Saved with your photos, in CanDo"); shelf() } }
            send = pictured("Share", R.drawable.ic_share) { store { uri ->
                shelf()
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = android.content.ClipData.newRawUri("", uri) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
            } }
            top.put(two(keep, send), 8); keep.isEnabled = !busy; send.isEnabled = !busy

            below.put(text("What the card says", 18f, bold = true))
            choices(CardLogic.SAYS.map { it.english to (it.id in st.says) }) { st.says = CardLogic.toggle(st.says, CardLogic.SAYS[it].id); show() }
            below.put(text("Food", 18f, bold = true), 20)
            val food = OrderActivity.WISHES.filter { it.second != OrderActivity.TOTAL }
            choices(food.map { it.first to (it.second in st.wishes) }) { val zh = food[it].second; st.wishes = if (zh in st.wishes) st.wishes - zh else st.wishes + zh; show() }
            below.put(text("An allergy card is not a guarantee. Kitchens share woks and oil.", 14f, Ui.MUTED), 8)
            below.put(text("Your own words", 18f, bold = true), 20)
            for (o in Tray.own.toList()) below.put(row(), 8).apply {
                addView(column().apply { put(text(o.second, 18f)); put(text(o.first, 14f, Ui.MUTED), 2) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(icon(R.drawable.ic_close, "Remove: ${o.first}") { Tray.own -= o; Tray.save(); show() }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
            }
            below.put(pictured("Add a sentence", R.drawable.ic_edit) { @Suppress("DEPRECATION") startActivityForResult(Intent(this@CardActivity, PhraseActivity::class.java).putExtra("card", true), OWN) }, 8)
        }
    }

    /** Two beside each other; a tick and a bright edge mean it is on the card. */
    private fun choices(all: List<Pair<String, Boolean>>, press: (Int) -> Unit) = with(ui) {
        all.mapIndexed { i, (s, on) -> button(if (on) "✓  $s" else s) { press(i) }.apply { if (on) paint(this, Ui.PANEL, 12, Ui.ACCENT); contentDescription = s + if (on) ", on the card" else ", not on the card" } }
            .chunked(2).forEach { below.put(if (it.size == 2) two(it[0], it[1]) else it[0], 8) }
    }

    private fun hold() = startActivity(Intent(this, CardShow::class.java))

    /** The cards made before, one tap from being held up. */
    private fun shelf() = Lens.grab.execute {
        val all = Saved.list(this).mapNotNull { u -> runCatching { u to contentResolver.loadThumbnail(u, Size(360, 640), null) }.getOrNull() }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            saved.removeAllViews()
            if (all.isNotEmpty()) with(ui) {
                saved.put(text("Ready to show", 18f, bold = true))
                saved.put(HorizontalScrollView(this@CardActivity).apply { isHorizontalScrollBarEnabled = false; addView(row().apply {
                    all.forEachIndexed { i, (u, b) -> addView(ImageView(context).apply {
                        setImageBitmap(b); scaleType = ImageView.ScaleType.CENTER_CROP; background = box(Ui.PANEL, 12); clipToOutline = true; contentDescription = "Saved card ${i + 1}"
                        setOnClickListener { startActivity(Intent(this@CardActivity, CardShow::class.java).setData(u)) }
                    }, LinearLayout.LayoutParams(dp(96), dp(170)).apply { marginEnd = dp(10) }) }
                }) }, 10)
            }
        }
    }

    private fun store(then: (Uri) -> Unit) {
        if (busy) return
        val sheet = sheet ?: return
        busy = true; keep.isEnabled = false; send.isEnabled = false
        Lens.grab.execute {
            val uri = runCatching { Saved.write(this, sheet.picture()) }.getOrNull()
            runOnUiThread { busy = false; if (isDestroyed) return@runOnUiThread; keep.isEnabled = true; send.isEnabled = true; if (uri == null) say("The picture could not be saved") else then(uri) }
        }
    }

    @Suppress("DEPRECATION")
    private fun pick() = startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PHOTOS)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        if (result != RESULT_OK || data == null) return
        if (code == OWN) { Tray.own += data.getStringExtra("en").orEmpty() to data.getStringExtra("zh").orEmpty(); Tray.save(); show() }
        if (code == PHOTOS) take(data.clipData?.let { c -> List(c.itemCount) { c.getItemAt(it).uri } } ?: listOfNotNull(data.data))
    }

    @Suppress("DEPRECATION")
    private fun shared(i: Intent) {
        if (i.action == Intent.ACTION_SEND) take(listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM)))
        if (i.action == Intent.ACTION_SEND_MULTIPLE) take(i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty())
    }

    private fun take(uris: List<Uri>) {
        val room = CardLogic.MOST - Tray.pics.size
        if (uris.size > room) say("A card holds ${CardLogic.MOST} pictures")
        for (u in uris.filterNotNull().take(room)) Lens.grab.execute { val b = Lens.decode(this, u); runOnUiThread { if (b == null) say("That picture could not be opened") else { Tray.add(b); if (!isDestroyed) show() } } }
    }

    private companion object { const val CAMERA = 1; const val PHOTOS = 2; const val OWN = 3 }
}

/** The card, small. A tap says which picture was meant, or -1 for the words. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
private class Preview(ctx: Context, private val sheet: Sheet, private val most: Int, private val tap: (Int) -> Unit) : View(ctx) {
    private var x0 = 0f; private var y0 = 0f
    init { contentDescription = "Your order card. Tap to show it."; isClickable = true; setOnClickListener { tap(sheet.under(x0 * sheet.w / width, y0 * sheet.w / width)) }; outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 14 * resources.displayMetrics.density) }; clipToOutline = true }
    override fun onMeasure(w: Int, h: Int) { val k = minOf(MeasureSpec.getSize(w) / sheet.w.toFloat(), most / sheet.h.toFloat()); setMeasuredDimension((sheet.w * k).toInt(), (sheet.h * k).toInt()) }
    override fun onTouchEvent(e: MotionEvent): Boolean { x0 = e.x; y0 = e.y; return super.onTouchEvent(e) }
    override fun onDraw(c: Canvas) { val k = width / sheet.w.toFloat(); c.scale(k, k); sheet.draw(c) }
}

/** The card over the whole screen, bright, to hold up. Two fingers look closer. */
class CardShow : Activity() {
    private val awake by lazy { Awake(this) }
    private val speaker by lazy { Speaker(this) }
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Tray.open(this); awake.touch()
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        val ui = Ui(this); val zoom = ZoomView(this); val uri = intent.data
        val bar = ui.row()
        fun add(b: Button) { bar.addView(b.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(0, ui.dp(56), 1f).apply { marginStart = ui.dp(5); marginEnd = ui.dp(5) }) }
        if (uri == null) {
            val sheet = Sheet(Tray.pics.toList(), Tray.look, Tray.words()); val words = Tray.words().joinToString("")
            zoom.show(sheet.w, sheet.h) { sheet.draw(it) }; zoom.contentDescription = words
            add(ui.icon(R.drawable.ic_sound, "Say it in Chinese", Ui.ACCENT) { speaker.say(words, true) })
        } else {
            zoom.contentDescription = "Saved order card"
            Lens.grab.execute { val b = Lens.decode(this, uri); runOnUiThread { if (isDestroyed) return@runOnUiThread; if (b == null) { Toast.makeText(this, "That picture is gone", Toast.LENGTH_SHORT).show(); finish() } else zoom.show(b.width, b.height) { it.drawBitmap(b, 0f, 0f, Pic.SMOOTH) } } }
            var sure = 0L
            add(ui.icon(R.drawable.ic_delete, "Delete this card") {
                val now = System.currentTimeMillis()
                if (now - sure > 3000) { sure = now; Toast.makeText(this, "Press again to delete this card", Toast.LENGTH_SHORT).show() }
                else if (runCatching { contentResolver.delete(uri, null, null) }.getOrDefault(0) > 0) finish() else Toast.makeText(this, "It could not be deleted", Toast.LENGTH_SHORT).show()
            })
        }
        add(ui.icon(R.drawable.ic_close, "Close") { finish() })
        setContentView(ui.column().apply { fitsSystemWindows = true; setBackgroundColor(Color.WHITE); addView(zoom, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(ui.dp(11), ui.dp(8), ui.dp(11), ui.dp(12)) }) })
    }
    override fun onStart() { super.onStart(); Front.enter(); Front.bare = true }
    override fun onStop() { super.onStop(); Front.bare = false; Front.leave(); speaker.hush(); awake.close() }
    override fun onDestroy() { speaker.close(); super.onDestroy() }
}

/** Something drawn, fitted, to zoom and move about in. */
@SuppressLint("ClickableViewAccessibility")
private class ZoomView(ctx: Context) : View(ctx) {
    private var w = 0; private var h = 0; private var paint: ((Canvas) -> Unit)? = null
    private var k = 1f; private var x = 0f; private var y = 0f
    private val fit get() = minOf(width / w.toFloat(), height / h.toFloat())
    private val two = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() { override fun onScale(d: ScaleGestureDetector): Boolean { by(d.scaleFactor, d.focusX, d.focusY); return true } })
    private val one = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean { x -= dx; y -= dy; settle(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { if (k > 1.05f) { k = 1f; settle() } else by(2.5f, e.x, e.y); return true }
    })
    fun show(w: Int, h: Int, paint: (Canvas) -> Unit) { this.w = w; this.h = h; this.paint = paint; k = 1f; if (width > 0) settle() }
    private fun by(f: Float, fx: Float, fy: Float) { val was = k; k = (k * f).coerceIn(1f, 6f); x = fx - (fx - x) * k / was; y = fy - (fy - y) * k / was; settle() }
    private fun settle() {
        if (w == 0) return
        val a = w * fit * k; val b = h * fit * k
        x = if (a <= width) (width - a) / 2 else x.coerceIn(width - a, 0f); y = if (b <= height) (height - b) / 2 else y.coerceIn(height - b, 0f); invalidate()
    }
    override fun onSizeChanged(a: Int, b: Int, c: Int, d: Int) = settle()
    override fun onTouchEvent(e: MotionEvent): Boolean { two.onTouchEvent(e); one.onTouchEvent(e); return true }
    override fun onDraw(c: Canvas) { val p = paint ?: return; c.translate(x, y); c.scale(fit * k, fit * k); p(c) }
}

/** One picture of the card: cut it to what matters, or circle what is meant. */
class PicActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Tray.open(this)
        val pic = Tray.pics.firstOrNull { it.id == intent.getLongExtra("id", 0) } ?: return finish()
        val ui = Ui(this)
        lateinit var crop: Button; lateinit var ring: Button; lateinit var undo: Button; lateinit var note: TextView; lateinit var early: Button; lateinit var late: Button
        lateinit var view: PicView
        fun paint() {
            ui.paint(crop, if (view.circling) Ui.RAISED else Ui.ACCENT); ui.paint(ring, if (view.circling) Ui.ACCENT else Ui.RAISED)
            ui.words(crop, "Crop", R.drawable.ic_crop); ui.words(ring, "Circle", R.drawable.ic_lasso) // the pictures take the new colour
            note.text = if (view.circling) "Draw around what you want, or tap it." else "Drag the corners to crop. Drag inside to move, pinch to zoom."
            undo.isEnabled = if (view.circling) pic.rings.isNotEmpty() else !pic.crop.contentEquals(floatArrayOf(0f, 0f, 1f, 1f))
            undo.text = if (view.circling) "Undo" else "Whole picture"
            val at = Tray.pics.indexOf(pic); early.isEnabled = at > 0; late.isEnabled = at in 0 until Tray.pics.size - 1
        }
        view = PicView(this, pic) { Tray.save(); paint() }
        with(ui) {
            crop = pictured("Crop", R.drawable.ic_crop) { view.circling = false; paint() }; ring = pictured("Circle", R.drawable.ic_lasso) { view.circling = true; paint() }
            undo = button("") { if (view.circling) pic.rings.removeLastOrNull() else pic.crop = floatArrayOf(0f, 0f, 1f, 1f); Tray.save(); view.invalidate(); paint() }
            fun move(by: Int) { val at = Tray.pics.indexOf(pic); if (at + by in Tray.pics.indices && at >= 0) { Tray.pics.removeAt(at); Tray.pics.add(at + by, pic); Tray.save(); Toast.makeText(this@PicActivity, "Picture ${at + by + 1} of ${Tray.pics.size}", Toast.LENGTH_SHORT).show(); paint() } }
            early = icon(R.drawable.ic_back, "Move it earlier") { move(-1) }; late = icon(R.drawable.ic_next, "Move it later") { move(1) }
            val gone = icon(R.drawable.ic_delete, "Remove this picture") { Tray.pics -= pic; Tray.save(); finish() }
            note = text("", 15f, Ui.MUTED).apply { gravity = Gravity.CENTER }
            val page = column().apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); setPadding(dp(16), dp(12), dp(16), dp(16)) }
            page.addView(FrameLayout(this@PicActivity).apply { addView(view) }, LinearLayout.LayoutParams(-1, 0, 1f))
            page.put(note, 8); page.put(two(crop, ring), 10)
            page.put(row().apply {
                addView(undo, LinearLayout.LayoutParams(0, dp(48), 1f))
                val tools = if (Tray.pics.size > 1) listOf(early, late, gone) else listOf(gone)
                for (b in tools) addView(b.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(52), dp(48)).apply { marginStart = dp(8) })
            }, 8)
            page.put(button("Done", Ui.ACCENT) { finish() }, 8)
            setContentView(page)
        }
        paint()
    }
    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave() }
}

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
private class PicView(ctx: Context, private val pic: Pic, private val changed: () -> Unit) : View(ctx) {
    var circling = false; set(v) { field = v; line = null; invalidate() }
    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var sides = 0; private var x0 = 0f; private var y0 = 0f; private var was = pic.crop
    private var line: MutableList<Float>? = null; private var pinched = false
    private val dim = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Ui.ACCENT; strokeCap = Paint.Cap.ROUND }
    private val two = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(g: ScaleGestureDetector): Boolean { pinched = true; line = null; return !circling }
        override fun onScale(g: ScaleGestureDetector): Boolean { pic.crop = CardLogic.zoom(pic.crop, g.scaleFactor); invalidate(); return true }
    })
    init { contentDescription = "The picture"; systemGestureExclusionRects = emptyList() }

    /** Where the whole picture would be. While circling only the cropped part is there, as large as fits. */
    private fun whole(): RectF {
        val m = if (circling) 4 * d else 20 * d; val c = if (circling) pic.crop else floatArrayOf(0f, 0f, 1f, 1f)
        val pw = (c[2] - c[0]) * pic.bitmap.width; val ph = (c[3] - c[1]) * pic.bitmap.height
        val k = minOf((width - 2 * m) / pw, (height - 2 * m) / ph); val l = (width - pw * k) / 2 - c[0] * pic.bitmap.width * k; val t = (height - ph * k) / 2 - c[1] * pic.bitmap.height * k
        return RectF(l, t, l + pic.bitmap.width * k, t + pic.bitmap.height * k)
    }
    private fun cut(r: RectF, c: FloatArray) = RectF(r.left + c[0] * r.width(), r.top + c[1] * r.height(), r.left + c[2] * r.width(), r.top + c[3] * r.height())

    override fun onSizeChanged(w: Int, h: Int, a: Int, b: Int) { systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, w, h)) }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        two.onTouchEvent(e)
        val r = whole(); val x = (e.x - r.left) / r.width(); val y = (e.y - r.top) / r.height()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pinched = false; x0 = e.x; y0 = e.y; was = pic.crop
                if (circling) line = mutableListOf(x, y) else sides = CardLogic.hold(pic.crop, x, y, 28 * d / r.width(), 28 * d / r.height()) }
            MotionEvent.ACTION_MOVE -> if (!pinched) { if (circling) line?.let { it += x; it += y } else pic.crop = CardLogic.drag(was, sides, (e.x - x0) / r.width(), (e.y - y0) / r.height()); invalidate() }
            MotionEvent.ACTION_UP -> {
                val l = line; line = null
                if (circling && l != null && !pinched) {
                    val far = (l.indices step 2).maxOf { hypot((l[it] - l[0]) * r.width(), (l[it + 1] - l[1]) * r.height()) }
                    val a = 34 * d / r.width(); val b = 20 * d / r.height()
                    pic.rings += if (far > 2 * slop) l.toFloatArray() else FloatArray(80) { val t = it / 2 * Math.PI / 20; if (it % 2 == 0) x0(r) + a * Math.cos(t).toFloat() else y0(r) + b * Math.sin(t).toFloat() }
                }
                invalidate(); changed()
            }
            MotionEvent.ACTION_CANCEL -> { line = null; if (!circling) pic.crop = was; invalidate() }
        }
        return true
    }
    private fun x0(r: RectF) = (x0 - r.left) / r.width()
    private fun y0(r: RectF) = (y0 - r.top) / r.height()

    override fun onDraw(c: Canvas) {
        val r = whole(); val box = cut(r, pic.crop)
        if (circling) { pic.draw(c, box, 3.5f * d); line?.let { Pic.ring(c, it.toFloatArray(), r.left, r.top, r.width(), r.height(), 3.5f * d, closed = false) }; return }
        c.drawBitmap(pic.bitmap, null, r, Pic.SMOOTH)
        c.save(); c.clipOutRect(box); c.drawRect(r, dim); c.restore()
        pic.draw(c, box, 3.5f * d)
        edge.strokeWidth = 2 * d; c.drawRect(box, edge)
        edge.strokeWidth = 6 * d; val s = minOf(22 * d, box.width() / 3, box.height() / 3)
        for ((x, sx) in listOf(box.left to s, box.right to -s)) for ((y, sy) in listOf(box.top to s, box.bottom to -s)) { c.drawLine(x, y, x + sx, y, edge); c.drawLine(x, y, x, y + sy, edge) }
    }
}
