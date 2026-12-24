package dev.screenlens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
    private val db = object : SQLiteOpenHelper(ctx, "cache.db", null, 1) {
        override fun onCreate(d: SQLiteDatabase) = d.execSQL("CREATE TABLE t(zh TEXT PRIMARY KEY, en TEXT NOT NULL)")
        override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) = Unit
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
    var dailyCap: Int get() = prefs.getInt("cap", 200_000); set(v) = prefs.edit().putInt("cap", v).apply()

    /** Multiplies every text size in the app and the labels. */
    var textScale: Float get() = prefs.getFloat("size", 1f); set(v) = prefs.edit().putFloat("size", v).apply()
    var talkAi: Boolean get() = prefs.getBoolean("natural", true); set(v) = prefs.edit().putBoolean("natural", v).apply()
    var stay: String get() = secret("stay"); set(v) = putSecret("stay", v)
    /** Chinese sentences ticked on the order card. */
    var wishes: Set<String> get() = prefs.getStringSet("wish", emptySet())!!.toSet(); set(v) = prefs.edit().putStringSet("wish", v).apply()

    val tokensToday: Int get() = if (prefs.getString("day", "") == today()) prefs.getInt("tok", 0) else 0

    @Synchronized fun spend(tokens: Int) {
        prefs.edit().putInt("tok", tokensToday + tokens).putString("day", today()).apply()
    }

    fun cached(key: String): String? =
        db.readableDatabase.rawQuery("SELECT en FROM t WHERE zh=?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun cache(key: String, en: String) {
        db.writableDatabase.insertWithOnConflict("t", null,
            ContentValues().apply { put("zh", key); put("en", en) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearCache() { db.writableDatabase.delete("t", null, null) }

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
