package com.autodrive.phone.voice

import java.text.Normalizer
import java.util.Locale

/**
 * Maps common Italian spoken emoji names (e.g. "cuore giallo") to their Unicode emoji
 * characters (e.g. "💛") so voice playlist searches match emoji-titled playlists.
 */
object EmojiVoiceMapper {

    // Ordered longest-first at lookup time so multi-word phrases like "cuore giallo"
    // or "occhiali da sole" match before shorter words like "sole".
    private val italianEmojiEntries: List<Pair<String, String>> = listOf(
        "occhiali da sole" to "😎",
        "cuore arancione" to "🧡",
        "faccia felice" to "😊",
        "cuore giallo" to "💛",
        "cuore bianco" to "🤍",
        "cuore rosso" to "❤️",
        "cuore verde" to "💚",
        "cuore viola" to "💜",
        "cuore nero" to "🖤",
        "cuore blu" to "💙",
        "macchina" to "🚗",
        "palestra" to "💪",
        "teschio" to "💀",
        "fulmine" to "⚡",
        "sorriso" to "😊",
        "stella" to "⭐",
        "musica" to "🎵",
        "corona" to "👑",
        "fuoco" to "🔥",
        "cuore" to "❤️",
        "note" to "🎶",
        "auto" to "🚗",
        "sole" to "☀️",
        "luna" to "🌙",
    ).sortedByDescending { it.first.length }

    /**
     * Converts spoken Italian emoji phrases inside [rawQuery] to Unicode emojis.
     * Example: "cuore giallo" -> "💛", "mix fuoco 2025" -> "mix 🔥 2025".
     */
    fun mapItalianWordsToEmoji(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ""

        val decomposed = Normalizer.normalize(trimmed.lowercase(Locale.ITALIAN), Normalizer.Form.NFD)
        var working = decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("'", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        for ((phrase, emoji) in italianEmojiEntries) {
            val regex = Regex("""(?<!\p{L})${Regex.escape(phrase)}(?!\p{L})""")
            working = regex.replace(working, emoji)
        }

        return working.replace(Regex("\\s+"), " ").trim()
    }
}
