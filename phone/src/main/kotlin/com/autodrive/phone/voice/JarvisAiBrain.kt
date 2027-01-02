package com.autodrive.phone.voice

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

@Serializable
data class JarvisAiAction(
    val intent: String = "",
    val destination: String? = null,
    val city: String? = null,
    val query: String? = null,
    val enable: Boolean? = null,
    val mediaAction: String? = null,
    val volumeAction: String? = null,
    val volumeValue: Int? = null,
    val isPercent: Boolean? = null,
    val contact: String? = null,
    val message: String? = null,
    val replyText: String? = null,
)

/**
 * 3-Level Hybrid Voice Brain for Jarvis on `:phone`:
 * - Level 1 (0 ms Local Fast-Path, always priority): short unambiguous commands (volume, pause/stop/resume,
 *   next/prev track, stop navigation, open/close karaoke) with zero network latency.
 * - Level 2 (Gemini 3.5 Flash primary, 3.6 Flash fallback over cellular 4G/5G): natural language understanding,
 *   ASR error correction for Italian/international artists & places, and concise in-car Q&A (`ANSWER_TTS`).
 * - Level 3 (Automatic Offline Fallback): extended local Italian parser whenever the Gemini API key is
 *   missing, offline, or times out.
 */
class JarvisAiBrain(
    context: Context,
    private val preferences: PhonePreferences,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val jsonParser = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun resolve(rawTranscript: String): JarvisAiAction? {
        val trimmed = rawTranscript.trim()
        if (trimmed.isBlank()) return null

        val norm = normalizeVoiceText(trimmed)
        if (norm.isBlank()) return null

        // Level 1: 0 ms Local Fast-Path (always priority)
        parseFastPathLocal(norm)?.let { return it }

        // Level 2: Gemini 3.5 Flash Mini-AI (with 3.6 Flash fallback on 404/429/5xx, only if API key configured)
        val apiKey = runCatching { preferences.settings.first().geminiApiKey.trim() }.getOrDefault("")
        if (apiKey.isNotBlank()) {
            queryGeminiFlash(trimmed, apiKey)?.let { action ->
                if (action.intent.isNotBlank()) {
                    return action
                }
            }
        }

        // Level 3: Automatic Offline Fallback (extended local parser)
        return parseLocalExtended(norm)
    }

    /**
     * Level 1: Instant 0 ms local recognition for short, unambiguous driving commands.
     */
    private fun parseFastPathLocal(norm: String): JarvisAiAction? {
        // Volume commands
        parseLocalVolumeAction(norm)?.let { return it }

        // Pause / Stop music
        if (norm == "pausa" ||
            norm == "stop" ||
            norm.contains("metti in pausa") ||
            norm.contains("ferma musica") ||
            norm.contains("ferma la musica") ||
            norm.contains("stop musica")
        ) {
            return JarvisAiAction(intent = INTENT_MEDIA_CONTROL, mediaAction = "PAUSE")
        }

        // Resume / Play music
        if (norm == "riprendi" ||
            norm == "play" ||
            norm == "riprendi musica" ||
            norm == "riprendi la musica" ||
            norm == "fai ripartire la musica"
        ) {
            return JarvisAiAction(intent = INTENT_MEDIA_CONTROL, mediaAction = "RESUME")
        }

        // Next track
        if (norm == "avanti" ||
            norm == "salta" ||
            norm.contains("prossima canzone") ||
            norm.contains("cambia canzone") ||
            norm.contains("canzone successiva") ||
            norm.contains("brano successivo") ||
            norm.contains("salta canzone") ||
            norm.contains("salta brano")
        ) {
            return JarvisAiAction(intent = INTENT_MEDIA_CONTROL, mediaAction = "NEXT")
        }

        // Previous track
        if (norm == "indietro" ||
            norm == "ricomincia" ||
            norm.contains("canzone precedente") ||
            norm.contains("torna indietro") ||
            norm.contains("brano precedente") ||
            norm.contains("ricomincia canzone") ||
            norm.contains("ricomincia brano")
        ) {
            return JarvisAiAction(intent = INTENT_MEDIA_CONTROL, mediaAction = "PREV")
        }

        // Stop navigation
        if (norm.contains("ferma navigazione") ||
            norm.contains("ferma la navigazione") ||
            norm.contains("ferma navigatore") ||
            norm.contains("ferma il navigatore") ||
            norm.contains("stop navigazione") ||
            norm.contains("stop navigatore") ||
            norm.contains("interrompi navigazione") ||
            norm.contains("interrompi la navigazione") ||
            norm.contains("annulla percorso") ||
            norm.contains("annulla il percorso") ||
            norm.contains("annulla navigazione") ||
            norm.contains("annulla la navigazione") ||
            norm.contains("chiudi navigazione") ||
            norm.contains("chiudi la navigazione") ||
            norm.contains("chiudi navigatore") ||
            norm.contains("rimuovi destinazione")
        ) {
            return JarvisAiAction(intent = INTENT_STOP_NAVIGATION)
        }

        // Karaoke mode ON/OFF
        parseLocalKaraoke(norm)?.let { enable ->
            return JarvisAiAction(intent = INTENT_KARAOKE_MODE, enable = enable)
        }

        return null
    }

    /**
     * Level 2: Gemini 3.5 Flash over cellular 4G/5G with strict JSON response schema.
     * Automatically falls back to Gemini 3.6 Flash on HTTP 404, 429, or 5xx.
     */
    private suspend fun queryGeminiFlash(rawTranscript: String, apiKey: String): JarvisAiAction? {
        val (cellularNet, releaseCallback) = acquireCellularNetwork()
        try {
            val client = buildCellularHttpClient(cellularNet)
            val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
            val payload = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT_IT)),
                    ),
                )
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", rawTranscript))),
                    ),
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.1)
                        .put("responseMimeType", "application/json")
                        .put("maxOutputTokens", 256),
                )
            }
            val requestBodyJson = payload.toString()

            val models = listOf(PRIMARY_GEMINI_MODEL, FALLBACK_GEMINI_MODEL)
            var responseBody: String? = null

            for ((index, model) in models.withIndex()) {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$encodedKey"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "AutoDriveApp/1.0")
                    .post(requestBodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                val (code, bodyOrErr) = client.newCall(request).execute().use { response ->
                    val text = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    response.code to text
                }

                if (code in 200..299) {
                    responseBody = bodyOrErr
                    break
                }

                val errSnippet = bodyOrErr.take(200)
                val shouldFallback = index == 0 && (code == 404 || code == 429 || code in 500..599)
                DiagnosticLogger.logError(
                    "JARVIS_AI",
                    "Gemini ($model) HTTP $code${if (shouldFallback) " -> fallback su $FALLBACK_GEMINI_MODEL" else ""}: $errSnippet",
                )
                if (!shouldFallback) {
                    return null
                }
            }

            val validBody = responseBody ?: return null
            val root = JSONObject(validBody)
            val candidates = root.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                DiagnosticLogger.logError("JARVIS_AI", "Risposta Gemini senza candidates")
                return null
            }
            val parts = candidates.getJSONObject(0)
                .optJSONObject("content")
                ?.optJSONArray("parts")
            val rawJsonText = extractJsonPartText(parts)
            if (rawJsonText.isBlank()) {
                DiagnosticLogger.logError("JARVIS_AI", "Testo JSON vuoto da Gemini")
                return null
            }

            val cleanedJson = stripMarkdownCodeFences(rawJsonText)
            return runCatching {
                jsonParser.decodeFromString(JarvisAiAction.serializer(), cleanedJson)
            }.onFailure { err ->
                DiagnosticLogger.logError("JARVIS_AI", "Errore parsing JSON Gemini", err)
            }.getOrNull()
        } catch (t: Throwable) {
            DiagnosticLogger.logError("JARVIS_AI", "Errore rete/timeout Gemini Flash", t)
            return null
        } finally {
            releaseCallback()
        }
    }

    private fun extractJsonPartText(parts: JSONArray?): String {
        if (parts == null || parts.length() == 0) return ""
        // Prefer non-thought text parts for Gemini 3 compatibility.
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val text = part.optString("text", "").trim()
            if (text.isNotBlank()) return text
        }
        return parts.optJSONObject(0)?.optString("text", "")?.trim().orEmpty()
    }

    /**
     * Level 3: Offline extended local parser fallback (used if API key is missing, offline, or timeout).
     */
    private fun parseLocalExtended(norm: String): JarvisAiAction? {
        // Weather
        extractLocalWeatherCity(norm)?.let { cityOpt ->
            return JarvisAiAction(
                intent = INTENT_WEATHER,
                city = cityOpt.takeIf { it.isNotBlank() },
            )
        }

        // Distance & ETA info without starting navigation
        extractLocalDistanceDestination(norm)?.let { dest ->
            return JarvisAiAction(
                intent = INTENT_DISTANCE_INFO,
                destination = dest,
            )
        }

        // Share ETA on WhatsApp
        extractLocalShareEtaContact(norm)?.let { contact ->
            return JarvisAiAction(
                intent = INTENT_SHARE_ETA,
                contact = contact,
            )
        }

        // Search POI along route
        extractLocalAlongRoutePoi(norm)?.let { category ->
            return JarvisAiAction(
                intent = INTENT_SEARCH_POI,
                query = category,
            )
        }

        // WhatsApp message
        extractLocalWhatsApp(norm)?.let { (contact, msg) ->
            return JarvisAiAction(
                intent = INTENT_WHATSAPP,
                contact = contact,
                message = msg,
            )
        }

        // Direct phone call
        extractLocalCallContact(norm)?.let { contact ->
            return JarvisAiAction(
                intent = INTENT_CALL,
                contact = contact,
            )
        }

        // Playlist playback
        extractLocalPlaylistQuery(norm)?.let { playlist ->
            return JarvisAiAction(
                intent = INTENT_PLAY_PLAYLIST,
                query = playlist,
            )
        }

        // Music search
        extractLocalMusicSearchQuery(norm)?.let { query ->
            return JarvisAiAction(
                intent = INTENT_PLAY_MUSIC,
                query = query,
            )
        }

        // Navigation
        extractLocalNavigateDestination(norm)?.let { dest ->
            return JarvisAiAction(
                intent = INTENT_NAVIGATE,
                destination = dest,
            )
        }

        return null
    }

    private fun parseLocalVolumeAction(norm: String): JarvisAiAction? {
        val setMatch = Regex("""(?:volume|imposta\s+volume|metti\s+(?:il\s+)?volume)\s+(?:a|al)?\s*(\d{1,3})\s*(percento|per\s+cento|%)?""")
            .find(norm)
        if (setMatch != null) {
            val number = setMatch.groupValues[1].toIntOrNull()
            if (number != null) {
                val isPercent = setMatch.groupValues[2].isNotBlank() || norm.contains("percento") || norm.contains("%")
                return JarvisAiAction(
                    intent = INTENT_VOLUME,
                    volumeAction = "SET",
                    volumeValue = number,
                    isPercent = isPercent,
                )
            }
        }
        if (norm.contains("volume al massimo") || norm.contains("volume massimo") || norm.contains("al massimo il volume")) {
            return JarvisAiAction(intent = INTENT_VOLUME, volumeAction = "MAX")
        }
        if (norm == "muta" || norm == "silenzia" || norm.contains("togli l audio") || norm.contains("togli audio") || norm.contains("metti muto")) {
            return JarvisAiAction(intent = INTENT_VOLUME, volumeAction = "MUTE")
        }
        if (norm.contains("riattiva l audio") || norm.contains("riattiva audio") || norm.contains("togli il muto") || norm.contains("togli muto")) {
            return JarvisAiAction(intent = INTENT_VOLUME, volumeAction = "UNMUTE")
        }
        if (norm.contains("alza il volume") || norm.contains("alza volume") || norm.contains("alza un po il volume") ||
            norm.contains("volume su") || norm == "piu alto"
        ) {
            return JarvisAiAction(intent = INTENT_VOLUME, volumeAction = "UP")
        }
        if (norm.contains("abbassa il volume") || norm.contains("abbassa volume") ||
            norm.contains("volume giu") || norm == "meno alto"
        ) {
            return JarvisAiAction(intent = INTENT_VOLUME, volumeAction = "DOWN")
        }
        return null
    }

    private fun parseLocalKaraoke(norm: String): Boolean? {
        if (norm.contains("chiudi karaoke") ||
            norm.contains("chiudi il karaoke") ||
            norm.contains("esci da karaoke") ||
            norm.contains("esci dal karaoke") ||
            norm.contains("disattiva karaoke") ||
            norm.contains("disattiva il karaoke") ||
            norm.contains("stop karaoke") ||
            norm.contains("chiudi i testi") ||
            norm.contains("chiudi testi")
        ) {
            return false
        }
        if (norm == "karaoke" ||
            norm.contains("modalita karaoke") ||
            norm.contains("apri karaoke") ||
            norm.contains("apri il karaoke") ||
            norm.contains("avvia karaoke") ||
            norm.contains("avvia il karaoke") ||
            norm.contains("metti karaoke") ||
            norm.contains("metti il karaoke") ||
            norm.contains("attiva karaoke") ||
            norm.contains("attiva il karaoke") ||
            norm.contains("testi a schermo intero") ||
            norm.contains("testo a schermo intero")
        ) {
            return true
        }
        return null
    }

    private fun extractLocalWeatherCity(norm: String): String? {
        val cityMatch = Regex(
            """(?:che tempo fa|com e il tempo|come e il tempo|meteo|previsioni(?: del tempo)?|piove)\s+(?:oggi\s+)?(?:a|ad|in|su|nel|nella|nello)\s+(.+)""",
        ).find(norm)
        if (cityMatch != null) {
            return cityMatch.groupValues[1]
                .replace(Regex("""\b(oggi|adesso|ora|qui|fuori|stasera|domani)\b"""), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
        if (Regex("""(?:che tempo fa|com e il tempo|come e il tempo|meteo|previsioni(?: del tempo)?|piove)\b""").containsMatchIn(norm)) {
            return ""
        }
        return null
    }

    private fun extractLocalDistanceDestination(norm: String): String? {
        val patterns = listOf(
            Regex("""quanto\s+manca\s+(?:per\s+arrivare\s+)?(?:a|ad|al|alla|allo|per)\s+(.+)"""),
            Regex("""quanto\s+dista\s+(?:da\s+qui\s+)?(.+)"""),
            Regex("""quanti\s+(?:chilometri|km)\s+(?:ci\s+sono\s+|mancano\s+)?(?:per|a|ad|fino\s+a|da\s+qui\s+a)\s+(.+)"""),
            Regex("""quanto\s+tempo\s+(?:ci\s+vuole|serve|impiego|ci\s+metto)\s+(?:per\s+arrivare\s+|per\s+andare\s+)?(?:a|ad|per)\s+(.+)"""),
            Regex("""distanza\s+(?:per|da\s+qui\s+a|fino\s+a|a|ad)\s+(.+)"""),
        )
        for (regex in patterns) {
            val match = regex.find(norm)
            if (match != null) {
                val dest = match.groupValues[1]
                    .replace(Regex("""^(?:arrivare\s+a\s+|andare\s+a\s+|il\s+|la\s+|lo\s+|l\s+)"""), "")
                    .trim()
                if (dest.length >= 2) return dest
            }
        }
        return null
    }

    private fun extractLocalPlaylistQuery(norm: String): String? {
        val prefixes = listOf(
            "fai partire la playlist ",
            "fai partire playlist ",
            "riproduci la playlist ",
            "riproduci playlist ",
            "metti la playlist ",
            "metti playlist ",
            "avvia la playlist ",
            "avvia playlist ",
            "cerca la playlist ",
            "cerca playlist ",
            "playlist ",
        )
        for (prefix in prefixes) {
            val idx = norm.indexOf(prefix)
            if (idx >= 0) {
                val name = norm.substring(idx + prefix.length).trim()
                if (name.isNotEmpty()) return name
            }
        }
        return null
    }

    private fun extractLocalMusicSearchQuery(norm: String): String? {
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
            val idx = norm.indexOf(prefix)
            if (idx >= 0) {
                val query = norm.substring(idx + prefix.length).trim()
                if (query.isNotEmpty() &&
                    query != "in pausa" &&
                    query != "mi piace" &&
                    query != "muto" &&
                    !query.startsWith("il volume") &&
                    !query.startsWith("volume")
                ) {
                    return query
                }
            }
        }
        return null
    }

    private fun extractLocalCallContact(norm: String): String? {
        val prefixes = listOf("fai una chiamata a ", "telefona a ", "chiama ")
        for (prefix in prefixes) {
            if (norm.startsWith(prefix)) {
                val contact = norm.removePrefix(prefix).trim()
                if (contact.isNotEmpty()) return contact
            }
        }
        return null
    }

    private fun extractLocalWhatsApp(norm: String): Pair<String, String>? {
        val regex = Regex("""(?:manda un messaggio|invia un messaggio|scrivi)\s+(?:su whatsapp\s+)?a\s+([a-z0-9\s]{2,25}?)\s+(?:su whatsapp\s+)?(?:che|dicendo|:)?\s*(.+)""")
        val m = regex.find(norm) ?: return null
        val contact = m.groupValues[1].trim()
        val msg = m.groupValues[2].trim()
        return if (contact.isNotBlank() && msg.isNotBlank()) contact to msg else null
    }

    private fun extractLocalShareEtaContact(norm: String): String? {
        val regex = Regex("""(?:manda|invia)\s+(?:l\s+)?(?:orario di arrivo|eta)\s+a\s+(.+)""")
        val m = regex.find(norm) ?: return null
        return m.groupValues[1].trim().takeIf { it.isNotBlank() }
    }

    private fun extractLocalAlongRoutePoi(norm: String): String? {
        if (norm.contains("lungo il percorso") || norm.contains("lungo la rotta") || norm.contains("vicino")) {
            return when {
                norm.contains("benzinaio") || norm.contains("distributore") || norm.contains("carburante") -> "benzinaio"
                norm.contains("area di servizio") || norm.contains("autogrill") -> "area di servizio"
                norm.contains("parcheggio") -> "parcheggio"
                else -> null
            }
        }
        return null
    }

    private fun extractLocalNavigateDestination(norm: String): String? {
        val prefixes = listOf(
            "portami a ",
            "portami al ",
            "portami alla ",
            "portami in ",
            "naviga verso ",
            "naviga a ",
            "vai a ",
            "vai al ",
            "vai alla ",
            "vai in ",
        )
        for (prefix in prefixes) {
            if (norm.startsWith(prefix)) {
                val dest = norm.removePrefix(prefix).trim()
                if (dest.isNotEmpty()) return dest
            }
        }
        return null
    }

    private fun stripMarkdownCodeFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutStart = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed.removePrefix("```")
        return withoutStart.removeSuffix("```").trim()
    }

    private fun normalizeVoiceText(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(Locale.ITALIAN), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("'", " ")
            .replace(Regex("[^a-z0-9%\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private suspend fun acquireCellularNetwork(): Pair<Network?, () -> Unit> {
        resolveCellularNetwork()?.let { existing ->
            return existing to {}
        }

        val deferred = CompletableDeferred<Network?>()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!deferred.isCompleted) deferred.complete(network)
            }

            override fun onUnavailable() {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }

        val registered = runCatching {
            connectivityManager.requestNetwork(request, callback, 2_500)
            true
        }.getOrDefault(false)

        if (!registered) return null to {}

        val acquired = withTimeoutOrNull(2_700L) { deferred.await() }
        if (acquired == null) {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
            return null to {}
        }
        return acquired to {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveCellularNetwork(): Network? {
        connector.getCellularNetwork()?.let { return it }
        return runCatching {
            connectivityManager.allNetworks.firstOrNull { network ->
                val caps = connectivityManager.getNetworkCapabilities(network)
                caps != null &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrNull()
    }

    private fun buildCellularHttpClient(cellularNetwork: Network?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        if (cellularNetwork != null) {
            builder.socketFactory(cellularNetwork.socketFactory)
            builder.dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        cellularNetwork.getAllByName(hostname).toList()
                },
            )
        }
        return builder.build()
    }

    companion object {
        const val INTENT_NAVIGATE = "NAVIGATE"
        const val INTENT_STOP_NAVIGATION = "STOP_NAVIGATION"
        const val INTENT_DISTANCE_INFO = "DISTANCE_INFO"
        const val INTENT_WEATHER = "WEATHER"
        const val INTENT_KARAOKE_MODE = "KARAOKE_MODE"
        const val INTENT_PLAY_MUSIC = "PLAY_MUSIC"
        const val INTENT_PLAY_PLAYLIST = "PLAY_PLAYLIST"
        const val INTENT_MEDIA_CONTROL = "MEDIA_CONTROL"
        const val INTENT_VOLUME = "VOLUME"
        const val INTENT_CALL = "CALL"
        const val INTENT_WHATSAPP = "WHATSAPP"
        const val INTENT_SHARE_ETA = "SHARE_ETA"
        const val INTENT_SEARCH_POI = "SEARCH_POI"
        const val INTENT_ANSWER_TTS = "ANSWER_TTS"

        private const val PRIMARY_GEMINI_MODEL = "gemini-3.5-flash"
        private const val FALLBACK_GEMINI_MODEL = "gemini-3.6-flash"
        private const val CONNECT_TIMEOUT_SEC: Long = 4L
        private const val READ_TIMEOUT_SEC: Long = 6L

        private val SYSTEM_PROMPT_IT = """
            Sei Jarvis, assistente vocale per auto in italiano.
            Analizza la trascrizione vocale dell'utente e rispondi SEMPRE e SOLO con un singolo oggetto JSON valido.
            Regole:
            1. Correggi errori di trascrizione ASR e parole attaccate, soprattutto artisti rap/pop italiani e internazionali (es. "kid yuri"/"kidyugi"->"Kid Yugi", "geo lier"->"Geolier", "luce" in contesto musicale->"Luchè", "lazza", "sfera ebbasta", "tedua", "shiva", "tony boy") e nomi di città italiane.
            2. Capisci il linguaggio naturale (es. "piove oggi?"->WEATHER, "quanto ci metto ad andare al mare a Schiavonea?"->DISTANCE_INFO con destination="Schiavonea", "togli il navigatore"->STOP_NAVIGATION, "metti il testo grande per cantare"->KARAOKE_MODE enable=true, "fammi sentire qualcosa di Kid Yuri"->PLAY_MUSIC query="Kid Yugi").
            3. Schema JSON rigido (usa null per i campi non usati):
            {"intent":"NAVIGATE|STOP_NAVIGATION|DISTANCE_INFO|WEATHER|KARAOKE_MODE|PLAY_MUSIC|PLAY_PLAYLIST|MEDIA_CONTROL|VOLUME|CALL|WHATSAPP|SHARE_ETA|SEARCH_POI|ANSWER_TTS","destination":null,"city":null,"query":null,"enable":null,"mediaAction":"NEXT|PREV|PAUSE|RESUME|null","volumeAction":"UP|DOWN|SET|MAX|MUTE|UNMUTE|null","volumeValue":null,"isPercent":false,"contact":null,"message":null,"replyText":null}
            4. Se è una domanda di cultura generale o conversazionale (es. "quanti abitanti ha Roma?", "chi ha vinto l'ultimo scudetto?"), usa intent="ANSWER_TTS" con replyText in italiano di MASSIMO 2 frasi brevi e chiare per la guida.
        """.trimIndent()
    }
}
