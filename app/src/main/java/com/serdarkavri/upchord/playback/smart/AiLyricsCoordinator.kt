package com.serdarkavri.upchord.playback.smart

import android.content.Context
import com.serdarkavri.upchord.data.lyrics.LyricLine
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.ui.player.AiLyricsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates on-device Rust AiLyrics generation between [MainViewModel] and
 * [com.serdarkavri.upchord.ui.player.AndroidPlayerHost].
 */
object AiLyricsCoordinator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null
    private var activeVideoId: String? = null

    private val _state = MutableStateFlow<AiLyricsUiState>(AiLyricsUiState.Idle)
    val state: StateFlow<AiLyricsUiState> = _state.asStateFlow()

    @Volatile
    var currentTrackProvider: (() -> Pair<Song, Long>?)? = null

    @Volatile
    var onLyricsUpdated: ((videoId: String, lines: List<LyricLine>) -> Unit)? = null

    fun resetForTrack(videoId: String?) {
        if (activeVideoId != null && activeVideoId != videoId) {
            activeJob?.cancel()
            activeJob = null
            activeVideoId = null
            _state.value = AiLyricsUiState.Idle
        }
    }

    fun generateForCurrent(context: Context) {
        val (song, durationMs) = currentTrackProvider?.invoke() ?: return
        generate(context, song, durationMs)
    }

    fun generate(context: Context, song: Song, durationMs: Long) {
        if (activeJob?.isActive == true && activeVideoId == song.videoId) return
        activeJob?.cancel()
        activeVideoId = song.videoId

        activeJob = scope.launch {
            AiLyricsEngine.loadCached(context, song.videoId)?.let { cached ->
                onLyricsUpdated?.invoke(song.videoId, cached)
                _state.value = AiLyricsUiState.Idle
                return@launch
            }

            _state.value = AiLyricsUiState.Generating(progress = 0f)
            val result = AiLyricsEngine.generate(
                context = context,
                song = song,
                durationMs = durationMs,
                onModelProgress = { frac ->
                    _state.value = AiLyricsUiState.DownloadingModel(frac)
                },
                onTranscribeProgress = { frac ->
                    _state.value = AiLyricsUiState.Generating(frac)
                },
                onPartialLines = { partial ->
                    onLyricsUpdated?.invoke(song.videoId, partial)
                },
            )

            result.fold(
                onSuccess = { lines ->
                    onLyricsUpdated?.invoke(song.videoId, lines)
                    _state.value = AiLyricsUiState.Idle
                },
                onFailure = { error ->
                    _state.value = AiLyricsUiState.Failed(error.message)
                },
            )
        }
    }
}
