package com.autodrive.phone.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.LyricLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.text.Normalizer
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Multi-provider Metrolist-style lyrics engine on `:phone` (100% free, no API keys):
 * 1. Aggressive YouTube Music / Metrolist metadata normalization ("- Topic", "VEVO", "Official",
 *    primary artist extraction, noise brackets & repeated artist prefix removal).
 * 2. Cascade pipeline over `cellularNetwork` (6s timeout per provider):
 *    a) LRCLIB `/api/get` (full artist, then primaryArtist fallback)
 *    b) LRCLIB `/api/search` ranked by title/artist similarity & duration within +-8s
 *    c) KuGou synced LRC fallback (`/search` -> `/download` Base64 LRC)
 *    d) Final plain-text fallback (LRCLIB `plainLyrics` or `api.lyrics.ovh`)
 * 3. In-memory LRU cache (last 30 tracks) — NEVER caches empty or network-failed results.
 */
class LyricsRepository(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<String, AutoMessage.MediaLyricsState>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, AutoMessage.MediaLyricsState>?,
        ): Boolean = size > MAX_CACHE_ENTRIES
    }

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): AutoMessage.MediaLyricsState = withContext(Dispatchers.IO) {
        val trackKey = "$artist|$title"
        synchronized(cacheLock) {
            lruCache[trackKey]?.let { return@withContext it }
        }

        val cleanArtist = cleanArtistName(artist)
        val primaryArtist = extractPrimaryArtist(cleanArtist)
        val cleanTitle = cleanTrackTitle(title, cleanArtist, primaryArtist)
        if (cleanTitle.isBlank()) {
            return@withContext AutoMessage.MediaLyricsState(
                trackKey = trackKey,
                isSynced = false,
                lines = emptyList(),
                plainText = null,
            )
        }

        val client = buildCellularHttpClient()
        val durationSec = (durationMs / 1_000L).takeIf { it > 0L }

        var syncedLines: List<LyricLine> = emptyList()
        var plainFallback: String? = null

        // Provider 1: LRCLIB /api/get (try full cleaned artist, then primaryArtist if different)
        val artistAttempts = buildList {
            if (cleanArtist.isNotBlank()) add(cleanArtist)
            if (primaryArtist.isNotBlank() && !primaryArtist.equals(cleanArtist, ignoreCase = true)) {
                add(primaryArtist)
            }
        }
        for (artistAttempt in artistAttempts) {
            val (synced, plain) = queryLrcLibGet(client, artistAttempt, cleanTitle, durationSec)
            if (!synced.isNullOrBlank()) {
                val parsed = parseLrc(synced)
                if (parsed.isNotEmpty()) {
                    syncedLines = parsed
                    if (plainFallback.isNullOrBlank()) plainFallback = plain
                    break
                }
            }
            if (plainFallback.isNullOrBlank() && !plain.isNullOrBlank()) {
                plainFallback = plain
            }
        }

        // Provider 2: LRCLIB /api/search with similarity + duration (+-8s) ranking
        if (syncedLines.isEmpty()) {
            val (synced, plain) = queryLrcLibSearch(client, primaryArtist, cleanTitle, durationSec)
            if (!synced.isNullOrBlank()) {
                val parsed = parseLrc(synced)
                if (parsed.isNotEmpty()) {
                    syncedLines = parsed
                }
            }
            if (plainFallback.isNullOrBlank() && !plain.isNullOrBlank()) {
                plainFallback = plain
            }
        }

        // Provider 3: KuGou free synced LRC fallback (like Metrolist)
        if (syncedLines.isEmpty()) {
            val kugouLrc = queryKuGouSyncedLrc(client, primaryArtist, cleanTitle, durationMs)
            if (!kugouLrc.isNullOrBlank()) {
                val parsed = parseLrc(kugouLrc)
                if (parsed.isNotEmpty()) {
                    syncedLines = parsed
                }
            }
        }

        // Provider 4: Final plain-text fallback via api.lyrics.ovh if still nothing
        if (syncedLines.isEmpty() && plainFallback.isNullOrBlank() && primaryArtist.isNotBlank()) {
            plainFallback = queryLyricsOvhPlain(client, primaryArtist, cleanTitle)
        }

        val result = AutoMessage.MediaLyricsState(
            trackKey = trackKey,
            isSynced = syncedLines.isNotEmpty(),
            lines = syncedLines,
            plainText = plainFallback?.trim()?.takeIf { it.isNotEmpty() },
        )

        // NEVER cache empty or network-failed results so future retries or updated duration succeed.
        if (result.isSynced || !result.plainText.isNullOrBlank()) {
            synchronized(cacheLock) {
                lruCache[trackKey] = result
            }
        }
        result
    }

    private fun queryLrcLibGet(
        client: OkHttpClient,
        artist: String,
        title: String,
        durationSec: Long?,
    ): Pair<String?, String?> {
        val encodedArtist = URLEncoder.encode(artist, "UTF-8")
        val encodedTitle = URLEncoder.encode(title, "UTF-8")
        val url = buildString {
            append(LRCLIB_GET_URL)
            append("?artist_name=").append(encodedArtist)
            append("&track_name=").append(encodedTitle)
            if (durationSec != null) {
                append("&duration=").append(durationSec)
            }
        }
        val obj = executeGetJsonObject(client, url) ?: return null to null
        val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        val plain = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        return synced to plain
    }

    private fun queryLrcLibSearch(
        client: OkHttpClient,
        primaryArtist: String,
        cleanTitle: String,
        durationSec: Long?,
    ): Pair<String?, String?> {
        val query = listOf(primaryArtist, cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
        val url = "$LRCLIB_SEARCH_URL?q=${URLEncoder.encode(query, "UTF-8")}"
        val arr = executeGetJsonArray(client, url) ?: return null to null
        if (arr.length() == 0) return null to null

        val normTitle = normalizeForMatch(cleanTitle)
        val normArtist = normalizeForMatch(primaryArtist)

        var bestSynced: String? = null
        var bestSyncedScore = -1.0
        var bestPlain: String? = null
        var bestPlainScore = -1.0

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val synced = item.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
            val plain = item.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
            if (synced == null && plain == null) continue

            val candTitle = normalizeForMatch(item.optString("trackName"))
            val candArtist = normalizeForMatch(item.optString("artistName"))
            val candDur = item.optDouble("duration", -1.0)

            var score = 0.0
            if (candTitle == normTitle) score += 50.0
            else if (candTitle.contains(normTitle) || normTitle.contains(candTitle)) score += 30.0

            if (normArtist.isNotBlank()) {
                if (candArtist == normArtist) score += 35.0
                else if (candArtist.contains(normArtist) || normArtist.contains(candArtist)) score += 22.0
            }

            if (durationSec != null && candDur > 0.0) {
                val diffSec = abs(candDur - durationSec.toDouble())
                if (diffSec <= DURATION_TOLERANCE_SEC) {
                    score += 25.0 - diffSec * 2.0
                } else {
                    score -= 15.0
                }
            }

            if (synced != null && score > bestSyncedScore) {
                bestSyncedScore = score
                bestSynced = synced
            }
            if (plain != null && score > bestPlainScore) {
                bestPlainScore = score
                bestPlain = plain
            }
        }

        return bestSynced to bestPlain
    }

    private fun queryKuGouSyncedLrc(
        client: OkHttpClient,
        primaryArtist: String,
        cleanTitle: String,
        durationMs: Long,
    ): String? {
        val keyword = listOf(primaryArtist, cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
        val encodedKeyword = URLEncoder.encode(keyword, "UTF-8")
        val searchUrl = buildString {
            append(KUGOU_SEARCH_URL)
            append("?ver=1&man=yes&client=pc&keyword=").append(encodedKeyword)
            if (durationMs > 0L) {
                append("&duration=").append(durationMs)
            }
        }
        val searchObj = executeGetJsonObject(client, searchUrl) ?: return null
        val candidates = searchObj.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null

        val best = candidates.optJSONObject(0) ?: return null
        val id = best.optString("id").takeIf { it.isNotBlank() } ?: return null
        val accessKey = best.optString("accesskey").takeIf { it.isNotBlank() } ?: return null

        val downloadUrl =
            "$KUGOU_DOWNLOAD_URL?ver=1&client=pc&id=${URLEncoder.encode(id, "UTF-8")}&accesskey=${URLEncoder.encode(accessKey, "UTF-8")}&fmt=lrc&charset=utf8"
        val dlObj = executeGetJsonObject(client, downloadUrl) ?: return null
        val contentBase64 = dlObj.optString("content").takeIf { it.isNotBlank() } ?: return null

        return runCatching {
            val decoded = Base64.decode(contentBase64, Base64.DEFAULT)
            String(decoded, Charsets.UTF_8)
        }.getOrNull()
    }

    private fun queryLyricsOvhPlain(
        client: OkHttpClient,
        primaryArtist: String,
        cleanTitle: String,
    ): String? {
        val encArtist = URLEncoder.encode(primaryArtist, "UTF-8").replace("+", "%20")
        val encTitle = URLEncoder.encode(cleanTitle, "UTF-8").replace("+", "%20")
        val url = "$LYRICS_OVH_URL/$encArtist/$encTitle"
        val obj = executeGetJsonObject(client, url) ?: return null
        return obj.optString("lyrics").takeIf { it.isNotBlank() && it != "null" }
    }

    private fun executeGetJsonObject(client: OkHttpClient, url: String): JSONObject? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) null else JSONObject(body)
            }
        }.getOrNull()
    }

    private fun executeGetJsonArray(client: OkHttpClient, url: String): JSONArray? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) null else JSONArray(body)
            }
        }.getOrNull()
    }

    private fun buildCellularHttpClient(): OkHttpClient {
        val cellularNetwork = resolveCellularNetwork()
        val builder = OkHttpClient.Builder()
            .connectTimeout(PROVIDER_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(PROVIDER_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(PROVIDER_TIMEOUT_SEC + 2L, TimeUnit.SECONDS)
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

    companion object {
        private const val LRCLIB_GET_URL = "https://lrclib.net/api/get"
        private const val LRCLIB_SEARCH_URL = "https://lrclib.net/api/search"
        private const val KUGOU_SEARCH_URL = "https://lyrics.kugou.com/search"
        private const val KUGOU_DOWNLOAD_URL = "https://lyrics.kugou.com/download"
        private const val LYRICS_OVH_URL = "https://api.lyrics.ovh/v1"
        private const val USER_AGENT = "AutoDriveApp/1.0"
        private const val PROVIDER_TIMEOUT_SEC = 6L
        private const val DURATION_TOLERANCE_SEC = 8.0
        private const val MAX_CACHE_ENTRIES = 30

        private val ARTIST_NOISE_REGEX = Regex(
            """(?:\s*-\s*topic|\bvevo\b|\bofficial\b|\bmusic\s+channel\b)$""",
            RegexOption.IGNORE_CASE,
        )
        private val PRIMARY_ARTIST_SPLIT_REGEX = Regex(
            """\s*(?:,|&|\bfeat\.?\b|\bft\.?\b|\bx\b|·|•|;|/)\s*""",
            RegexOption.IGNORE_CASE,
        )
        private val NOISE_PAREN_REGEX = Regex(
            """\(\s*(?:official(?:\s+music|\s+lyric|\s+audio)?\s*(?:video|audio|visualizer)?|lyrics?|audio|video|visualizer|explicit|clean|radio\s+edit|remastered(?:\s+\d{4})?|feat\.?[^\)]*|ft\.?[^\)]*|prod\.?[^\)]*|with\s+[^\)]*)\s*\)""",
            RegexOption.IGNORE_CASE,
        )
        private val SQUARE_BRACKET_REGEX = Regex("""\[[^\]]*]""")
        private val TRAILING_FEAT_REGEX = Regex("""\s+(?:feat\.?|ft\.?|prod\.?)\s+.*$""", RegexOption.IGNORE_CASE)
        private val LRC_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

        fun cleanArtistName(raw: String): String {
            return raw
                .trim()
                .replace(ARTIST_NOISE_REGEX, "")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

        fun extractPrimaryArtist(cleanArtist: String): String {
            if (cleanArtist.isBlank()) return ""
            return cleanArtist
                .split(PRIMARY_ARTIST_SPLIT_REGEX)
                .firstOrNull { it.isNotBlank() }
                ?.trim()
                .orEmpty()
        }

        fun cleanTrackTitle(rawTitle: String, cleanArtist: String, primaryArtist: String): String {
            var title = rawTitle
                .replace(NOISE_PAREN_REGEX, " ")
                .replace(SQUARE_BRACKET_REGEX, " ")
                .replace(TRAILING_FEAT_REGEX, " ")
                .replace(Regex("""\s+"""), " ")
                .trim()

            // Remove repeated "Artist - " prefix if present at the start of YouTube Music titles.
            for (prefixArtist in listOf(cleanArtist, primaryArtist)) {
                if (prefixArtist.length >= 2) {
                    val prefixRegex = Regex("""^${Regex.escape(prefixArtist)}\s*[-–—:]\s+""", RegexOption.IGNORE_CASE)
                    title = title.replace(prefixRegex, "").trim()
                }
            }
            return title.replace(Regex("""\s+-\s*$"""), "").trim()
        }

        private fun normalizeForMatch(raw: String): String {
            val decomposed = Normalizer.normalize(raw.lowercase(Locale.ITALIAN), Normalizer.Form.NFD)
            return decomposed
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        /**
         * Parses LRC synced lyrics (`[mm:ss.xx]` or `[mm:ss.xxx]`, including multi-timestamp lines)
         * into a sorted list of [LyricLine], discarding empty lines.
         */
        fun parseLrc(lrc: String): List<LyricLine> {
            val result = mutableListOf<LyricLine>()
            for (rawLine in lrc.lineSequence()) {
                val matches = LRC_TAG_REGEX.findAll(rawLine).toList()
                if (matches.isEmpty()) continue
                val text = rawLine.replace(LRC_TAG_REGEX, "").trim()
                if (text.isBlank()) continue

                for (m in matches) {
                    val mins = m.groupValues[1].toLongOrNull() ?: continue
                    val secs = m.groupValues[2].toLongOrNull() ?: continue
                    val fracStr = m.groupValues[3]
                    val millis = when (fracStr.length) {
                        0 -> 0L
                        1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                        else -> fracStr.take(3).toLongOrNull() ?: 0L
                    }
                    val totalMs = mins * 60_000L + secs * 1_000L + millis
                    result.add(LyricLine(timeMs = totalMs, text = text))
                }
            }
            return result.sortedBy { it.timeMs }
        }
    }
}
