package com.serdarkavri.upchord.playback

import android.content.Context
import android.net.Uri
import com.serdarkavri.upchord.data.tags.ReplayGainTags
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Reads a local file's ReplayGain tag once and keeps both figures where the
 * audio thread can reach them.
 *
 * [cachedMb] is what `LoudnessProcessor`'s gain provider calls, on the audio
 * thread, so it must stay a plain map read: no file, no lock, no `Context`.
 * Everything that touches disk happens on the executor this owns.
 *
 * The figures outlive the process in a small preferences file. A library of a
 * few thousand files is a few tens of kilobytes, and it stops every app start
 * from re-opening every track just to learn the same number.
 */
class ReplayGainResolver(private val context: Context) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "upchord-replaygain").apply { isDaemon = true }
    }

    private val prefs by lazy {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    /** mediaId -> both normalization gains in millibels, already clamped. */
    private val gains = ConcurrentHashMap<String, CachedGain>()

    private val absent = ConcurrentHashMap.newKeySet<String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val started = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Loads the persisted figures. Called from `PlaybackService.onCreate`,
     * because a service's fields are constructed before Android attaches its
     * context and touching preferences here would see a null base context.
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        // The cache is an optimisation; a damaged preferences file must not
        // keep the playback service from starting.
        runCatching { load() }
    }

    /** Null when the file has not been read yet, or carries no usable figure. */
    fun cachedMb(mediaId: String, useAlbum: Boolean = false): Int? {
        val cached = gains[mediaId] ?: return null
        return if (useAlbum) {
            cached.albumMb ?: cached.trackMb
        } else {
            cached.trackMb ?: cached.albumMb
        }
    }

    fun request(mediaId: String?, uri: Uri?) {
        val id = mediaId?.takeIf { it.isNotBlank() } ?: return
        val source = uri ?: return
        if (source.scheme != "content" && source.scheme != "file") return
        if (gains.containsKey(id) || id in absent) return
        if (!inFlight.add(id)) return
        executor.execute {
            try {
                val tag = runCatching {
                    context.contentResolver.openInputStream(source)?.use { ReplayGainTags.read(it) }
                }.getOrNull()
                val track = tag?.trackGainDb?.let(::normalizationMillibels)
                val album = tag?.albumGainDb?.let(::normalizationMillibels)
                if (track != null || album != null) {
                    gains[id] = CachedGain(track, album)
                    trim()
                    persist()
                } else {
                    absent.add(id)
                }
            } finally {
                inFlight.remove(id)
            }
        }
    }

    fun shutdown() {
        executor.shutdownNow()
        gains.clear()
        absent.clear()
        inFlight.clear()
    }

    private fun load() {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return
        for (line in raw.lineSequence()) {
            val parts = line.split('\t', limit = 3)
            if (parts.size != 3) continue
            val track = parts[1].toIntOrNull()
            val album = parts[2].toIntOrNull()
            if (track != null || album != null) {
                gains[parts[0]] = CachedGain(track, album)
            }
        }
    }

    private fun trim() {
        if (gains.size <= MAX_ENTRIES) return
        val excess = gains.size - MAX_ENTRIES
        gains.keys.take(excess).forEach(gains::remove)
    }

    private fun persist() {
        val text = gains.entries.joinToString("\n") { entry ->
            "${entry.key}\t${entry.value.trackMb ?: ""}\t${entry.value.albumMb ?: ""}"
        }
        runCatching { prefs.edit().putString(KEY_ENTRIES, text).apply() }
    }

    private data class CachedGain(val trackMb: Int?, val albumMb: Int?)

    companion object {
        /**
         * Bounds inherited from the YouTube normalization figure, so a local
         * and a streamed track can never be corrected by different amounts for
         * the same loudness.
         */
        const val MIN_GAIN_MB = -1_500
        const val MAX_GAIN_MB = 300

        /** ReplayGain is the gain to apply; millibels are what the limiter stage speaks. */
        fun normalizationMillibels(gainDb: Float): Int =
            (gainDb * 100f).roundToInt().coerceIn(MIN_GAIN_MB, MAX_GAIN_MB)

        private const val PREF_NAME = "upchord_replay_gain"
        private const val KEY_ENTRIES = "entries"
        private const val MAX_ENTRIES = 4_096
    }
}
