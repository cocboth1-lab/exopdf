package app.exopdf.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RecentFile(
    val uri: String,
    val name: String,
    val pages: Int,
    val size: Long,
    val opened: Long,
    val lastPage: Int,
    val starred: Boolean,
) {
    val thumbKey get() = Integer.toHexString(uri.hashCode())
}

/** Recent files, starred files, preferences and the saved signature. Local only. */
class Store(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("exopdf", Context.MODE_PRIVATE)

    var recents by mutableStateOf(loadRecents())
        private set
    var penOnly by mutableStateOf(prefs.getBoolean("penOnly", false))
    /** "system", "light" or "dark". */
    var appearance by mutableStateOf(prefs.getString("appearance", "system") ?: "system")
    /** True black backgrounds when Dark is showing (AMOLED screens). */
    var amoled by mutableStateOf(prefs.getBoolean("amoled", false))
        private set
    /** Read the text on scanned pages automatically when they are opened in Edit content. */
    var autoOcr by mutableStateOf(prefs.getBoolean("autoOcr", true))
        private set
    var signature by mutableStateOf(loadSignature())
        private set
    /** Stamps the user made: words in a colour, or a picture. */
    var stamps by mutableStateOf(loadStamps())
        private set

    private fun loadRecents(): List<RecentFile> = runCatching {
        val arr = JSONArray(prefs.getString("recents", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            RecentFile(o.getString("uri"), o.getString("name"), o.optInt("pages"), o.optLong("size"),
                o.optLong("opened"), o.optInt("lastPage"), o.optBoolean("starred"))
        }
    }.getOrDefault(emptyList())

    private fun saveRecents(list: List<RecentFile>) {
        recents = list.sortedByDescending { it.opened }.take(60)
        val arr = JSONArray()
        recents.forEach {
            arr.put(JSONObject().put("uri", it.uri).put("name", it.name).put("pages", it.pages).put("size", it.size)
                .put("opened", it.opened).put("lastPage", it.lastPage).put("starred", it.starred))
        }
        prefs.edit().putString("recents", arr.toString()).apply()
    }

    fun touch(uri: Uri, name: String, pages: Int, size: Long, lastPage: Int, thumb: Bitmap?) {
        val key = uri.toString()
        val old = recents.firstOrNull { it.uri == key }
        val entry = RecentFile(key, name, pages, size, System.currentTimeMillis(), lastPage, old?.starred ?: false)
        saveRecents(listOf(entry) + recents.filter { it.uri != key })
        if (thumb != null) runCatching {
            File(ctx.filesDir, "thumbs").mkdirs()
            thumbFile(entry).outputStream().use { thumb.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    fun setLastPage(uri: Uri, page: Int) {
        val key = uri.toString()
        saveRecents(recents.map { if (it.uri == key) it.copy(lastPage = page) else it })
    }

    fun toggleStar(r: RecentFile) = saveRecents(recents.map { if (it.uri == r.uri) it.copy(starred = !it.starred) else it })

    fun remove(r: RecentFile) {
        thumbFile(r).delete()
        saveRecents(recents.filter { it.uri != r.uri })
    }

    fun clearRecents() {
        File(ctx.filesDir, "thumbs").deleteRecursively()
        saveRecents(emptyList())
    }

    fun thumbFile(r: RecentFile) = File(File(ctx.filesDir, "thumbs"), r.thumbKey + ".png")

    fun updateAutoOcr(v: Boolean) {
        autoOcr = v
        prefs.edit().putBoolean("autoOcr", v).apply()
    }

    fun updateAppearance(v: String) {
        appearance = v
        prefs.edit().putString("appearance", v).apply()
    }

    /** eBook reading: text size in sp and paper colour. */
    var bookTextSize by mutableStateOf(prefs.getFloat("bookTextSize", 18f))
        private set
    var bookPaper by mutableStateOf(prefs.getString("bookPaper", "WHITE") ?: "WHITE")
        private set

    fun updateBookTextSize(v: Float) { bookTextSize = v; prefs.edit().putFloat("bookTextSize", v).apply() }
    fun updateBookPaper(v: String) { bookPaper = v; prefs.edit().putString("bookPaper", v).apply() }

    fun updateAmoled(v: Boolean) {
        amoled = v
        prefs.edit().putBoolean("amoled", v).apply()
    }

    fun updatePenOnly(v: Boolean) {
        penOnly = v
        prefs.edit().putBoolean("penOnly", v).apply()
    }

    private fun loadStamps(): List<SavedStamp> = runCatching {
        val arr = JSONArray(prefs.getString("stamps", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SavedStamp(o.getString("text"), o.optInt("color", 0xFF3346F0.toInt()), o.optString("image").ifEmpty { null }, o.optDouble("aspect", 1.0).toFloat())
        }
    }.getOrDefault(emptyList())

    private fun saveStamps(list: List<SavedStamp>) {
        stamps = list
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("text", it.text).put("color", it.color).put("image", it.imagePath ?: "").put("aspect", it.aspect.toDouble())) }
        prefs.edit().putString("stamps", arr.toString()).apply()
    }

    fun addStamp(s: SavedStamp) = saveStamps(stamps + s)

    fun removeStamp(s: SavedStamp) {
        s.imagePath?.let { File(it).delete() }
        saveStamps(stamps - s)
    }

    /** Signature strokes normalized to a box 1 wide and [Signature.aspect] tall. */
    private fun loadSignature(): Signature? = runCatching {
        val s = prefs.getString("signature", null) ?: return null
        val o = JSONObject(s)
        val strokes = o.getJSONArray("strokes")
        Signature(o.getDouble("aspect").toFloat(), (0 until strokes.length()).map { i ->
            val pts = strokes.getJSONArray(i)
            (0 until pts.length() / 2).map { k -> pts.getDouble(2 * k).toFloat() to pts.getDouble(2 * k + 1).toFloat() }
        })
    }.getOrNull()

    fun saveSignature(sig: Signature?) {
        signature = sig
        if (sig == null) { prefs.edit().remove("signature").apply(); return }
        val strokes = JSONArray()
        sig.strokes.forEach { s -> val a = JSONArray(); s.forEach { (x, y) -> a.put(x.toDouble()); a.put(y.toDouble()) }; strokes.put(a) }
        prefs.edit().putString("signature", JSONObject().put("aspect", sig.aspect.toDouble()).put("strokes", strokes).toString()).apply()
    }

    companion object {
        @Volatile private var instance: Store? = null
        fun get(ctx: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(ctx.applicationContext).also { instance = it }
        }
    }
}

data class SavedStamp(val text: String, val color: Int, val imagePath: String? = null, val aspect: Float = 1f)

val StampPresets = listOf(
    SavedStamp("APPROVED", 0xFF2F9E44.toInt()), SavedStamp("REJECTED", 0xFFE03131.toInt()), SavedStamp("DRAFT", 0xFF3346F0.toInt()),
    SavedStamp("CONFIDENTIAL", 0xFFE03131.toInt()), SavedStamp("FINAL", 0xFF2F9E44.toInt()), SavedStamp("REVIEWED", 0xFF3346F0.toInt()),
    SavedStamp("RECEIVED", 0xFF7048E8.toInt()), SavedStamp("PAID", 0xFF2F9E44.toInt()), SavedStamp("VOID", 0xFFE03131.toInt()),
    SavedStamp("SIGN HERE", 0xFFF08C00.toInt()),
)

data class Signature(val aspect: Float, val strokes: List<List<Pair<Float, Float>>>)

fun Context.displayName(uri: Uri): String = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Document.pdf"

fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000 -> String.format("%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes B"
}
