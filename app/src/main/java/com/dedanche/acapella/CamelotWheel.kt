package com.dedanche.acapella

object CamelotWheel {
    private val keyToCamelot = mapOf(
        "G#m" to "1A", "D#m" to "2A", "A#m" to "3A", "Fm" to "4A",
        "Cm" to "5A", "Gm" to "6A", "Dm" to "7A", "Am" to "8A",
        "Em" to "9A", "Bm" to "10A", "F#m" to "11A", "C#m" to "12A",
        "B" to "1B", "F#" to "2B", "C#" to "3B", "G#" to "4B",
        "D#" to "5B", "A#" to "6B", "F" to "7B", "C" to "8B",
        "G" to "9B", "D" to "10B", "A" to "11B", "E" to "12B"
    )

    fun codeFor(key: String?): String? {
        if (key.isNullOrBlank() || key == "N/A") return null
        return keyToCamelot[key.trim()]
    }

    fun formatBadge(key: String?): String? {
        if (key.isNullOrBlank() || key == "N/A") return null
        val trimmed = key.trim()
        val code = keyToCamelot[trimmed]
        return if (code != null) "$trimmed / $code" else trimmed
    }
}
