package com.example.ticketreader

import android.content.Context

enum class Acceleration { AUTO, NNAPI, CPU }

val DEFAULT_TICKET_VALUES = listOf(1, 2, 5, 10, 20, 30, 50)

data class AppSettings(
    val modelSize: Int = 416,
    val confidence: Float = 0.25f,
    val acceleration: Acceleration = Acceleration.AUTO,
    val showStats: Boolean = false,
    val keepScreenOn: Boolean = true,
    val ticketValues: List<Int> = DEFAULT_TICKET_VALUES
)

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val acceleration = runCatching {
            Acceleration.valueOf(prefs.getString(KEY_ACCELERATION, Acceleration.AUTO.name)!!)
        }.getOrDefault(Acceleration.AUTO)

        return AppSettings(
            modelSize = prefs.getInt(KEY_MODEL_SIZE, 416),
            confidence = prefs.getFloat(KEY_CONFIDENCE, 0.25f),
            acceleration = acceleration,
            showStats = prefs.getBoolean(KEY_SHOW_STATS, false),
            keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true),
            ticketValues = parseTicketValues(
                prefs.getString(KEY_TICKET_VALUES, null)
            ) ?: DEFAULT_TICKET_VALUES
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putInt(KEY_MODEL_SIZE, settings.modelSize)
            .putFloat(KEY_CONFIDENCE, settings.confidence)
            .putString(KEY_ACCELERATION, settings.acceleration.name)
            .putBoolean(KEY_SHOW_STATS, settings.showStats)
            .putBoolean(KEY_KEEP_SCREEN_ON, settings.keepScreenOn)
            .putString(KEY_TICKET_VALUES, settings.ticketValues.joinToString(","))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "ticket_reader_settings"
        private const val KEY_MODEL_SIZE = "model_size"
        private const val KEY_CONFIDENCE = "confidence"
        private const val KEY_ACCELERATION = "acceleration"
        private const val KEY_SHOW_STATS = "show_stats"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_TICKET_VALUES = "ticket_values"

        fun parseTicketValues(text: String?): List<Int>? {
            if (text.isNullOrBlank()) return null
            val tokens = text.split(',', ' ', '\n', ';')
                .map { it.trim().removePrefix("$") }
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            val values = tokens.map { token -> token.toIntOrNull() ?: return null }
            if (values.any { it <= 0 || it > 10000 }) return null
            val unique = values.distinct().sorted()
            return unique.takeIf { it.size in 1..21 }
        }

        fun modelAssetFor(size: Int): String = when (size) {
            416 -> "ticket_yolo11n_416.onnx"
            640 -> "ticket_yolo11n_640.onnx"
            else -> "ticket_yolo11n_320_int8.onnx"
        }
    }
}
