package com.serdarkavri.upchord.playback.audio

import android.os.SystemClock
import com.serdarkavri.upchord.ui.player.LiveAudioSpectrum
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Live 16-band logarithmic FFT spectrum & beat energy bridge fed by Rust
 * (`libupchord_dsp.so`) when Settings › Sound › Rust Live Spectrum is enabled.
 *
 * Throttles UI StateFlow emissions to ~30 Hz so Dynamic Island equalizer bars,
 * System Island Live Update glyphs, and AGSL mesh beat breathing stay smooth
 * with minimal allocation and zero audio-thread blocking.
 */
internal object RustSpectrumFeed {
    const val BAND_COUNT = 16
    const val OUT_LENGTH = 18
    private const val MIN_PUBLISH_INTERVAL_MS = 33L
    private val GLYPH_LEVELS = charArrayOf('▁', '▂', '▃', '▄', '▅', '▆', '▇', '█')

    private val lastPublishAtMs = AtomicLong(0L)

    private val _bands = MutableStateFlow(FloatArray(BAND_COUNT))
    val bands: StateFlow<FloatArray> = _bands.asStateFlow()

    /** Three normalized bars `[bass, mid, treble]` in `0.18f..1f` for the Dynamic Island capsule. */
    private val _islandBars3 = MutableStateFlow(floatArrayOf(0.25f, 0.25f, 0.25f))
    val islandBars3: StateFlow<FloatArray> = _islandBars3.asStateFlow()

    /** Four normalized bars `[sub, bass, vocal, treble]` for Android 16 System Island glyphs. */
    @Volatile
    private var latestBars4 = floatArrayOf(0.15f, 0.15f, 0.15f, 0.15f)

    private val _bassPulse = MutableStateFlow(0f)
    val bassPulse: StateFlow<Float> = _bassPulse.asStateFlow()

    fun publish(raw18: FloatArray) {
        if (raw18.size < OUT_LENGTH) return
        val now = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.currentTimeMillis())
        val prev = lastPublishAtMs.get()
        if (now - prev < MIN_PUBLISH_INTERVAL_MS) return
        if (!lastPublishAtMs.compareAndSet(prev, now)) return

        val copy = FloatArray(BAND_COUNT) { raw18[it].coerceIn(0f, 1f) }
        val bass = ((copy[0] + copy[1] + copy[2] + copy[3]) * 0.25f).coerceIn(0f, 1f)
        val lowMid = ((copy[4] + copy[5] + copy[6] + copy[7]) * 0.25f).coerceIn(0f, 1f)
        val highMid = ((copy[8] + copy[9] + copy[10] + copy[11]) * 0.25f).coerceIn(0f, 1f)
        val treble = ((copy[12] + copy[13] + copy[14] + copy[15]) * 0.25f).coerceIn(0f, 1f)
        val pulse = raw18[16].coerceIn(0f, 1f)

        latestBars4 = floatArrayOf(bass, lowMid, highMid, treble)
        _bands.value = copy
        _islandBars3.value = floatArrayOf(
            (0.18f + bass * 0.82f).coerceIn(0.18f, 1f),
            (0.18f + ((lowMid + highMid) * 0.5f) * 0.82f).coerceIn(0.18f, 1f),
            (0.18f + treble * 0.82f).coerceIn(0.18f, 1f),
        )
        _bassPulse.value = pulse
        LiveAudioSpectrum.bassPulse.value = pulse
    }

    /** Formats current 4-band Rust FFT energy as a 4-character equalizer bar string for System Island. */
    fun liveEqGlyph(): String {
        val bars = latestBars4
        val chars = CharArray(4) { i ->
            val level = bars[i].coerceIn(0f, 1f)
            val idx = (level * (GLYPH_LEVELS.size - 1)).toInt().coerceIn(0, GLYPH_LEVELS.size - 1)
            GLYPH_LEVELS[idx]
        }
        return String(chars)
    }

    fun reset() {
        latestBars4 = floatArrayOf(0.15f, 0.15f, 0.15f, 0.15f)
        _bands.value = FloatArray(BAND_COUNT)
        _islandBars3.value = floatArrayOf(0.25f, 0.25f, 0.25f)
        _bassPulse.value = 0f
        LiveAudioSpectrum.bassPulse.value = 0f
    }
}
