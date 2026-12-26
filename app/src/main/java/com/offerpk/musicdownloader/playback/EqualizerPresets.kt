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
        // Gentle smile: warm low end and a little air on top,
        // middle left near natural so instruments keep their
        // own voice (v3.76).
        "Classical" to listOf(400, 300, 100, 200, 400),
        "Custom" to listOf(0, 0, 0, 0, 0),
    )

    /**
     * Levels to apply for [preset]. Custom always means the user's
     * own saved curve (repaired by [AudioFxPolicy.parseCustomBands]
     * if damaged); an unknown preset name falls back to Normal
     * instead of leaving the UI with no chip selected.
     */
    fun levelsFor(preset: String, customCsv: String): List<Int> =
        when (val normalized = AudioFxPolicy.normalizePreset(preset)) {
            "Custom" -> AudioFxPolicy.parseCustomBands(customCsv)
            else -> PRESETS.getValue(normalized)
        }
}
