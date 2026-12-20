package com.autodrive.headunit.voice

import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.MediaAction
import com.autodrive.protocol.NavAction
import com.autodrive.protocol.PlaceCategory
import java.text.Normalizer
import java.util.Locale

sealed interface VoiceIntent {
    val spokenConfirmation: String

    data class Media(
        val command: AutoMessage.MediaCommand,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class NavigateFavorite(
        val category: PlaceCategory,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class Navigation(
        val command: AutoMessage.NavCommand,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class PlayMusicQuery(
        val query: String,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class Unknown(
        val rawTranscript: String,
        override val spokenConfirmation: String = "Non ho capito il comando",
    ) : VoiceIntent
}

object VoiceCommandParser {

    private val wakeWords = listOf(
        "ehi giarvis",
        "hey giarvis",
        "ei giarvis",
        "ehi jarvis",
        "hey jarvis",
        "ei jarvis",
    )

    fun containsWakeWord(transcript: String): Boolean {
        val normalized = normalize(transcript)
        return wakeWords.any { normalized.contains(it) }
    }

    fun stripWakeWord(transcript: String): String {
        var result = normalize(transcript)
        for (wake in wakeWords) {
            if (result.startsWith(wake)) {
                result = result.removePrefix(wake).trim()
                break
            }
            val idx = result.indexOf(wake)
            if (idx >= 0) {
                result = result.substring(idx + wake.length).trim()
                break
            }
        }
        return result
    }

    fun parse(rawTranscript: String): VoiceIntent {
        val text = stripWakeWord(rawTranscript)
        if (text.isBlank()) {
            return VoiceIntent.Unknown(rawTranscript)
        }

        // 1. Navigation stop commands (check before generic media/nav commands)
        if (text.contains("rimuovi destinazione") ||
            text.contains("annulla navigazione") ||
            text.contains("ferma navigatore") ||
            text.contains("interrompi navigazione")
        ) {
            return VoiceIntent.Navigation(
                command = AutoMessage.NavCommand(action = NavAction.STOP_NAVIGATION),
                spokenConfirmation = "Navigazione annullata",
            )
        }

        // 2. Navigation favorite shortcuts (HOME / WORK)
        if (text == "portami a casa" || text == "vai a casa" ||
            text.contains("portami a casa") || text.contains("vai a casa")
        ) {
            return VoiceIntent.NavigateFavorite(
                category = PlaceCategory.HOME,
                spokenConfirmation = "Avvio navigazione verso casa",
            )
        }

        if (text == "portami al lavoro" || text == "vai al lavoro" ||
            text.contains("portami al lavoro") || text.contains("vai al lavoro") ||
            text.contains("portami a lavoro") || text.contains("vai a lavoro")
        ) {
            return VoiceIntent.NavigateFavorite(
                category = PlaceCategory.WORK,
                spokenConfirmation = "Avvio navigazione verso il lavoro",
            )
        }

        // 3. Free-form destination navigation / search
        extractDestination(text)?.let { destination ->
            return VoiceIntent.Navigation(
                command = AutoMessage.NavCommand(
                    action = NavAction.START_NAVIGATION,
                    query = destination,
                    label = destination,
                ),
                spokenConfirmation = "Navigazione verso $destination",
            )
        }

        // 4. Media commands
        if (text.contains("aggiungi ai preferiti") ||
            text.contains("metti mi piace") ||
            text.contains("salva canzone") ||
            text.contains("salva brano")
        ) {
            return VoiceIntent.Media(
                command = AutoMessage.MediaCommand(action = MediaAction.TOGGLE_FAVORITE),
                spokenConfirmation = "Canzone aggiunta ai preferiti",
            )
        }

        if (text.contains("alza volume") || text.contains("alza il volume")) {
            return VoiceIntent.Media(
                command = AutoMessage.MediaCommand(action = MediaAction.VOLUME_UP),
                spokenConfirmation = "Volume alzato",
            )
        }

        if (text.contains("abbassa volume") || text.contains("abbassa il volume")) {
            return VoiceIntent.Media(
                command = AutoMessage.MediaCommand(action = MediaAction.VOLUME_DOWN),
                spokenConfirmation = "Volume abbassato",
            )
        }

        if (text == "avanti" ||
            text.contains("prossima") ||
            text.contains("cambia canzone") ||
            text.contains("canzone successiva") ||
            text.contains("brano successivo")
        ) {
            return VoiceIntent.Media(
                command = AutoMessage.MediaCommand(action = MediaAction.NEXT),
                spokenConfirmation = "Brano successivo",
            )
        }

        if (text == "indietro" ||
            text.contains("precedente") ||
            text.contains("torna indietro")
        ) {
            return VoiceIntent.Media(
                command = AutoMessage.MediaCommand(action = MediaAction.PREV),
                spokenConfirmation = "Brano precedente",
            )
        }

        if (text == "pausa" ||
            text == "play" ||
            text == "riprendi" ||
            text.contains("ferma musica") ||
            text.contains("metti in pausa") ||
            text.contains("riprendi musica") ||
            text.contains("avvia musica")
        ) {
            return VoiceIntent.Media(
                command = AutoMessage.MediaCommand(action = MediaAction.PLAY_PAUSE),
                spokenConfirmation = "Riproduzione aggiornata",
            )
        }

        // 5. Music search & play ("metti [canzone]", "riproduci [canzone]", "suona [canzone]")
        extractMusicQuery(text)?.let { songQuery ->
            return VoiceIntent.PlayMusicQuery(
                query = songQuery,
                spokenConfirmation = "Riproduco $songQuery",
            )
        }

        return VoiceIntent.Unknown(rawTranscript)
    }

    private fun extractMusicQuery(normalized: String): String? {
        val prefixes = listOf(
            "metti la canzone ",
            "riproduci la canzone ",
            "metti il brano ",
            "riproduci il brano ",
            "metti su ",
            "riproduci ",
            "suona ",
            "metti ",
        )
        for (prefix in prefixes) {
            val idx = normalized.indexOf(prefix)
            if (idx >= 0) {
                val query = normalized.substring(idx + prefix.length).trim()
                if (query.isNotEmpty() && query != "in pausa" && query != "mi piace") {
                    return query
                }
            }
        }
        return null
    }

    private fun extractDestination(normalized: String): String? {
        val prefixes = listOf(
            "naviga verso ",
            "portami verso ",
            "portami alla ",
            "portami allo ",
            "portami all ",
            "portami al ",
            "portami ai ",
            "portami agli ",
            "portami alle ",
            "portami in ",
            "portami a ",
            "vai verso ",
            "cerca ",
        )
        for (prefix in prefixes) {
            val idx = normalized.indexOf(prefix)
            if (idx >= 0) {
                val dest = normalized.substring(idx + prefix.length).trim()
                if (dest.isNotEmpty()) return dest
            }
        }
        return null
    }

    internal fun normalize(input: String): String {
        val lower = input.lowercase(Locale.ITALIAN)
        val decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD)
        val withoutAccents = decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return withoutAccents
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
