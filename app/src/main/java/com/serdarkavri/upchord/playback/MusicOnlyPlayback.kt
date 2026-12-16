package com.serdarkavri.upchord.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.serdarkavri.upchord.data.TrackLog
import com.serdarkavri.upchord.data.model.Song
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.data.videos.YoutubeVideos
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Prefer music-only version": a music video is heard as its catalogue song,
 * and never starts as the video first.
 *
 * [PlaybackService] converts the playing row and the next one, so a blend into
 * the next track is planned against the song rather than found to be a video
 * when it arrives. A converted row is an ordinary audio row — no `&m=1`, not
 * video-origin — which is all it takes for Automix, crossfade and the source
 * upgrade path to treat it like any other song. See [asMusicOnlyOf].
 *
 * Until a row has its answer its bytes are held above the cache, at
 * [holdingFactory], the same way [DirectSourceGate] holds a track at the
 * resolver: above, because a video already on disk would otherwise start at
 * once. The player sits buffering meanwhile, and replacing the row interrupts
 * the loader thread, which ends the wait.
 *
 * A row with no audio version is let go — see [settle] — and plays the video's
 * own audio, without the picture.
 */
object MusicOnlyPlayback {

    private const val TAG = "UpChord"

    /** How long a row waits for its audio version before playing the video's own audio. */
    const val ANSWER_TIMEOUT_MS = 15_000L

    /** The hold's own limit, past [ANSWER_TIMEOUT_MS]: nothing may wait on the service forever. */
    private const val HOLD_LIMIT_MS = ANSWER_TIMEOUT_MS + 5_000L

    /** Videos the listener switched to by hand from the player, which stay videos. */
    private val kept = MutableStateFlow<Set<String>>(emptySet())

    /** Videos playing as themselves for now, because no audio version was found. */
    private val settled = MutableStateFlow<Set<String>>(emptySet())

    fun isActive(): Boolean = AppSettings.preferMusicOnly.value

    /** Whether [videoId], a music video, shows its picture rather than its artwork. */
    fun showsPicture(videoId: String): Boolean = !isActive() || videoId in kept.value

    /**
     * Videos from the Videos tab the listener turned into sound, by id.
     *
     * Compose state rather than a flow, so every surface that asks
     * [showsPicture] while drawing — the mini players, the full player, the
     * picture-in-picture window — draws again when it changes, without each
     * of them having to watch it. Main thread.
     */
    private var soundOnly by mutableStateOf(emptySet<String>())

    /**
     * Whether [song], a video, shows its picture.
     *
     * A video from the Videos tab is not a music video standing in for a song
     * — see [YoutubeVideos.isFromVideosTab] — so this setting has no song to
     * prefer for it and it shows its picture, unless the listener turned it
     * into sound with [setSoundOnly].
     */
    fun showsPicture(song: Song): Boolean =
        if (YoutubeVideos.isFromVideosTab(song)) {
            song.videoId !in soundOnly
        } else {
            showsPicture(song.videoId)
        }

    /** Whether [videoId], a Videos tab video, plays as sound only. */
    fun isSoundOnly(videoId: String): Boolean = videoId in soundOnly

    /**
     * Plays [videoId], a Videos tab video, as sound only or as video again.
     *
     * Its sound is the video's own either way, so nothing is looked up and
     * nothing is swapped: the picture is dropped, and its cover — the video's
     * own thumbnail — is drawn in its place. Converting it the way a music
     * video is converted would search YouTube Music for a song by its title,
     * which for a vlog or a news report finds nothing, or a stranger's song.
     * Main thread.
     */
    fun setSoundOnly(videoId: String, on: Boolean) {
        soundOnly = if (on) soundOnly + videoId else soundOnly - videoId
    }

    /** Whether this playback URI is a music video still owed its answer. */
    fun holds(uri: Uri): Boolean {
        if (uri.scheme != "bitchord" || uri.authority != "watch") return false
        // `m` marks a video row, and a row reverted by hand is that exact upload.
        if (uri.getQueryParameter("m") != "1") return false
        if (uri.getQueryParameter(DIRECT_YOUTUBE_PARAMETER) == "1") return false
        val videoId = mediaIdIn(uri) ?: return false
        return isActive() && videoId !in kept.value && videoId !in settled.value
    }

    /** A download has no `bitchord` URI, so it is never converted: it is what's on the device. */
    fun wants(item: MediaItem): Boolean = item.localConfiguration?.uri?.let(::holds) == true

    /** [videoId] plays as itself: no audio version, or none in time. */
    fun settle(videoId: String) = settled.update { it + videoId }

    /** A later play asks again, as a failed lookup may only have been the network. */
    fun forgetExcept(videoIds: Set<String>) = settled.update { it intersect videoIds }

    /** The listener switched to [videoId] by hand. */
    fun keep(videoId: String) = kept.update { it + videoId }

    /** The listener switched away from [videoId] by hand. */
    fun letGo(videoId: String) = kept.update { it - videoId }

    /** The setting changed, so nothing decided under the old value stands. */
    fun reset() {
        kept.value = emptySet()
        settled.value = emptySet()
    }

    private suspend fun awaitAnswer(videoId: String) {
        withTimeoutOrNull(HOLD_LIMIT_MS) {
            combine(
                AppSettings.preferMusicOnly,
                kept,
                settled,
            ) { on, keptNow, settledNow ->
                !on || videoId in keptNow || videoId in settledNow
            }.first { it }
        }
    }

    /** [upstream], except that a music video owed its answer does not open until it has one. */
    @OptIn(UnstableApi::class)
    fun holdingFactory(upstream: DataSource.Factory): DataSource.Factory = DataSource.Factory {
        val inner = upstream.createDataSource()
        object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) =
                inner.addTransferListener(transferListener)

            override fun open(dataSpec: DataSpec): Long {
                if (holds(dataSpec.uri)) {
                    mediaIdIn(dataSpec.uri)?.let { videoId ->
                        TrackLog.d(TAG, "holding music video for its audio version", about = videoId)
                        runBlocking { awaitAnswer(videoId) }
                    }
                }
                return inner.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                inner.read(buffer, offset, length)

            override fun getUri(): Uri? = inner.uri

            override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

            override fun close() = inner.close()
        }
    }
}

/**
 * This audio version, standing in [video]'s place in the queue.
 *
 * Not video-origin, unlike the player menu's switch: that flag is what keeps
 * Automix off a row, and the point of converting ahead of time is to have it on.
 */
fun Song.asMusicOnlyOf(video: Song): Song = copy(
    isVideoOrigin = false,
    queueTier = video.queueTier,
    queueEntryId = video.queueEntryId,
    radioName = video.radioName,
    playbackSource = video.playbackSource,
    playbackSourceType = video.playbackSourceType,
    playbackSourceId = video.playbackSourceId,
)
