package com.serdarkavri.upchord.data.videos

import android.util.Log
import com.serdarkavri.upchord.data.ContentFilter
import com.serdarkavri.upchord.data.Http
import com.serdarkavri.upchord.data.model.PlaybackSourceType
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

/**
 * Every kind of video on YouTube, for the Videos tab.
 *
 * YouTube Music's own search can only be narrowed to music videos, so this asks
 * youtube.com's search for plain videos instead. It is an anonymous request: no
 * account, no cookie of the user's own. The homepage and trending feeds come
 * back empty without one, which is why the tab is built on search — a handful
 * of ready-made queries stand in for a feed.
 *
 * A result is turned into a [Song] with [Song.isVideo] set and plays through
 * the same path as any other video: the player resolves the stream from the
 * video id alone.
 */
object YoutubeVideos {

    private const val TAG = "YoutubeVideos"
    private const val SEARCH_URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"

    /**
     * The web client's version. YouTube answers older ones for a long while, so
     * this is not kept current; it only has to look like a browser.
     */
    private const val CLIENT_VERSION = "2.20251201.01.00"

    /**
     * Search's "Type: Video" filter, which leaves out channels, playlists and
     * movies, so every row of the answer is something that plays.
     */
    private const val VIDEOS_ONLY = "EgIQAQ=="

    private val JSON_TYPE = "application/json".toMediaType()

    /**
     * The queue source id of a list played from the Videos tab, carried on
     * every row of it through [Song.playbackSourceId].
     */
    const val QUEUE_SOURCE_ID = "videos"

    /**
     * Whether [song] was queued from the Videos tab.
     *
     * Such a video is an ordinary YouTube upload, not a music video standing
     * for a song: there is no catalogue track to look for and no better source
     * to race for it, so it plays straight from YouTube and shows its picture
     * whatever "Prefer music-only version" says.
     */
    fun isFromVideosTab(song: Song): Boolean =
        song.isVideo &&
            song.playbackSourceType == PlaybackSourceType.SEARCH &&
            song.playbackSourceId == QUEUE_SOURCE_ID

    /** One page of results and where the next one starts, or null at the end. */
    data class Page(val videos: List<Song>, val continuation: String?)

    /**
     * The first page for [query], or the page [continuation] points to. A
     * continuation stands in for the query, so [query] is ignored with one.
     */
    suspend fun search(query: String, continuation: String? = null): Result<Page> =
        withContext(Dispatchers.IO) {
            runCatching {
                val locale = Locale.getDefault()
                val region = AppSettings.contentCountryCode.value
                    .trim()
                    .uppercase(Locale.ROOT)
                    .takeIf { it.length == 2 }
                    ?: locale.country.takeIf { it.isNotBlank() }
                val langTag = locale.toLanguageTag().takeUnless { it == "und" } ?: "en"
                val body = requestBody(query, continuation, locale, region).toString()
                val request = Request.Builder()
                    .url(SEARCH_URL)
                    .header("Origin", "https://www.youtube.com")
                    .header("Accept-Language", "$langTag;q=0.9,en;q=0.5")
                    // Without it a request from the EU is sent to a consent
                    // page instead of the results.
                    .header("Cookie", "SOCS=CAI")
                    .post(body.toRequestBody(JSON_TYPE))
                    .build()
                Http.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
                    parse(response.body?.string().orEmpty())
                }
            }.onFailure {
                // A search that was dropped for a newer one is not a failure.
                if (it is CancellationException) throw it
                Log.w(TAG, "video search failed: ${it.message}")
            }
        }

    /**
     * Fetches and interleaves results for a custom user category made up of one or more topics.
     */
    suspend fun searchTopics(topics: List<String>): Result<Page> = withContext(Dispatchers.IO) {
        val cleaned = topics.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4)
        if (cleaned.isEmpty()) return@withContext Result.success(Page(emptyList(), null))
        if (cleaned.size == 1) return@withContext search(cleaned.first())
        val pages = cleaned.mapNotNull { topic -> search(topic).getOrNull() }
        if (pages.isEmpty()) return@withContext Result.failure(java.io.IOException("No results"))
        val merged = ArrayList<Song>()
        val seen = HashSet<String>()
        val maxLen = pages.maxOf { it.videos.size }
        for (i in 0 until maxLen) {
            for (p in pages) {
                val item = p.videos.getOrNull(i) ?: continue
                if (seen.add(item.videoId)) merged.add(item)
            }
        }
        Result.success(Page(merged, pages.firstOrNull()?.continuation))
    }

    internal fun requestBody(
        query: String,
        continuation: String?,
        locale: Locale,
        regionOverride: String? = null,
    ): JsonObject =
        buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", "WEB")
                    put("clientVersion", CLIENT_VERSION)
                    put("hl", locale.toLanguageTag().takeUnless { it == "und" } ?: "en")
                    val gl = regionOverride?.takeIf { it.isNotBlank() } ?: locale.country
                    if (gl.isNotBlank()) put("gl", gl)
                })
            })
            if (continuation != null) {
                put("continuation", continuation)
            } else {
                put("query", query)
                put("params", VIDEOS_ONLY)
            }
        }

    /**
     * The videos in a search answer, in the order YouTube ranked them, and the
     * token for the page after it.
     *
     * The answer wraps its rows differently for a first page and for a
     * continuation, so instead of following either path this collects every
     * `videoRenderer` wherever it sits. Rows without a length are live streams
     * and premieres: they have no stream to play yet or no end to reach, so
     * they are left out, as is anything with no id or title.
     */
    internal fun parse(body: String): Page {
        val root = Json.parseToJsonElement(body)
        val videos = ArrayList<Song>()
        var continuation: String? = null
        val seen = HashSet<String>()

        fun visit(element: JsonElement) {
            when (element) {
                is JsonObject -> for ((key, value) in element) {
                    when (key) {
                        "videoRenderer" -> (value as? JsonObject)?.let(::song)?.let { song ->
                            if (seen.add(song.videoId)) videos.add(song)
                        }
                        "continuationItemRenderer" -> if (continuation == null) {
                            continuation = value.jsonObject["continuationEndpoint"]
                                ?.jsonObject?.get("continuationCommand")
                                ?.jsonObject?.get("token")
                                ?.jsonPrimitive?.contentOrNull
                        }
                        else -> visit(value)
                    }
                }
                is JsonArray -> element.forEach(::visit)
                else -> Unit
            }
        }
        visit(root)
        return Page(videos, continuation)
    }

    private fun song(renderer: JsonObject): Song? {
        val id = renderer["videoId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val title = text(renderer["title"])?.takeIf { it.isNotBlank() } ?: return null
        val length = text(renderer["lengthText"]) ?: return null
        val thumbnails = renderer["thumbnail"]?.jsonObject?.get("thumbnails")?.jsonArray
        return Song(
            videoId = id,
            title = title,
            artist = text(renderer["ownerText"]) ?: text(renderer["longBylineText"]).orEmpty(),
            // The largest one the row offers; a video's own frame, so it is 16:9.
            thumbnailUrl = thumbnails?.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
                ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            durationText = length,
            isVideo = true,
        )
    }

    /** A YouTube text object, which is either one string or a list of runs. */
    private fun text(element: JsonElement?): String? {
        val obj = element as? JsonObject ?: return null
        obj["simpleText"]?.jsonPrimitive?.contentOrNull?.let { return it }
        val runs = obj["runs"] as? JsonArray ?: return null
        return runs.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            .ifEmpty { null }
    }
}
