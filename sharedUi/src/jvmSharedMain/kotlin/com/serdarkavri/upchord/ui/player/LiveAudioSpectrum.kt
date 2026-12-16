package com.serdarkavri.upchord.ui.player

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Lightweight shared live-audio pulse feed populated by `:app`'s Rust 1024-pt
 * FFT spectrum engine when enabled in Settings › Sound. Read inside draw
 * lambdas so AGSL mesh backdrops breathe with real bass beats without forcing
 * Compose recomposition.
 */
object LiveAudioSpectrum {
    val enabled = MutableStateFlow(false)
    val bassPulse = MutableStateFlow(0f)
}
