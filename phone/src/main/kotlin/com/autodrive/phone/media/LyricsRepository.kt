package com.autodrive.phone.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit

/**
 * Free LRCLIB synced/plain lyrics fetcher & LRC parser on `:phone`.
 * - Routes HTTP calls over `cellularNetwork` when available so it works while connected to
 *   the tablet's offline Wi-Fi Direct network.
 * - Cleans noisy suffixes like "(Official Video)", "[Lyrics]", "(feat. ...)" before querying.
 * - Keeps an in-memory LRU cache of the last 30 tracks keyed by `"$artist|$title"`.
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

        val cleanTitle = cleanTrackText(title)
        val cleanArtist = cleanTrackText(artist)
        if (cleanTitle.isBlank()) {
            return@withContext AutoMessage.MediaLyricsState(
                trackKey = trackKey,
                isSynced = false,
                lines = emptyList(),
                plainText = null,
            )
        }

        val client = buildCellularHttpClient()
        var syncedRaw: String? = null
        var plainRaw: String? = null

        // 1. Primary exact lookup: /api/get?artist_name=...&track_name=...&duration=...
        if (cleanArtist.isNotBlank()) {
            val encodedArtist = URLEncoder.encode(cleanArtist, "UTF-8")
            val encodedTitle = URLEncoder.encode(cleanTitle, "UTF-8")
            val durationSec = (durationMs / 1_000L).takeIf { it > 0L }
            val getUrl = buildString {
                append(LRCLIB_GET_URL)
                append("?artist_name=").append(encodedArtist)
                append("&track_name=").append(encodedTitle)
                if (durationSec != null) {
                    append("&duration=").append(durationSec)
                }
            }
            val obj = executeGetJsonObject(client, getUrl)
            if (obj != null) {
                syncedRaw = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                plainRaw = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
            }
        }

        // 2. Fallback search: /api/search?q={artist} {title}
        if (syncedRaw.isNullOrBlank() && plainRaw.isNullOrBlank()) {
            val q = listOf(cleanArtist, cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
            val searchUrl = "$LRCLIB_SEARCH_URL?q=${URLEncoder.encode(q, "UTF-8")}"
            val arr = executeGetJsonArray(client, searchUrl)
            if (arr != null && arr.length() > 0) {
                var firstPlain: String? = null
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val synced = item.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                    val plain = item.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
                    if (!synced.isNullOrBlank()) {
                        syncedRaw = synced
                        if (plainRaw.isNullOrBlank()) plainRaw = plain
                        break
                    }
                    if (firstPlain == null && !plain.isNullOrBlank()) {
                        firstPlain = plain
                    }
                }
                if (syncedRaw.isNullOrBlank() && plainRaw.isNullOrBlank()) {
                    plainRaw = firstPlain
                }
            }
        }

        val parsedLines = syncedRaw?.let { parseLrc(it) }.orEmpty()
        val result = AutoMessage.MediaLyricsState(
            trackKey = trackKey,
            isSynced = parsedLines.isNotEmpty(),
            lines = parsedLines,
            plainText = plainRaw?.trim()?.takeIf { it.isNotEmpty() },
        )

        synchronized(cacheLock) {
            lruCache[trackKey] = result
        }
        result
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
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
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
        private const val USER_AGENT = "AutoDriveApp/1.0"
        private const val MAX_CACHE_ENTRIES = 30

        private val NOISE_BRACKET_REGEX = Regex(
            """[\(\[]\s*(?:official(?:\s+music|\s+lyric|\s+audio)?\s*(?:video|audio|visualizer)?|lyrics?|audio|video|visualizer|explicit|clean|radio\s+edit|remastered(?:\s+\d{4})?|feat\.?[^\)\]]*|ft\.?[^\)\]]*|with\s+[^\)\]]*)\s*[\)\]]""",
            RegexOption.IGNORE_CASE,
        )
        private val TRAILING_FEAT_REGEX = Regex("""\s+(?:feat\.?|ft\.?)\s+.*$""", RegexOption.IGNORE_CASE)
        private val LRC_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

        fun cleanTrackText(raw: String): String {
            return raw
                .replace(NOISE_BRACKET_REGEX, " ")
                .replace(TRAILING_FEAT_REGEX, " ")
                .replace(Regex("""\s+-\s*$"""), "")
                .replace(Regex("""\s+"""), " ")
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
