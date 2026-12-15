package com.offerpk.musicdownloader.playback

/** 5-band equalizer presets, levels in millibels per band. */
object EqualizerPresets {
    val BAND_LABELS = listOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")

    val PRESETS: Map<String, List<Int>> = linkedMapOf(
        "Normal" to listOf(0, 0, 0, 0, 0),
        "Bass Boost" to listOf(800, 600, 200, 0, 0),
        "Club / Desi Beat" to listOf(900, 500, 0, 400, 700),
        "Pop" to listOf(200, 400, 600, 400, 200),
        "Rock" to listOf(700, 300, -200, 400, 800),
        "Vocal" to listOf(-300, 200, 800, 600, 200),
        "Custom" to listOf(0, 0, 0, 0, 0),
    )

    fun levelsFor(preset: String, customCsv: String): List<Int> {
        if (preset == "Custom") {
            val parsed = customCsv.split(",").mapNotNull { it.trim().toIntOrNull() }
            if (parsed.size == 5) return parsed.map { it.coerceIn(-1500, 1500) }
        }
        return PRESETS[preset] ?: PRESETS.getValue("Normal")
    }
}
