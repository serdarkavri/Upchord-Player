package com.serdarkavri.upchord.data.sponsorblock

import android.os.SystemClock
import android.util.Log
import com.serdarkavri.upchord.BuildConfig
import com.serdarkavri.upchord.data.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * SponsorBlock's skip segments for a music video: the talking, the skits and
 * the dance breaks with no song in them, as the community has marked them.
 *
 * ## Only music videos
 *
 * A segment is a span of one upload's timeline. A YouTube Music song (an "Art
 * Track") is its own upload with its own timeline, and an addon or a local file
 * standing in for one has a timeline of its own again, so segments only mean
 * something while a music video plays its own audio. The caller is the one who
 * knows that ([com.serdarkavri.upchord.playback.PlaybackService]); this object
 * only answers for a video id.
 *
 * ## What is sent
 *
 * The lookup uses the API's hash-prefix form: it sends the first four hex
 * digits of the video id's SHA-256 and gets back every flagged video sharing
 * that prefix, from which the one wanted is picked here. The server never
 * learns which video is playing. Nothing else is sent, and nothing is asked
 * while the setting is off.
 *
 * ## Never in the way of playback
 *
 * [segmentsFor] does not block. It answers from memory, and when it has no
 * answer yet it starts a lookup and answers null; the service's next tick
 * finds the result. [prefetch] starts the lookup as a video starts, so a
 * segment at 0:00 is usually known before the first tick.
 */
object SponsorBlock {

    /** One span to skip, in the upload's own milliseconds. */
    data class Segment(
        val startMs: Long,
        val endMs: Long,
        val category: String,
        /** The upload's length when the segment was submitted, or 0 when the submitter's client did not say. */
        val videoDurationMs: Long,
    )

    private const val TAG = "SponsorBlock"
    private const val API_URL = "https://sponsor.ajay.app/api/skipSegments/"
    private const val USER_AGENT = "UpChord/${BuildConfig.VERSION_NAME} ( https://github.com/serdarkavri/UpChord )"

    /**
     * What the browser extension skips by default, plus music_offtopic, which
     * is the category that matters for music videos. "filler", "poi_highlight"
     * and "exclusive_access" are left out: the first is opinion, the other two
     * are not things to skip.
     */
    private val CATEGORIES = listOf(
        "sponsor",
        "selfpromo",
        "interaction",
        "intro",
        "outro",
        "preview",
        "music_offtopic",
    )

    /** Shorter than this and the seek costs more than the skip saves. */
    private const val MIN_SEGMENT_MS = 1_000L

    /**
     * A segment submitted against an upload whose length differs from the one
     * playing by more than this was probably drawn on another cut of the video,
     * and skipping by it would cut into the song. SponsorBlock's own clients
     * use the same two seconds.
     */
    private const val DURATION_TOLERANCE_MS = 2_000L

    /** Segments change rarely; an hour keeps a replayed video from asking again. */
    private const val FRESH_MS = 60 * 60_000L

    /** After a failed lookup, how long before the same video is asked about again. */
    private const val RETRY_MS = 60_000L

    private const val MAX_ENTRIES = 300

    private class Entry(val segments: List<Segment>?, val at: Long)

    private val known = ConcurrentHashMap<String, Entry>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Starts a lookup for [videoId] unless one is fresh or running. */
    fun prefetch(videoId: String) {
        segmentsFor(videoId)
    }

    /**
     * [videoId]'s segments, or null while they are not known yet (a lookup is
     * then under way). An empty list means the video has none.
     */
    fun segmentsFor(videoId: String): List<Segment>? {
        val now = SystemClock.elapsedRealtime()
        val entry = known[videoId]
        if (entry != null) {
            val fresh = if (entry.segments != null) now - entry.at < FRESH_MS else now - entry.at < RETRY_MS
            if (fresh) return entry.segments
        }
        if (inFlight.add(videoId)) {
            scope.launch {
                val segments = runCatching { fetch(videoId) }
                    .onFailure { Log.w(TAG, "Lookup failed for $videoId", it) }
                    .getOrNull()
                remember(videoId, Entry(segments, SystemClock.elapsedRealtime()))
                inFlight.remove(videoId)
            }
        }
        return entry?.segments
    }

    /**
     * Where to seek to if [positionMs] stands in a segment of [videoId], or
     * null to play on. [durationMs] is the length of what is playing, used to
     * drop segments drawn on a different cut.
     */
    fun skipTarget(videoId: String, positionMs: Long, durationMs: Long): Segment? =
        segmentsFor(videoId)?.let { segmentAt(it, positionMs, durationMs) }

    /** The pure part of [skipTarget]. */
    internal fun segmentAt(segments: List<Segment>, positionMs: Long, durationMs: Long): Segment? =
        segments.firstOrNull { segment ->
            positionMs >= segment.startMs && positionMs < segment.endMs &&
                (segment.videoDurationMs <= 0L || durationMs <= 0L ||
                    abs(segment.videoDurationMs - durationMs) <= DURATION_TOLERANCE_MS)
        }

    private fun fetch(videoId: String): List<Segment> {
        val url = API_URL + hashPrefix(videoId) +
            "?categories=" + encode(CATEGORIES.joinToString(",", "[", "]") { "\"$it\"" }) +
            "&actionTypes=" + encode("[\"skip\"]")
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        return Http.client.newCall(request).execute().use { response ->
            // 404 is the API's way of saying no video with this prefix has any.
            if (response.code == 404) return emptyList()
            if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
            parse(response.body?.string().orEmpty(), videoId)
        }
    }

    /**
     * The segments for [videoId] in a hash-prefix answer, which lists every
     * flagged video sharing the prefix. Skips only (no mute or highlight
     * entries), each at least [MIN_SEGMENT_MS] long, in playback order.
     */
    internal fun parse(body: String, videoId: String): List<Segment> {
        val videos = Json.parseToJsonElement(body).jsonArray
        val video = videos.firstOrNull {
            it.jsonObject["videoID"]?.jsonPrimitive?.contentOrNull == videoId
        } ?: return emptyList()
        return video.jsonObject["segments"]?.jsonArray.orEmpty()
            .mapNotNull { element ->
                val segment = element.jsonObject
                val action = segment["actionType"]?.jsonPrimitive?.contentOrNull ?: "skip"
                if (action != "skip") return@mapNotNull null
                val span = segment["segment"]?.jsonArray ?: return@mapNotNull null
                if (span.size != 2) return@mapNotNull null
                val start = span[0].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
                val end = span[1].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
                val startMs = Math.round(start * 1_000).coerceAtLeast(0L)
                val endMs = Math.round(end * 1_000)
                if (endMs - startMs < MIN_SEGMENT_MS) return@mapNotNull null
                Segment(
                    startMs = startMs,
                    endMs = endMs,
                    category = segment["category"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    videoDurationMs = Math.round((segment["videoDuration"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1_000),
                )
            }
            .sortedBy { it.startMs }
    }

    internal fun hashPrefix(videoId: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(videoId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(4)

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    private fun remember(videoId: String, entry: Entry) {
        known[videoId] = entry
        if (known.size > MAX_ENTRIES) {
            known.entries.sortedBy { it.value.at }
                .take(known.size - MAX_ENTRIES)
                .forEach { known.remove(it.key) }
        }
    }
}
