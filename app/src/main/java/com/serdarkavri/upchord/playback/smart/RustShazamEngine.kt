package com.serdarkavri.upchord.playback.smart

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.YtMusicRepository
import com.serdarkavri.upchord.data.model.SearchFilter
import com.serdarkavri.upchord.data.model.SearchResult
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.playback.AudioCache
import com.serdarkavri.upchord.playback.audio.RustDsp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Fast Rust Shazam recognition engine:
 * 1. Instant local Rust constellation fingerprint match (offline cache).
 * 2. Pure-Rust Shazam v5 acoustic signature (2048-pt Hann FFT + 4-band peaks)
 *    sent to Shazam discovery v5 at ~3.2s (and ~6.2s if needed) -> immediate
 *    YouTube Music track resolution, matching YouTube Music / Shazam speed.
 * 3. Optional offline Rust Whisper lyric fallback when offline/unmatched.
 */
object RustShazamEngine {

    private const val TAG = "RustShazamEngine"
    private const val SAMPLE_RATE = 16_000
    private const val FAST_CHECK_SAMPLES = SAMPLE_RATE * 3 + (SAMPLE_RATE / 5) // 3.2s
    private const val MAX_LISTEN_SAMPLES = SAMPLE_RATE * 6 + (SAMPLE_RATE / 2) // 6.5s
    private const val INDEX_FILE = "shazam_index.bin"
    private const val INDEX_CLIP_SECONDS = 75.0

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private data class ShazamOnlineHit(
        val title: String,
        val artist: String,
        val artworkUrl: String?,
        val offsetMs: Long,
    )

    sealed interface Outcome {
        data class Matched(
            val songs: List<Song>,
            val matchSource: String,
            val confidence: Float,
            val offsetMs: Long = 0L,
            val heardPhrase: String? = null,
        ) : Outcome

        data class NoMatch(val heardPhrase: String? = null) : Outcome
        data class Error(val message: String) : Outcome
    }

    private fun indexFile(context: Context): File = File(context.filesDir, INDEX_FILE)

    fun ensureIndexLoaded(context: Context): Int {
        val file = indexFile(context)
        if (RustDsp.shazamIndexCount() > 0) return RustDsp.shazamIndexCount()
        if (!file.isFile) return 0
        val loaded = RustDsp.shazamLoadIndex(file.absolutePath)
        return loaded.coerceAtLeast(0)
    }

