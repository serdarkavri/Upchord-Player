package com.serdarkavri.upchord.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.serdarkavri.upchord.data.model.PlaybackSourceType
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.videos.YoutubeVideos
import com.serdarkavri.upchord.playback.QueueSource
import kotlinx.coroutines.delay

/**
 * Snapshot of the most recent playback session for either the Music tabs
 * or the Videos tab, including its queue and resume position.
 */
data class SavedTabPlayback(
    val song: Song,
    val queue: List<Song>,
    val index: Int,
    val positionMs: Long,
    val source: QueueSource,
)

/**
 * What the bottom MiniPlayer / GlassNavBar should display for the currently
 * visible tab: either the live player track or the remembered last track for
 * that domain (music vs. video).
 */
data class TabMiniDisplay(
    val song: Song?,
    val isPlaying: Boolean,
    val remembered: SavedTabPlayback? = null,
)

@Stable
class TabMediaMemoryState {
    var lastMusic by mutableStateOf<SavedTabPlayback?>(null)
        private set
    var lastVideo by mutableStateOf<SavedTabPlayback?>(null)
        private set

    fun record(
        song: Song,
        queue: List<Song>,
        index: Int,
        positionMs: Long,
        fallbackLabel: String,
    ) {
        val isVideoTab = YoutubeVideos.isFromVideosTab(song)
        val safeQueue = queue.ifEmpty { listOf(song) }
        val safeIndex = index.coerceIn(0, safeQueue.lastIndex)
        val source = if (isVideoTab) {
            QueueSource(fallbackLabel, PlaybackSourceType.SEARCH, YoutubeVideos.QUEUE_SOURCE_ID)
        } else {
            QueueSource(
                title = song.playbackSource ?: song.albumName ?: fallbackLabel,
                type = song.playbackSourceType ?: PlaybackSourceType.QUEUE,
                id = song.playbackSourceId,
            )
        }
        val snapshot = SavedTabPlayback(
            song = song,
            queue = safeQueue,
            index = safeIndex,
            positionMs = positionMs.coerceAtLeast(0L),
            source = source,
        )
        if (isVideoTab) {
            lastVideo = snapshot
        } else {
            lastMusic = snapshot
        }
    }

    fun updatePosition(song: Song, positionMs: Long) {
        val pos = positionMs.coerceAtLeast(0L)
        if (YoutubeVideos.isFromVideosTab(song)) {
            val cur = lastVideo
            if (cur != null && cur.song.videoId == song.videoId) {
                lastVideo = cur.copy(positionMs = pos)
            }
        } else {
            val cur = lastMusic
            if (cur != null && cur.song.videoId == song.videoId) {
                lastMusic = cur.copy(positionMs = pos)
            }
        }
    }

    fun displayFor(
        inVideosTab: Boolean,
        activeSong: Song?,
        activePlaying: Boolean,
    ): TabMiniDisplay {
        if (activeSong == null) {
            val remembered = if (inVideosTab) lastVideo else lastMusic
            return TabMiniDisplay(song = remembered?.song, isPlaying = false, remembered = remembered)
        }
        val activeIsVideo = YoutubeVideos.isFromVideosTab(activeSong)
        if (inVideosTab) {
            return if (activeIsVideo) {
                TabMiniDisplay(song = activeSong, isPlaying = activePlaying, remembered = null)
            } else {
                val saved = lastVideo
                if (saved != null) {
                    TabMiniDisplay(song = saved.song, isPlaying = false, remembered = saved)
                } else {
                    TabMiniDisplay(song = activeSong, isPlaying = activePlaying, remembered = null)
                }
            }
        } else {
            return if (!activeIsVideo) {
                TabMiniDisplay(song = activeSong, isPlaying = activePlaying, remembered = null)
            } else {
                val saved = lastMusic
                if (saved != null) {
                    TabMiniDisplay(song = saved.song, isPlaying = false, remembered = saved)
                } else {
                    TabMiniDisplay(song = activeSong, isPlaying = activePlaying, remembered = null)
                }
            }
        }
    }
}

@Composable
fun rememberTabMediaMemory(
    activeSong: Song?,
    queue: List<Song>,
    queueIndex: Int,
    isPlaying: Boolean,
    currentPositionMs: () -> Long,
    fallbackLabel: String,
): TabMediaMemoryState {
    val memory = remember { TabMediaMemoryState() }

    LaunchedEffect(activeSong?.videoId, queueIndex, queue.size) {
        if (activeSong != null) {
            memory.record(
                song = activeSong,
                queue = queue,
                index = queueIndex,
                positionMs = currentPositionMs(),
                fallbackLabel = fallbackLabel,
            )
        }
    }

    LaunchedEffect(activeSong?.videoId, isPlaying) {
        if (activeSong == null) return@LaunchedEffect
        while (true) {
            memory.updatePosition(activeSong, currentPositionMs())
            if (!isPlaying) break
            delay(1_500L)
        }
    }

    return memory
}
