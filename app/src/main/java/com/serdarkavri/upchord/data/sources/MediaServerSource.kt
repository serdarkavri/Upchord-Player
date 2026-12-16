package com.serdarkavri.upchord.data.sources

import com.serdarkavri.upchord.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A personal music server: the listener's own Jellyfin, Navidrome or other
 * Subsonic server, holding their own files.
 *
 * Shares the [MusicSource] walk with addons. Ranked with them, above YouTube,
 * so a song queued from anywhere — YouTube, a Spotify search, a playlist —
 * plays from the server when the server has it, through the same strict
 * match [SourceResolver] applies to every source.
 *
 * The two protocols differ only in how they are asked; what is streamed is
 * decided once, in [MediaServers.plan].
 */
internal abstract class MediaServerSource(
    final override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    final override val configId: String get() = config.id
    final override val kind: SourceKind get() = config.kind
    final override val displayName: String get() = config.displayName

    /** Throws on anything but a server that answered and accepted the sign-in. */
    protected abstract fun check(): SourceHealth.Ok

    protected abstract fun searchTracks(query: String, limit: Int): List<ServerTrack>

    /** One track by this server's own id, or null when it no longer has it. */
    protected abstract fun track(id: String): ServerTrack?

    /** The URL and headers that serve [track] under [plan]. */
    protected abstract fun streamOf(track: ServerTrack, plan: StreamPlan): Pair<String, Map<String, String>>

    /** Whether [failure] means the stored sign-in was refused, rather than the server being away. */
    protected abstract fun refused(failure: Throwable): Boolean

    override suspend fun health(): SourceHealth = withContext(Dispatchers.IO) {
        runCatching { check() }.getOrElse { failure ->
            val reason = failure.message ?: "Failed"
            if (refused(failure)) SourceHealth.Rejected(reason) else SourceHealth.Unreachable(reason)
        }
    }

    /**
     * [waitForAll] and [request] are moot: one server, one catalogue, and the
     * tier is chosen at stream time from the file the server holds.
     */
    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        searchTracks(query, limit).map { it.toSong(config.id) }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? =
        withContext(Dispatchers.IO) {
            val found = try {
                track(trackId)
            } catch (e: ServerHttpException) {
                // Gone from the library since it was searched: a miss, so
                // the resolver moves on without logging a failure.
                if (e.code == 404) null else throw e
            }
            val track = found ?: return@withContext null
            val plan = MediaServers.plan(track, request)
            val (url, headers) = streamOf(track, plan)
            SourceStream(
                url = url,
                format = if (plan.original) {
                    track.format
                } else {
                    StreamFormat(codec = "mp3", kbps = plan.kbps, kbpsInferred = true)
                },
                headers = headers,
                // A lossy file is all this server has of the track. Played,
                // and marked, so a source that holds the lossless master
                // still gets asked once sound is playing.
                belowRequest = request == StreamRequest.Lossless && track.format.isLossless == false,
                durationSec = track.durationSec,
            )
        }
}

/** The server's own answer to a request it understood and refused. */
internal class ServerRefusal(val code: Int, message: String) : IOException(message)