    suspend fun indexCachedTracks(
        context: Context,
        onProgress: (indexed: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.Default) {
        if (!RustDsp.available) return@withContext 0
        ensureIndexLoaded(context)
        val ids = AudioCache.cachedMediaIds(limit = 60)
        if (ids.isEmpty()) return@withContext RustDsp.shazamIndexCount()

        var added = 0
        ids.forEachIndexed { idx, mediaId ->
            currentCoroutineContext().ensureActive()
            onProgress(idx + 1, ids.size)
            if (RustDsp.shazamHasTrack(mediaId)) return@forEachIndexed
            val source = AudioCache.openCachedAudioSource(mediaId) ?: return@forEachIndexed
            val pcm = source.use { ds ->
                AudioDecoder.decodeRegion(ds, 0.0, INDEX_CLIP_SECONDS)?.first
            } ?: return@forEachIndexed
            if (pcm.samples.isNotEmpty()) {
                val hashes = RustDsp.shazamIndexTrack(
                    trackId = mediaId,
                    samples = pcm.samples,
                    sampleRate = pcm.sampleRate.toInt().coerceAtLeast(8000),
                    channels = 1,
                )
                if (hashes > 0) added++
            }
        }
        if (added > 0) {
            RustDsp.shazamSaveIndex(indexFile(context).absolutePath)
        }
        RustDsp.shazamIndexCount()
    }

    @SuppressLint("MissingPermission")
    private fun openBestAudioRecord(bufSize: Int): AudioRecord? {
        // Prefer UNPROCESSED / VOICE_RECOGNITION so Android speech noise-suppression
        // does not filter out room music harmonics.
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        for (src in sources) {
            val rec = runCatching {
                AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                )
            }.getOrNull() ?: continue
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            runCatching { rec.release() }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    suspend fun recognizeFromMic(
        context: Context,
        onAmplitude: (Float) -> Unit,
        onStatus: (String) -> Unit,
    ): Outcome = withContext(Dispatchers.Default) {
        if (!RustDsp.available) {
            return@withContext Outcome.Error(context.getString(R.string.shazam_rust_unavailable))
        }

        ensureIndexLoaded(context)

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            return@withContext Outcome.Error(context.getString(R.string.shazam_mic_init_failed))
        }

        val record = openBestAudioRecord(maxOf(minBuf * 2, SAMPLE_RATE * 2))
            ?: return@withContext Outcome.Error(context.getString(R.string.shazam_mic_init_failed))

        val captured = FloatArray(MAX_LISTEN_SAMPLES)
        val readBuf = ShortArray(1024)
        var offset = 0
        var checkedFast = false

        try {
            onStatus(context.getString(R.string.shazam_listening))
            record.startRecording()

            while (offset < MAX_LISTEN_SAMPLES) {
                currentCoroutineContext().ensureActive()
                val toRead = min(readBuf.size, MAX_LISTEN_SAMPLES - offset)
                val read = record.read(readBuf, 0, toRead)
                if (read > 0) {
                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val f = readBuf[i] / 32768.0f
                        captured[offset + i] = f
                        sumSq += (f * f).toDouble()
                    }
                    offset += read
                    val rms = sqrt(sumSq / read.toDouble()).toFloat()
                    onAmplitude((rms * 6.0f).coerceIn(0.06f, 1f))

                    // Fast pass at ~3.2s: local cache + Shazam v5 online signature
                    if (!checkedFast && offset >= FAST_CHECK_SAMPLES) {
                        checkedFast = true
                        val slice = captured.copyOf(offset)
                        val fastHit = tryMatchSnippet(context, slice, onStatus)
                        if (fastHit != null) {
                            return@withContext fastHit
                        }
                        onStatus(context.getString(R.string.shazam_listening))
                    }
                } else if (read < 0) {
                    break
                }
            }
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            onAmplitude(0f)
        }

        if (offset < SAMPLE_RATE * 2) {
            return@withContext Outcome.Error(context.getString(R.string.shazam_mic_init_failed))
        }

        val fullSnippet = if (offset == captured.size) captured else captured.copyOf(offset)
        val finalHit = tryMatchSnippet(context, fullSnippet, onStatus)
        if (finalHit != null) {
            return@withContext finalHit
        }

        // Offline fallback: Rust Whisper lyric recognition (only if local Whisper model is installed)
        val whisperModel = AiLyricsModels.bestAvailableModel(context)?.second
        var heardPhrase: String? = null
        if (whisperModel != null) {
            onStatus(context.getString(R.string.shazam_whisper_listening))
            val whisperClip = if (fullSnippet.size > SAMPLE_RATE * 5) {
                fullSnippet.copyOfRange(fullSnippet.size - SAMPLE_RATE * 5, fullSnippet.size)
            } else {
                fullSnippet
            }
            val raw = RustDsp.aiLyricsTranscribeChunk(
                modelPath = whisperModel.absolutePath,
                samples = whisperClip,
                sampleRate = SAMPLE_RATE,
                channels = 1,
                chunkOffsetMs = 0L,
                languageCode = "auto",
            )
            if (!raw.isNullOrBlank() && !raw.startsWith("ERR	")) {
                heardPhrase = raw.lineSequence()
                    .mapNotNull { line -> line.split('	', limit = 3).getOrNull(2)?.trim() }
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .trim()
                    .take(120)
                    .takeIf { it.length >= 4 }

                if (heardPhrase != null) {
                    val found = searchTracks(heardPhrase)
                    if (found.isNotEmpty()) {
                        return@withContext Outcome.Matched(
                            songs = found,
                            matchSource = context.getString(R.string.shazam_source_whisper),
                            confidence = 0.78f,
                            heardPhrase = heardPhrase,
                        )
                    }
                }
            }
        }

        Outcome.NoMatch(heardPhrase = heardPhrase)
    }

