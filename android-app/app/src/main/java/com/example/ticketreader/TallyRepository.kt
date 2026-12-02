package com.example.ticketreader

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class TallyEntry(
    val number: String,
    val value: Int,
    val at: Long,
    val photoPath: String? = null
)

class TallyRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val entries = ArrayList<TallyEntry>()
    private val photoDir = File(appContext.filesDir, PHOTO_DIR_NAME).apply { mkdirs() }

    init {
        load()
    }

    @Synchronized
    fun savePhoto(bitmap: Bitmap): String? {
        val file = File(photoDir, "ticket_${System.currentTimeMillis()}_${System.nanoTime()}.jpg")
        return try {
            FileOutputStream(file).use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream)) {
                    "JPEG compression failed"
                }
            }
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Could not save ticket photo", e)
            file.delete()
            null
        }
    }

    @Synchronized
    fun add(number: String, value: Int, photoPath: String?): TallyEntry {
        val entry = TallyEntry(number, value, System.currentTimeMillis(), photoPath)
        entries.add(entry)
        persist()
        return entry
    }

    @Synchronized
    fun removeLast(): TallyEntry? {
        if (entries.isEmpty()) return null
        val removed = entries.removeAt(entries.lastIndex)
        deletePhoto(removed.photoPath)
        persist()
        return removed
    }

    @Synchronized
    fun reset() {
        entries.forEach { deletePhoto(it.photoPath) }
        entries.clear()
        prefs.edit().remove(KEY_ENTRIES).apply()
    }

    @Synchronized
    fun count(): Int = entries.size

    @Synchronized
    fun rollTotal(): Long = entries.sumOf { entry ->
        (entry.number.toLongOrNull() ?: 0L) * entry.value
    }

    @Synchronized
    fun countFor(number: String): Int = entries.count { it.number == number }

    @Synchronized
    fun entries(): List<TallyEntry> = entries.toList()

    private fun load() {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val number = obj.optString("number")
                val value = obj.optInt("value", -1)
                val at = obj.optLong("at", 0L)
                val photoPath = obj.optString("photoPath").takeIf { it.isNotBlank() }
                if (number.isNotEmpty() && value > 0) {
                    entries.add(TallyEntry(number, value, at, photoPath))
                }
            }
        }.onFailure {
            entries.clear()
        }
    }

    private fun persist() {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject()
                    .put("number", entry.number)
                    .put("value", entry.value)
                    .put("at", entry.at)
                    .put("photoPath", entry.photoPath ?: "")
            )
        }
        prefs.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    private fun deletePhoto(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val file = File(path)
            if (file.canonicalPath.startsWith(photoDir.canonicalPath)) {
                file.delete()
            }
        }.onFailure {
            Log.w(TAG, "Could not delete ticket photo", it)
        }
    }

    companion object {
        private const val TAG = "TallyRepository"
        private const val PREFS_NAME = "ticket_reader_tally"
        private const val KEY_ENTRIES = "entries"
        private const val PHOTO_DIR_NAME = "ticket_photos"
    }
}
