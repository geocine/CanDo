package dev.screenlens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Settings, keys (encrypted by the Android Keystore), the token budget and the translation cache. */
class Store(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("lens", Context.MODE_PRIVATE)
    private val db = object : SQLiteOpenHelper(ctx, "cache.db", null, 3) {
        override fun onCreate(d: SQLiteDatabase) = d.execSQL("CREATE TABLE t(zh TEXT PRIMARY KEY, en TEXT NOT NULL, src INTEGER NOT NULL DEFAULT 1)")
        override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) {
            // Labels the AI made one by one, without seeing the page. Sentences and corrections stay.
            if (a == 2) d.execSQL("DELETE FROM t WHERE src=1 AND zh NOT LIKE '%>en:%' AND zh NOT LIKE '%>zh:%'")
            if (a < 2) {
            d.execSQL("ALTER TABLE t ADD COLUMN src INTEGER NOT NULL DEFAULT 1")
            d.execSQL("DELETE FROM t WHERE zh LIKE '%{%'") // older versions could fit a number where it does not belong, like 19:00 AM
        } }
    }

    var deepseekKey: String get() = secret("ds"); set(v) = putSecret("ds", v)
    var relayToken: String get() = secret("rt"); set(v) = putSecret("rt", v)
    var relayUrl: String
        get() = prefs.getString("ru", "")!!
        set(v) = prefs.edit().putString("ru", v.trim().trimEnd('/')).apply()
    /** "auto" = every route, in the order [Llm] sets; or "home" / "direct" only. */
    var route: String get() = prefs.getString("route", "auto")!!; set(v) = prefs.edit().putString("route", v).apply()
    var geminiFirst: Boolean get() = prefs.getBoolean("gem1", false); set(v) = prefs.edit().putBoolean("gem1", v).apply()
    var autoImprove: Boolean get() = prefs.getBoolean("auto", false); set(v) = prefs.edit().putBoolean("auto", v).apply()
    /** Nothing goes to an AI on the internet; the one on this phone answers. */
    var phoneOnly: Boolean get() = prefs.getBoolean("phone", false); set(v) = prefs.edit().putBoolean("phone", v).apply()
    /** What the reader chose: none by DeepSeek, and by this phone only while Gemini cannot be reached. Ask [geminiOnly] whether that is so now. */
    var wantGemini: Boolean get() = prefs.getBoolean("gemOnly", false); set(v) = prefs.edit().putBoolean("gemOnly", v).apply()
    /** Gemini is reached through the home PC only. */
    val geminiOnly get() = wantGemini && !phoneOnly && relayUrl.isNotEmpty() && relayToken.isNotEmpty()
    var dailyCap: Int get() = prefs.getInt("cap", 200_000); set(v) = prefs.edit().putInt("cap", v).apply()

    /** Multiplies every text size in the app and the labels. */
    var textScale: Float get() = prefs.getFloat("size", 1f); set(v) = prefs.edit().putFloat("size", v).apply()
    var talkAi: Boolean get() = prefs.getBoolean("natural", true); set(v) = prefs.edit().putBoolean("natural", v).apply()
    /** Who listens in Talk: not asked yet, Gemini, or only this phone. */
    var hearing: Int get() = prefs.getInt("hearing", 0); set(v) = prefs.edit().putInt("hearing", v).apply()
    /** The reader has had a conversation, so Talk explains itself no more. */
    var talked: Boolean get() = prefs.getBoolean("talked", false); set(v) = prefs.edit().putBoolean("talked", v).apply()
    /** What holding the bubble offers, in order. */
    var wheel: List<Act> get() = WheelLogic.read(prefs.getString("wheel", "")!!); set(v) = prefs.edit().putString("wheel", WheelLogic.write(v)).apply()
    /** Talk says each translation by itself. Otherwise it waits for the speaker to be pressed. */
    var aloud: Boolean get() = prefs.getBoolean("aloud", false); set(v) = prefs.edit().putBoolean("aloud", v).apply()
    /** Talk: seconds of quiet after which somebody is done speaking. 0: only when the button is pressed. */
    var patience: Int get() = prefs.getInt("patience", 4); set(v) = prefs.edit().putInt("patience", v).apply()
    /** The same in milliseconds. Nobody is listened to for ever. */
    val pause get() = if (patience > 0) patience * 1000L else 60_000L
    /** In Talk, the reader's own messages show their English, not only the Chinese. */
    var english: Boolean get() = prefs.getBoolean("english", false); set(v) = prefs.edit().putBoolean("english", v).apply()
    /** In Talk, the other person's turn starts by itself. */
    var turns: Boolean get() = prefs.getBoolean("turns", false); set(v) = prefs.edit().putBoolean("turns", v).apply()
    var trip: Boolean get() = prefs.getBoolean("trip", false); set(v) = prefs.edit().putBoolean("trip", v).apply()
    /** Trip notes keep where they were made. */
    var pins: Boolean get() = prefs.getBoolean("pins", false); set(v) = prefs.edit().putBoolean("pins", v).apply()
    /** Stops are saved while the reader moves about. */
    var track: Boolean get() = prefs.getBoolean("track", false); set(v) = prefs.edit().putBoolean("track", v).apply()
    /** When that last worked, or 0 while it is off. */
    var tracked: Long get() = prefs.getLong("tracked", 0); set(v) = prefs.edit().putLong("tracked", v).apply()
    /** Positions may go to Google for their address, and places to the AI with a question about the trip. */
    var placeNames: Boolean get() = prefs.getBoolean("names", false); set(v) = prefs.edit().putBoolean("names", v).apply()
    /** Recordings are turned into English while they are made. */
    var liveTape: Boolean get() = prefs.getBoolean("live", true); set(v) = prefs.edit().putBoolean("live", v).apply()
    /** The recorder listens to what this phone plays, not to the microphone. */
    var phoneSound: Boolean get() = prefs.getBoolean("inside", false); set(v) = prefs.edit().putBoolean("inside", v).apply()
    /** How far above the bottom the English over other apps stands, as a share of the screen. */
    var captionAt: Float get() = prefs.getFloat("caption", .14f); set(v) = prefs.edit().putFloat("caption", v).apply()
    /** The reader's own currency, the last bank rates as they came, when that was, and a rate they typed: "SGD=5.1". */
    var home: String get() = prefs.getString("home", "SGD")!!; set(v) = prefs.edit().putString("home", v).apply()
    var rates: String get() = prefs.getString("rates", "")!!; set(v) = prefs.edit().putString("rates", v).apply()
    var rateAt: Long get() = prefs.getLong("rateAt", 0); set(v) = prefs.edit().putLong("rateAt", v).apply()
    var rateTried: Long get() = prefs.getLong("rateTried", 0); set(v) = prefs.edit().putLong("rateTried", v).apply()
    var ownRate: String get() = prefs.getString("ownRate", "")!!; set(v) = prefs.edit().putString("ownRate", v).apply()
    /** The reader's own phrases, see [Bank]. */
    var bank: String get() = prefs.getString("bank", "")!!; set(v) = prefs.edit().putString("bank", v).apply()
    var stay: String get() = secret("stay"); set(v) = putSecret("stay", v)
    /** Chinese sentences ticked on the order card. */
    /** What the order card says; see [CardLogic.SAYS]. */
    var says: Set<String> get() = prefs.getStringSet("says", CardLogic.FIRST)!!.toSet(); set(v) = prefs.edit().putStringSet("says", v).apply()
    var wishes: Set<String> get() = prefs.getStringSet("wish", emptySet())!!.toSet(); set(v) = prefs.edit().putStringSet("wish", v).apply()

    val tokensToday: Int get() = if (prefs.getString("day", "") == today()) prefs.getInt("tok", 0) else 0

    @Synchronized fun spend(tokens: Int) {
        prefs.edit().putInt("tok", tokensToday + tokens).putString("day", today()).apply()
    }

    /** [from]: whose translation will do. A correction beats the AI, and the AI beats the phone. */
    fun cached(key: String, from: IntRange = AI..FIXED): String? =
        try { db.readableDatabase.rawQuery("SELECT en FROM t WHERE zh=? AND src BETWEEN ${from.first} AND ${from.last}", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null } } catch (e: SQLiteException) { null } // no room left on the phone

    @Synchronized fun cache(key: String, en: String, from: Int) = try { keep(key, en, from) } catch (e: SQLiteException) { }
    private fun keep(key: String, en: String, from: Int) {
        if (cached(key, from + 1..FIXED) != null) return // something better is there
        db.writableDatabase.insertWithOnConflict("t", null,
            ContentValues().apply { put("zh", key); put("en", en); put("src", from) }, SQLiteDatabase.CONFLICT_REPLACE)
        if (from == PHONE && ++added % 500 == 0) db.writableDatabase.execSQL("DELETE FROM t WHERE src=$PHONE AND rowid NOT IN (SELECT rowid FROM t WHERE src=$PHONE ORDER BY rowid DESC LIMIT 20000)")
    }
    private var added = 0

    @Synchronized fun drop(key: String) { db.writableDatabase.delete("t", "zh=?", arrayOf(key)) }
    fun clearCache() { db.writableDatabase.run { delete("t", null, null); runCatching { execSQL("VACUUM") } } }

    /** How many translations are kept, and the space they take in KB. */
    fun cacheSize(): Pair<Int, Long> = db.readableDatabase.run {
        rawQuery("SELECT COUNT(*) FROM t", null).use { it.moveToFirst(); it.getInt(0) } to
            java.io.File(path).length() / 1024
    }

    companion object { const val GEMINI = 1; const val HERE = 2 // who listens
        const val PHONE = 0; const val AI = 1; const val FIXED = 2 }

    private fun today() = LocalDate.now().toString()

    private fun aes(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("lens", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("lens", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun putSecret(name: String, value: String) {
        if (value.isBlank()) { prefs.edit().remove(name).apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes()) }
        val out = c.iv + c.doFinal(value.trim().toByteArray())
        prefs.edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    private fun secret(name: String): String = runCatching {
        val raw = Base64.decode(prefs.getString(name, null) ?: return "", Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, raw, 0, 12)) }
        String(c.doFinal(raw, 12, raw.size - 12))
    }.getOrDefault("")
}