    private suspend fun tryMatchSnippet(
        context: Context,
        snippet: FloatArray,
        onStatus: (String) -> Unit,
    ): Outcome.Matched? {
        onStatus(context.getString(R.string.shazam_matching))

        // 1. Instant local offline Rust constellation index
        if (RustDsp.shazamIndexCount() > 0) {
            val local = RustDsp.shazamMatchSnippet(snippet, SAMPLE_RATE, 1)
            if (local != null && local.score >= 8) {
                val resolved = resolveTrackById(local.trackId)
                if (resolved.isNotEmpty()) {
                    return Outcome.Matched(
                        songs = resolved,
                        matchSource = context.getString(R.string.shazam_source_fingerprint),
                        confidence = local.confidence,
                        offsetMs = local.offsetMs,
                    )
                }
            }
        }

        // 2. Fast Rust Shazam v5 acoustic signature -> Shazam Discovery API -> YouTube Music
        val signatureUri = RustDsp.shazamBuildSignature(snippet, SAMPLE_RATE, 1) ?: return null
        val sampleMs = (snippet.size.toLong() * 1000L / SAMPLE_RATE).coerceAtLeast(1000L)
        val online = queryShazamDiscovery(signatureUri, sampleMs) ?: return null

        val query = "${online.title} ${online.artist}".trim()
        val songs = searchTracks(query)
        if (songs.isNotEmpty()) {
            return Outcome.Matched(
                songs = songs,
                matchSource = context.getString(R.string.shazam_source_fingerprint),
                confidence = 0.96f,
                offsetMs = online.offsetMs,
            )
        }
        return null
    }

    private suspend fun queryShazamDiscovery(
        signatureUri: String,
        sampleMs: Long,
    ): ShazamOnlineHit? = withContext(Dispatchers.IO) {
        runCatching {
            val uuid1 = UUID.randomUUID().toString().uppercase()
            val uuid2 = UUID.randomUUID().toString()
            val nowMs = System.currentTimeMillis()
            val tz = TimeZone.getDefault().id.ifBlank { "Europe/Istanbul" }

            val bodyJson = JSONObject().apply {
                put(
                    "geolocation",
                    JSONObject().apply {
                        put("altitude", 300)
                        put("latitude", 45)
                        put("longitude", 2)
                    },
                )
                put(
                    "signature",
                    JSONObject().apply {
                        put("samplems", sampleMs)
                        put("timestamp", nowMs)
                        put("uri", signatureUri)
                    },
                )
                put("timestamp", nowMs)
                put("timezone", tz)
            }.toString()

            val url = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/$uuid1/$uuid2" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"

            val req = Request.Builder()
                .url(url)
                .post(bodyJson.toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType()))
                .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 8 Build/AP2A.240805.005)")
                .header("Content-Language", "en_US")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Shazam discovery HTTP ${resp.code}")
                    return@runCatching null
                }
                val text = resp.body?.string().orEmpty()
                if (text.isBlank()) return@runCatching null
                val root = JSONObject(text)
                val track = root.optJSONObject("track") ?: return@runCatching null
                val title = track.optString("title", "").trim()
                if (title.isBlank()) return@runCatching null
                val artist = track.optString("subtitle", "").trim()
                val images = track.optJSONObject("images")
                val artwork = images?.optString("coverarthq")?.takeIf { it.isNotBlank() }
                    ?: images?.optString("coverart")?.takeIf { it.isNotBlank() }
                val matches = root.optJSONArray("matches")
                val offsetSec = matches?.optJSONObject(0)?.optDouble("offset", 0.0) ?: 0.0
                ShazamOnlineHit(
                    title = title,
                    artist = artist,
                    artworkUrl = artwork,
                    offsetMs = (offsetSec * 1000.0).toLong().coerceAtLeast(0L),
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Shazam discovery failed: ${err.message}")
        }.getOrNull()
    }

    private suspend fun resolveTrackById(videoId: String): List<Song> {
        val fromSearch = searchTracks(videoId)
        val exact = fromSearch.firstOrNull { it.videoId == videoId }
        if (exact != null) return listOf(exact)
        if (fromSearch.isNotEmpty()) return fromSearch.take(3)
        return emptyList()
    }

    private suspend fun searchTracks(query: String): List<Song> {
        val res = YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull() ?: return emptyList()
        return res.mapNotNull { item ->
            when (item) {
                is SearchResult.TopTrack -> item.song
                is SearchResult.Track -> item.song
                is SearchResult.Browse -> null
            }
        }.take(5)
    }
}
