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

    data class CallContact(
        val contactName: String,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class SendWhatsApp(
        val recipientName: String,
        val messageText: String,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class VoiceNavigateInstant(
        val destination: String,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class SearchPoiAlongRoute(
        val category: String,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class ShareEtaWhatsApp(
        val recipientName: String,
        override val spokenConfirmation: String,
    ) : VoiceIntent

    data class VolumeHandledByPhone(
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

        // 00. Share ETA on WhatsApp ("manda l'orario di arrivo a [nome]", "invia ETA a [nome]", "avvisa [nome] a che ora arrivo")
        extractShareEtaRecipient(text)?.let { recipient ->
            return VoiceIntent.ShareEtaWhatsApp(
                recipientName = recipient,
                spokenConfirmation = "Invio l'orario di arrivo a $recipient",
            )
        }

        // 00b. Search POI along route ("cerca un benzinaio lungo il percorso", "trova un parcheggio vicino", "area di servizio lungo la rotta")
        extractAlongRoutePoiCategory(text)?.let { category ->
            return VoiceIntent.SearchPoiAlongRoute(
                category = category,
                spokenConfirmation = "Cerco $category lungo il percorso",
            )
        }

        // 0a. Direct WhatsApp voice messaging ("manda un messaggio a [nome] su whatsapp [testo]", "scrivi a [nome] ...", etc.)
        extractWhatsAppMessage(text)?.let { (recipient, body) ->
            return VoiceIntent.SendWhatsApp(
                recipientName = recipient,
                messageText = body,
                spokenConfirmation = "Invio messaggio a $recipient",
            )
        }

        // 0b. Direct phone call to contact ("chiama [nome]", "telefona a [nome]", "fai una chiamata a [nome]")
        extractCallContact(text)?.let { contact ->
            return VoiceIntent.CallContact(
                contactName = contact,
                spokenConfirmation = "Chiamo $contact",
            )
        }

        // 1. Navigation stop commands (check before generic media/nav commands)
        if (text.contains("rimuovi destinazione") ||
            text.contains("annulla navigazione") ||
            text.contains("annulla la navigazione") ||
            text.contains("annulla percorso") ||
            text.contains("annulla il percorso") ||
            text.contains("ferma navigazione") ||
            text.contains("ferma la navigazione") ||
            text.contains("ferma navigatore") ||
            text.contains("ferma il navigatore") ||
            text.contains("stop navigazione") ||
            text.contains("stop navigatore") ||
            text.contains("interrompi navigazione") ||
            text.contains("interrompi la navigazione") ||
            text.contains("chiudi navigazione") ||
            text.contains("chiudi la navigazione") ||
            text.contains("chiudi navigatore")
        ) {
            return VoiceIntent.Navigation(
                command = AutoMessage.NavCommand(action = NavAction.STOP_NAVIGATION),
                spokenConfirmation = "Navigazione annullata",
            )
        }

        // 1b. Karaoke mode ON/OFF (handled by :phone via VoiceKaraokeCommand -> :headunit UI)
        if (text.contains("chiudi karaoke") ||
            text.contains("chiudi il karaoke") ||
            text.contains("esci da karaoke") ||
            text.contains("esci dal karaoke") ||
            text.contains("disattiva karaoke") ||
            text.contains("disattiva il karaoke") ||
            text.contains("stop karaoke") ||
            text.contains("chiudi i testi") ||
            text.contains("chiudi testi")
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Karaoke chiuso")
        }
        if (text == "karaoke" ||
            text.contains("modalita karaoke") ||
            text.contains("apri karaoke") ||
            text.contains("apri il karaoke") ||
            text.contains("avvia karaoke") ||
            text.contains("avvia il karaoke") ||
            text.contains("metti karaoke") ||
            text.contains("metti il karaoke") ||
            text.contains("attiva karaoke") ||
            text.contains("attiva il karaoke") ||
            text.contains("testi a schermo intero") ||
            text.contains("testo a schermo intero")
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Modalità Karaoke attivata")
        }

        // 1c. Weather queries (handled by :phone via Open-Meteo + PhoneTtsManager)
        if (text.contains("che tempo fa") ||
            text.contains("com e il tempo") ||
            text.contains("come e il tempo") ||
            text.contains("meteo") ||
            text.contains("previsioni") ||
            Regex("""\bpiove\b""").containsMatchIn(text)
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Controllo il meteo...")
        }

        // 1d. Distance & ETA queries without starting navigation (handled by :phone via TomTom/OSRM + PhoneTtsManager)
        if (text.contains("quanto manca") ||
            text.contains("quanto dista") ||
            text.contains("quanti chilometri") ||
            text.contains("quanti km") ||
            text.contains("quanto tempo ci vuole") ||
            text.contains("quanto tempo serve") ||
            text.contains("quanto tempo impiego") ||
            text.contains("quanto tempo ci metto") ||
            Regex("""\bdistanza\s+(?:per|da\s+qui\s+a|fino\s+a|a|ad)\b""").containsMatchIn(text)
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Calcolo distanza e tempo...")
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

        // 3. Free-form destination navigation (instant geocode + route push from :phone)
        extractDestination(text)?.let { destination ->
            return VoiceIntent.VoiceNavigateInstant(
                destination = destination,
                spokenConfirmation = "Calcolo percorso verso $destination",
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

        if (text.contains("alza volume") || text.contains("alza il volume") ||
            text.contains("alza un po") || text.contains("volume su") || text == "piu alto"
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Volume alzato")
        }

        if (text.contains("abbassa volume") || text.contains("abbassa il volume") ||
            text.contains("volume giu") || text == "meno alto"
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Volume abbassato")
        }

        if (text.contains("volume al massimo") || text.contains("volume massimo")) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Volume al massimo")
        }

        if (text == "muta" || text == "silenzia" || text.contains("togli l audio") || text.contains("togli l'audio")) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Audio disattivato")
        }

        if (text.contains("riattiva l audio") || text.contains("riattiva l'audio") || text.contains("togli il muto")) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Audio riattivato")
        }

        if (Regex("""(?:volume|imposta volume|metti il volume)\s+(?:a|al)\s+\d+""").containsMatchIn(text)) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Volume aggiornato")
        }

        if (text == "avanti" ||
            text == "salta" ||
            text.contains("prossima") ||
            text.contains("cambia canzone") ||
            text.contains("canzone successiva") ||
            text.contains("brano successivo") ||
            text.contains("salta canzone") ||
            text.contains("salta brano")
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Brano successivo")
        }

        if (text == "indietro" ||
            text == "ricomincia" ||
            text.contains("precedente") ||
            text.contains("torna indietro") ||
            text.contains("ricomincia canzone") ||
            text.contains("ricomincia brano")
        ) {
            return VoiceIntent.VolumeHandledByPhone(spokenConfirmation = "Brano precedente")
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

        // 5. Music search & play ("metti [canzone]", "riproduci [canzone]", "fai partire [canzone]", "cerca canzone [titolo]")
        extractMusicQuery(text)?.let { songQuery ->
            return VoiceIntent.VolumeHandledByPhone(
                spokenConfirmation = "Riproduco $songQuery",
            )
        }

        return VoiceIntent.Unknown(rawTranscript)
    }

    private fun extractMusicQuery(normalized: String): String? {
        val prefixes = listOf(
            "cerca la canzone ",
            "cerca canzone ",
            "fai partire la canzone ",
            "fai partire il brano ",
            "fai partire ",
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

    private fun extractShareEtaRecipient(normalized: String): String? {
        val prefixPatterns = listOf(
            "manda l orario di arrivo a ",
            "manda orario di arrivo a ",
            "invia l orario di arrivo a ",
            "invia orario di arrivo a ",
            "condividi l orario di arrivo con ",
            "condividi orario di arrivo con ",
            "manda eta a ",
            "invia eta a ",
            "condividi eta con ",
        )
        for (prefix in prefixPatterns) {
            if (normalized.startsWith(prefix)) {
                val target = normalized.removePrefix(prefix).removeSuffix(" su whatsapp").trim()
                if (target.isNotEmpty()) return target
            }
        }
        // "avvisa [nome] a che ora arrivo" / "di a [nome] a che ora arrivo"
        val avvisaRegex = Regex("""^(?:avvisa|di a|dillo a)\s+(.+?)\s+(?:a che ora arrivo|quando arrivo|dell orario di arrivo)$""")
        avvisaRegex.find(normalized)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        return null
    }

    private fun extractAlongRoutePoiCategory(normalized: String): String? {
        val mentionsRouteOrNearby = normalized.contains("lungo il percorso") ||
            normalized.contains("lungo la rotta") ||
            normalized.contains("lungo la strada") ||
            normalized.contains("vicino") ||
            normalized.contains("cerca") ||
            normalized.contains("trova")
        if (!mentionsRouteOrNearby) return null
        return when {
            normalized.contains("area di servizio") || normalized.contains("autogrill") -> "Area di servizio"
            normalized.contains("benzinaio") || normalized.contains("distributore") || normalized.contains("carburante") -> "Benzinaio"
            normalized.contains("parcheggio") -> "Parcheggio"
            else -> null
        }
    }

    private fun extractCallContact(normalized: String): String? {
        val prefixes = listOf(
            "fai una chiamata a ",
            "fai una chiamata al ",
            "fai una chiamata alla ",
            "telefona a ",
            "telefona al ",
            "telefona alla ",
            "telefona ",
            "chiama a ",
            "chiama ",
        )
        for (prefix in prefixes) {
            if (normalized.startsWith(prefix)) {
                val target = normalized.removePrefix(prefix).trim()
                if (target.isNotEmpty()) return target
            }
        }
        return null
    }

    private fun extractWhatsAppMessage(normalized: String): Pair<String, String>? {
        val prefixes = listOf(
            "manda un messaggio su whatsapp a ",
            "invia un messaggio su whatsapp a ",
            "manda messaggio su whatsapp a ",
            "invia messaggio su whatsapp a ",
            "scrivi su whatsapp a ",
            "manda un messaggio a ",
            "invia un messaggio a ",
            "manda messaggio a ",
            "invia messaggio a ",
            "scrivi un messaggio a ",
            "scrivi messaggio a ",
            "scrivi a ",
        )
        val matchedPrefix = prefixes.firstOrNull { normalized.startsWith(it) } ?: return null
        val remainder = normalized.removePrefix(matchedPrefix).trim()
        if (remainder.isEmpty()) return null

        // Pattern A: "[nome] su whatsapp [testo]"
        val waIdx = remainder.indexOf(" su whatsapp ")
        if (waIdx > 0) {
            val name = remainder.substring(0, waIdx).trim()
            val body = stripMessageFiller(remainder.substring(waIdx + " su whatsapp ".length).trim())
            if (name.isNotEmpty() && body.isNotEmpty()) return name to body
        }

        // Pattern B: "[nome] dicendo [testo]" or "[nome] che [testo]"
        for (sep in listOf(" dicendo ", " con testo ", " testo ", " che ")) {
            val sepIdx = remainder.indexOf(sep)
            if (sepIdx > 0) {
                val name = remainder.substring(0, sepIdx).trim()
                val body = remainder.substring(sepIdx + sep.length).trim()
                if (name.isNotEmpty() && body.isNotEmpty()) return name to body
            }
        }

        // Pattern C: "[nome] [testo...]" (first token = recipient name, rest = message text)
        val firstSpace = remainder.indexOf(' ')
        if (firstSpace > 0) {
            val name = remainder.substring(0, firstSpace).trim()
            val body = stripMessageFiller(remainder.substring(firstSpace + 1).trim())
            if (name.isNotEmpty() && body.isNotEmpty()) return name to body
        }
        return null
    }

    private fun stripMessageFiller(raw: String): String {
        val fillers = listOf("dicendo ", "che ", "testo ")
        for (f in fillers) {
            if (raw.startsWith(f) && raw.length > f.length) {
                return raw.removePrefix(f).trim()
            }
        }
        return raw
    }

    private fun extractDestination(normalized: String): String? {
        val prefixes = listOf(
            "indicazioni per ",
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
            "vai alla ",
            "vai allo ",
            "vai al ",
            "vai in ",
            "vai a ",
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
