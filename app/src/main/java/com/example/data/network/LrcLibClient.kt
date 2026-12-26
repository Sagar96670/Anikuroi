package com.example.data.network

import com.example.data.model.LrcLine
import com.example.data.model.LrcWord
import com.example.data.model.MusicLyrics
import com.example.music.MusicMatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray

/**
 * Timed + plain lyrics lookup via LRCLIB.
 * Never fabricates timestamps for untimed lyrics.
 */
object LrcLibClient {
    private val lrcRegex = Regex("""\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?\](.*)""")
    private val lrcWordTagRegex = Regex("""<(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?>""")

    private fun parseFraction(fracRaw: String): Long = when (fracRaw.length) {
        0 -> 0L
        1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
        2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
        else -> fracRaw.take(3).toLongOrNull() ?: 0L
    }

    suspend fun fetchLyrics(trackName: String, artistName: String, durationSec: Long = 0L): MusicLyrics? =
        withContext(Dispatchers.IO) {
            if (trackName.isBlank()) return@withContext null
            try {
                val cleanTitle = trackName
                    .replace(Regex("""\s*\([^)]*(official|video|audio|lyrics|remaster|feat)[^)]*\)""", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("""\s*\|.*"""), "")
                    .trim()
                val wantArtists = MusicMatching.artistTokens(artistName)
                val fullArtistQuery = artistName
                    .replace(Regex("""\s*\([^)]*\)"""), "")
                    .trim()
                val primaryArtist = artistName.substringBefore(",").substringBefore("&").substringBefore("·").trim()
                val artistQueries = listOf(fullArtistQuery, primaryArtist)
                    .filter { it.isNotBlank() }
                    .distinctBy { it.lowercase() }

                for (artistQuery in artistQueries) {
                    val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                        .addQueryParameter("track_name", cleanTitle.ifBlank { trackName })
                        .addQueryParameter("artist_name", artistQuery)
                        .build()

                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", MusicHttpClient.USER_AGENT)
                        .build()

                    val found = MusicHttpClient.client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body?.string() ?: return@use null
                        val arr = JSONArray(body)
                        if (arr.length() == 0) return@use null

                        // Prefer closest duration match when duration is known, and prefer synced over plain.
                        // Enforce strict artist compatibility for collaborations (e.g. "Tesher, Jason Derulo")
                        // so solo/different-language lyrics are never substituted.
                        var bestSynced: MusicLyrics? = null
                        var bestSyncedDelta = Long.MAX_VALUE
                        var bestPlain: MusicLyrics? = null
                        var bestPlainDelta = Long.MAX_VALUE

                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val itemArtist = obj.optString("artistName", "")
                            if (wantArtists.size >= 2 && itemArtist.isNotBlank() &&
                                !MusicMatching.strictArtistsCompatible(artistName, itemArtist)
                            ) {
                                continue
                            }
                            if (wantArtists.size == 1 && itemArtist.isNotBlank() &&
                                !MusicMatching.sharesArtist(artistName, itemArtist)
                            ) {
                                continue
                            }
                            val synced = obj.optString("syncedLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                            val plain = obj.optString("plainLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                            val itemDur = obj.optDouble("duration", -1.0).toLong()
                            val delta = if (durationSec > 0 && itemDur > 0) kotlin.math.abs(itemDur - durationSec) else 0L
                            if (durationSec > 0 && itemDur > 0 && delta > 20L) continue
                            if (synced != null) {
                                val lines = parseLrc(synced)
                                if (lines.isNotEmpty() && delta < bestSyncedDelta) {
                                    bestSyncedDelta = delta
                                    bestSynced = MusicLyrics(
                                        plainText = plain ?: lines.joinToString("\n") { it.text },
                                        syncedLines = lines,
                                        sourceLabel = "LRCLIB"
                                    )
                                }
                            } else if (plain != null && delta < bestPlainDelta) {
                                bestPlainDelta = delta
                                bestPlain = MusicLyrics(plainText = plain, sourceLabel = "LRCLIB")
                            }
                        }
                        bestSynced ?: bestPlain
                    }
                    if (found != null) return@withContext found
                }
                return@withContext null
            } catch (_: Exception) {
                null
            }
        }

    private fun decodeHtmlEntities(text: String): String =
        text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")

    fun parseLrc(raw: String): List<LrcLine> {
        val result = mutableListOf<LrcLine>()
        raw.lineSequence().forEach { line ->
            val match = lrcRegex.matchEntire(line.trim()) ?: return@forEach
            val min = match.groupValues[1].toLongOrNull() ?: return@forEach
            val sec = match.groupValues[2].toLongOrNull() ?: return@forEach
            val lineTimeMs = (min * 60_000L) + (sec * 1_000L) + parseFraction(match.groupValues[3])
            val body = decodeHtmlEntities(match.groupValues[4])
            // Enhanced LRC word tags (<mm:ss.xx>) are parsed ONLY when actually present;
            // plain line-timed LRC never gets fabricated word timings.
            val tags = lrcWordTagRegex.findAll(body).toList()
            if (tags.isNotEmpty()) {
                data class RawWord(val startMs: Long, val text: String)
                val rawWords = mutableListOf<RawWord>()
                tags.forEachIndexed { idx, tag ->
                    val wMin = tag.groupValues[1].toLongOrNull() ?: return@forEachIndexed
                    val wSec = tag.groupValues[2].toLongOrNull() ?: return@forEachIndexed
                    val wStart = (wMin * 60_000L) + (wSec * 1_000L) + parseFraction(tag.groupValues[3])
                    val segEnd = tags.getOrNull(idx + 1)?.range?.first ?: body.length
                    val segText = body.substring(tag.range.last + 1, segEnd)
                    if (segText.isNotEmpty()) rawWords.add(RawWord(wStart, segText))
                }
                if (rawWords.isNotEmpty()) {
                    val words = rawWords.mapIndexed { idx, w ->
                        val nextStart = rawWords.getOrNull(idx + 1)?.startMs
                        LrcWord(
                            startMs = w.startMs,
                            // Last word receives a finite tail so progressive sweeps stay smooth.
                            endMs = if (nextStart != null && nextStart > w.startMs) nextStart else w.startMs + 800L,
                            text = w.text
                        )
                    }
                    val joined = words.joinToString("") { it.text }.trim()
                    val plain = lrcWordTagRegex.replace(body, "").trim()
                    if (joined.isNotEmpty()) {
                        result.add(LrcLine(timeMs = lineTimeMs, text = joined.ifBlank { plain }, words = words))
                    }
                    return@forEach
                }
            }
            val text = body.trim()
            if (text.isNotEmpty()) {
                result.add(LrcLine(timeMs = lineTimeMs, text = text))
            }
        }
        val sorted = result.sortedBy { it.timeMs }
        // Clamp any line's trailing word endMs against the next line start when available.
        return sorted.mapIndexed { i, line ->
            val nextLineMs = sorted.getOrNull(i + 1)?.timeMs ?: return@mapIndexed line
            if (line.words.isEmpty()) line
            else {
                val last = line.words.last()
                val clampedEnd = nextLineMs.coerceAtLeast(last.startMs + 150L).coerceAtMost(last.startMs + 4_000L)
                line.copy(words = line.words.dropLast(1) + last.copy(endMs = clampedEnd))
            }
        }
    }

    /** Returns the index of the active timed line at [positionMs], or -1 before the first line. */
    fun findActiveLineIndex(lines: List<LrcLine>, positionMs: Long): Int {
        if (lines.isEmpty() || positionMs < lines.first().timeMs) return -1
        var low = 0
        var high = lines.lastIndex
        var ans = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return ans
    }
}
