package com.serdarkavri.upchord.playback.smart

import android.content.Context
import android.net.Uri
import android.util.Log
import com.serdarkavri.upchord.data.lyrics.LyricLine
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.playback.AudioCache
import com.serdarkavri.upchord.playback.audio.RustDsp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Generates synced lyrics on-device using Rust DSP (`libupchord_dsp.so`) +
 * a downloadable offline Whisper GGML model.
 *
 * Works for both songs and music videos by decoding cached or local audio in
 * 30-second windows, isolating center-channel vocals in Rust, and emitting
 * timestamped [LyricLine]s chunk by chunk.
 */
object AiLyricsEngine {

    private const val TAG = "AiLyricsEngine"
    private const val CACHE_DIR = "ai_lyrics_cache"
    private const val CHUNK_SECONDS = 30.0
    private const val MAX_DURATION_SECONDS = 12 * 60.0

    fun loadCached(context: Context, videoId: String): List<LyricLine>? {
        val id = sanitizeId(videoId) ?: return null
        val file = File(File(context.filesDir, CACHE_DIR), "$id.lrc")
        if (!file.isFile) return null
        val lines = parseLrc(file.readText())
        return lines.takeIf { it.isNotEmpty() }
    }

    fun saveCached(context: Context, videoId: String, lines: List<LyricLine>) {
        val id = sanitizeId(videoId) ?: return
        if (lines.isEmpty()) return
        val dir = File(context.filesDir, CACHE_DIR).apply { mkdirs() }
        val file = File(dir, "$id.lrc")
        val content = lines.joinToString("\n") { line ->
            val endTag = line.sungUntilMs?.let { "|$it" } ?: ""
            "[${formatTimestamp(line.timeMs)}$endTag]${line.text}"
        }
        runCatching { file.writeText(content) }
    }

    fun clearCache(context: Context) {
        File(context.filesDir, CACHE_DIR).deleteRecursively()
    }

    suspend fun generate(
        context: Context,
        song: Song,
        durationMs: Long,
        onModelProgress: (Float) -> Unit,
        onTranscribeProgress: (Float) -> Unit,
        onPartialLines: (List<LyricLine>) -> Unit,
    ): Result<List<LyricLine>> = withContext(Dispatchers.Default) {
        runCatching {
            if (!RustDsp.available) {
                error("Rust DSP kütüphanesi yüklenemedi")
            }

            val modelFile = AiLyricsModels.bestAvailableModel(context)?.second
                ?: AiLyricsModels.ensureDownloaded(
                    context = context,
                    variant = AppSettings.aiLyricsModelVariant.value,
                    onProgress = onModelProgress,
                )
                ?: error("Whisper modeli indirilemedi")

            val source = openAudioSource(context, song)
                ?: error("Ses akışı henüz önbellekte hazır değil")

            val accumulated = ArrayList<LyricLine>()
            source.use { dataSource ->
                val containerDuration = AudioDecoder.containerDurationSeconds(dataSource)
                val totalSeconds = (containerDuration
                    ?: (durationMs.takeIf { it > 0L }?.div(1000.0))
                    ?: 180.0)
                    .coerceIn(10.0, MAX_DURATION_SECONDS)

                var startSec = 0.0
                while (startSec < totalSeconds) {
                    currentCoroutineContext().ensureActive()
                    val endSec = (startSec + CHUNK_SECONDS).coerceAtMost(totalSeconds)
                    val decoded = AudioDecoder.decodeRegion(
                        source = dataSource,
                        startSeconds = startSec,
                        endSeconds = endSec,
                    )
                    if (decoded == null || decoded.first.samples.isEmpty()) {
                        if (startSec == 0.0) {
                            error("Ses çözümlenemedi")
                        }
                        break
                    }
                    val (pcm, _) = decoded
                    val offsetMs = (startSec * 1000.0).toLong()
                    val raw = RustDsp.aiLyricsTranscribeChunk(
                        modelPath = modelFile.absolutePath,
                        samples = pcm.samples,
                        sampleRate = pcm.sampleRate.toInt().coerceAtLeast(8000),
                        channels = 1,
                        chunkOffsetMs = offsetMs,
                        languageCode = "auto",
                    )
                    if (raw != null && raw.startsWith("ERR\t")) {
                        Log.w(TAG, "Rust Whisper error at ${startSec}s: $raw")
                        if (startSec == 0.0) {
                            error(raw.removePrefix("ERR\t"))
                        }
                        break
                    }
                    if (!raw.isNullOrBlank()) {
                        val chunkLines = parseWhisperTsv(raw)
                        if (chunkLines.isNotEmpty()) {
                            accumulated += chunkLines
                            onPartialLines(accumulated.toList())
                        }
                    }
                    startSec = endSec
                    onTranscribeProgress((startSec / totalSeconds).toFloat().coerceIn(0f, 1f))
                }
            }

            if (accumulated.isEmpty()) {
                error("Bu parçada konuşma veya vokal söz algılanamadı")
            }

            saveCached(context, song.videoId, accumulated)
            accumulated.toList()
        }
    }

    private fun openAudioSource(context: Context, song: Song) =
        song.localUri
            ?.takeIf { it.isNotBlank() }
            ?.let { Uri.parse(it) }
            ?.takeIf(LocalAudioSource::isLocal)
            ?.let { LocalAudioSource.open(context.contentResolver, it) }
            ?: AudioCache.openCachedAudioSource(song.videoId)

    private fun parseWhisperTsv(tsv: String): List<LyricLine> {
        val result = ArrayList<LyricLine>()
        for (line in tsv.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('\t', limit = 3)
            if (parts.size < 3) continue
            val startMs = parts[0].toLongOrNull() ?: continue
            val endMs = parts[1].toLongOrNull()
            val text = parts[2].trim()
            if (text.isEmpty()) continue
            // Deduplicate consecutive identical hallucinated lines
            val prev = result.lastOrNull()
            if (prev != null && prev.text.equals(text, ignoreCase = true) && startMs - prev.timeMs < 1500L) {
                continue
            }
            result += LyricLine(
                timeMs = startMs,
                text = text,
                sungUntilMs = endMs?.takeIf { it > startMs },
            )
        }
        return result
    }

    private fun parseLrc(raw: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        val regex = Regex("""^\[(\d+):(\d+(?:\.\d+)?)(?:\|(\d+))?](.*)$""")
        for (line in raw.lineSequence()) {
            val m = regex.matchEntire(line.trim()) ?: continue
            val min = m.groupValues[1].toLongOrNull() ?: continue
            val sec = m.groupValues[2].toDoubleOrNull() ?: continue
            val startMs = min * 60_000L + (sec * 1000.0).toLong()
            val endMs = m.groupValues[3].takeIf { it.isNotBlank() }?.toLongOrNull()
            val text = m.groupValues[4].trim()
            if (text.isNotEmpty()) {
                out += LyricLine(timeMs = startMs, text = text, sungUntilMs = endMs)
            }
        }
        return out
    }

    private fun formatTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val mins = clamped / 60_000L
        val secs = (clamped % 60_000L) / 1000.0
        return String.format(Locale.ROOT, "%02d:%05.2f", mins, secs)
    }

    private fun sanitizeId(videoId: String): String? =
        videoId.trim().takeIf { it.isNotEmpty() }?.replace(Regex("[^a-zA-Z0-9_-]"), "_")
}
