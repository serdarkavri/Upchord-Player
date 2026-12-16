package com.serdarkavri.upchord.data.stats

import android.content.Context
import android.net.Uri
import com.serdarkavri.upchord.BuildConfig
import com.serdarkavri.upchord.data.OfflinePlaylist
import com.serdarkavri.upchord.data.OfflinePlaylists
import com.serdarkavri.upchord.data.model.PlaybackSourceType
import com.serdarkavri.upchord.data.model.QueueTier
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.data.settings.SearchHistory
import com.serdarkavri.upchord.data.spotify.LocalPlaylist
import com.serdarkavri.upchord.data.spotify.LocalPlaylistStore
import com.serdarkavri.upchord.playback.LastPlayed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The whole of what this app knows about you, as one JSON file you own.
 *
 * Two errands, and they are the same errand: moving to a new phone, and being
 * able to see what is being kept. Everything Replay counts lives only on this
 * device, which is the point of it — and the flip side of that is that a factory
 * reset takes it with no way back, so there has to be a way out.
 *
 * ## What is in it
 *
 * Every preference except credentials (see [AppSettings.exportPrefs]), and every
 * month of listening. Not the audio cache, the downloads or the artwork: those
 * are megabytes that re-fetch themselves, and a backup that is mostly cache is
 * one nobody keeps.
 *
 * ## Library and queue (schema 2)
 *
 * Also the playlists this phone made — the account's local playlists and the
 * Local Music folder's own — and the queue as it stood, bounded the same way
 * the restart snapshot is. A new phone used to arrive with its settings and its
 * Replay and nothing to play; this is the rest of "moving to a new phone".
 *
 * Rows are copied whole, not as ids to look up later, because a playlist is an
 * ordering the user made and re-fetching it from ids would lose the order and
 * any track the catalogue has since dropped. Local-file rows keep their
 * `content://` URI, which is device-specific: on another phone the row is
 * listed but the file is not there, and the page says so rather than silently
 * removing it.
 *
 * An empty library is written as empty, but an older file that has no library
 * at all leaves the one on this device alone — the two cases are told apart by
 * whether the fields were present, not by whether they are empty.
 *
 * ## Typed values rather than a JSON object
 *
 * Preferences come off Android as `Map<String, Any?>` and go back the same way,
 * where the *type* decides which `put` is called. Written as plain JSON, `0.5`
 * comes back a Double and lands in a Float preference as a class-cast crash the
 * first time it is read — weeks later, in a settings screen, with nothing
 * pointing at the import. So each value carries its type and is parsed back into
 * exactly the type it left as, and anything unrecognised is skipped rather than
 * guessed at.
 */
object Backup {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** The same rules without the indentation, for copies no one reads by eye. */
    private val compactJson = Json(json) { prettyPrint = false }

    /** A suggested filename, dated so successive exports don't collide. */
    fun suggestedName(): String =
        "upchord-backup-${DateTimeFormatter.ofPattern("yyyy-MM-dd").format(
            Instant.now().atZone(ZoneId.systemDefault()),
        )}.json"

    /**
     * Writes a backup to [target], a document the user picked.
     *
     * Through the content resolver rather than a [java.io.File] because the
     * destination is wherever they chose — Drive, a USB stick, a folder this app
     * has no path to and no permission for. The picker grants access to that one
     * document and nothing else, which is the correct amount.
     */
    suspend fun exportTo(context: Context, target: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(target, "wt")
                ?.use { writeTo(it, pretty = true) }
                ?: error("Couldn't open that file for writing")
        }
    }

    /**
     * Writes a backup into [out], returning how many months of listening it
     * held. [out] is left open: the caller owns it.
     *
     * Streamed rather than built as one String and then copied to bytes, which
     * held the whole file in memory twice over — fine at a few hundred KB, an
     * out-of-memory waiting to happen in a background worker once Replay has
     * years in it. [pretty] is for a file someone may open and read; the Drive
     * copy is compressed and never read by a person, so it goes without.
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun writeTo(out: OutputStream, pretty: Boolean): Int = withContext(Dispatchers.IO) {
        val buckets = ListeningStats.exportAll()
        val queue = LastPlayed.load()
        val file = BackupFile(
            versionName = BuildConfig.VERSION_NAME,
            exportedAt = Instant.now().toString(),
            settings = AppSettings.exportPrefs().mapNotNull { (key, value) ->
                PrefValue.of(value)?.let { key to it }
            }.toMap(),
            listening = buckets,
            playlists = LocalPlaylistStore.playlists.value.map { playlist ->
                BackupPlaylist(
                    id = playlist.id,
                    title = playlist.title,
                    songs = playlist.songs.map { BackupSong.of(it) },
                )
            },
            offlinePlaylists = OfflinePlaylists.playlists.value.map { playlist ->
                BackupPlaylist(
                    id = playlist.id,
                    title = playlist.title,
                    songs = playlist.songs.map { BackupSong.of(it) },
                )
            },
            queue = queue?.let {
                BackupQueue(
                    index = it.index,
                    positionMs = it.positionMs,
                    songs = it.songs.map { song -> BackupSong.of(song) },
                )
            },
        )
        (if (pretty) json else compactJson).encodeToStream(BackupFile.serializer(), file, out)
        out.flush()
        buckets.size
    }

    /**
     * Reads [source] and replaces this device's settings and listening with it.
     *
     * Validated before anything is written: a file that isn't one of ours, or is
     * from a schema this build can't read, is refused whole. A half-applied
     * import is worse than a refused one — it leaves settings from two devices
     * mixed together with nothing to say which came from where.
     */
    suspend fun importFrom(context: Context, source: Uri): Result<Summary> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openInputStream(source)
                ?.use { readFrom(it) }
                ?: error("Couldn't open that file")
        }
    }

    /**
     * Reads a backup from [input] and applies it, under the same all-or-nothing
     * rule as [importFrom]: everything is parsed and checked before anything on
     * this device is touched. [input] is left open: the caller owns it.
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun readFrom(input: InputStream): Summary = withContext(Dispatchers.IO) {
        val file = runCatching { json.decodeFromStream(BackupFile.serializer(), input) }
            .getOrElse { error("That doesn't look like a UpChord backup") }
        require(file.app in APP_TAGS) { "That backup is from another app" }
        require(file.version <= SCHEMA_VERSION) {
            "That backup was written by a newer version of UpChord"
        }

        ListeningStats.importAll(file.listening)
        AppSettings.importPrefs(file.settings.mapValues { it.value.decoded() })
        // Shares AppSettings' preference file, so it has already been
        // overwritten by the line above — it just doesn't know yet.
        SearchHistory.reload()
        // Null means the file predates schema 2 and says nothing about this
        // device's library, so the library is left as it is. An empty list is
        // a backup of an empty library and does replace it.
        file.playlists?.let { playlists ->
            LocalPlaylistStore.replaceAll(
                playlists.map { playlist ->
                    LocalPlaylist(
                        id = playlist.id,
                        title = playlist.title,
                        songs = playlist.songs.map { it.toSong() },
                    )
                },
            )
        }
        file.offlinePlaylists?.let { playlists ->
            OfflinePlaylists.replaceAll(
                playlists.map { playlist ->
                    OfflinePlaylist(
                        id = playlist.id,
                        title = playlist.title,
                        // A row without a URI cannot be opened again, and the
                        // store's own reader drops those anyway.
                        songs = playlist.songs.map { it.toSong() }.filter { it.localUri != null },
                    )
                },
            )
        }
        // Restoring the queue does not start playback. The snapshot is read
        // when the service next starts, which is the same path a process death
        // takes.
        file.queue?.takeIf { it.songs.isNotEmpty() }?.let { queue ->
            LastPlayed.saveQueueImmediately(
                songs = queue.songs.map { it.toSong() },
                index = queue.index,
                positionMs = queue.positionMs,
            )
        }
        Summary(
            months = file.listening.size,
            settings = file.settings.size,
            from = file.versionName,
            at = file.exportedAt,
            playlists = (file.playlists?.size ?: 0) + (file.offlinePlaylists?.size ?: 0),
            queue = file.queue?.songs?.isNotEmpty() == true,
        )
    }

    /** What an import turned out to contain, for the line shown afterwards. */
    data class Summary(
        val months: Int,
        val settings: Int,
        val from: String,
        val at: String,
        /** Account and local-file playlists restored together. */
        val playlists: Int = 0,
        val queue: Boolean = false,
    )

    private const val APP_TAG = "upchord"

    /** `bitchord` is every file written before the rename; still readable. */
    private val APP_TAGS = setOf(APP_TAG, "bitchord")

    /**
     * Bump when the shape below stops being readable by an older build. A file
     * from a *newer* schema is refused rather than partially read; one from an
     * older schema is read as-is, since every field has a default. Schema 2
     * added the library and the queue; a schema 1 file still imports and simply
     * has nothing to say about either.
     */
    private const val SCHEMA_VERSION = 2

    @Serializable
    data class BackupFile(
        val app: String = APP_TAG,
        val version: Int = SCHEMA_VERSION,
        /** Which build wrote it — for the reader, not for any logic here. */
        val versionName: String = "",
        val exportedAt: String = "",
        val settings: Map<String, PrefValue> = emptyMap(),
        val listening: List<StoredBucket> = emptyList(),
        /**
         * Account playlists. Null on a schema 1 file: absent means "this file
         * has no opinion", which is not the same as an empty list.
         */
        val playlists: List<BackupPlaylist>? = null,
        /** The Local Music folder's playlists, same null rule as [playlists]. */
        val offlinePlaylists: List<BackupPlaylist>? = null,
        /** The queue at export time; null when nothing was loaded. */
        val queue: BackupQueue? = null,
    )

    /** One playlist, with its order kept exactly as it was. */
    @Serializable
    data class BackupPlaylist(
        val id: String,
        val title: String,
        val songs: List<BackupSong> = emptyList(),
    )

    /** A queue snapshot: the same bounded window the restart path keeps. */
    @Serializable
    data class BackupQueue(
        val index: Int = 0,
        val positionMs: Long = 0L,
        val songs: List<BackupSong> = emptyList(),
    )

    /**
     * A [Song] as JSON. A superset of what a playlist row and a queue row each
     * need, so one type covers both; fields a row does not have stay at their
     * defaults and are skipped on the way back in.
     */
    @Serializable
    data class BackupSong(
        val id: String = "",
        val title: String = "",
        val artist: String = "",
        val artwork: String? = null,
        val duration: String? = null,
        val artistId: String? = null,
        val albumId: String? = null,
        val album: String? = null,
        val video: Boolean = false,
        val explicit: Boolean? = null,
        val localUri: String? = null,
        val localPath: String? = null,
        val added: Long? = null,
        val modified: Long? = null,
        val track: Int? = null,
        val tier: String? = null,
        val entryId: String? = null,
        val radio: String? = null,
        val source: String? = null,
        val sourceType: String? = null,
        val sourceId: String? = null,
    ) {
        fun toSong(): Song = Song(
            videoId = id,
            title = title,
            artist = artist,
            thumbnailUrl = artwork,
            durationText = duration,
            artistId = artistId,
            albumId = albumId,
            albumName = album,
            isVideo = video,
            isExplicit = explicit,
            queueTier = when (tier) {
                QueueTier.USER_QUEUE.name -> QueueTier.USER_QUEUE
                QueueTier.AUTOPLAY.name -> QueueTier.AUTOPLAY
                else -> QueueTier.CONTEXT
            },
            queueEntryId = entryId,
            radioName = radio,
            playbackSource = source,
            playbackSourceType = sourceType?.let {
                runCatching { PlaybackSourceType.valueOf(it) }.getOrNull()
            },
            playbackSourceId = sourceId,
            localUri = localUri,
            localPath = localPath,
            localDateAddedSeconds = added,
            localDateModifiedSeconds = modified,
            trackNumber = track,
        )

        companion object {
            fun of(song: Song) = BackupSong(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                artwork = song.thumbnailUrl,
                duration = song.durationText,
                artistId = song.artistId,
                albumId = song.albumId,
                album = song.albumName,
                video = song.isVideo,
                explicit = song.isExplicit,
                localUri = song.localUri,
                localPath = song.localPath,
                added = song.localDateAddedSeconds,
                modified = song.localDateModifiedSeconds,
                track = song.trackNumber,
                tier = song.queueTier.name,
                entryId = song.queueEntryId,
                radio = song.radioName,
                source = song.playbackSource,
                sourceType = song.playbackSourceType?.name,
                sourceId = song.playbackSourceId,
            )
        }
    }

    /** One preference, with the type it has to be restored as. */
    @Serializable
    data class PrefValue(
        val type: String,
        val value: String? = null,
        val values: List<String> = emptyList(),
    ) {
        fun decoded(): Any? = when (type) {
            BOOLEAN -> value?.toBooleanStrictOrNull()
            INT -> value?.toIntOrNull()
            LONG -> value?.toLongOrNull()
            FLOAT -> value?.toFloatOrNull()
            STRING -> value
            STRING_SET -> values.toSet()
            else -> null
        }

        companion object {
            /**
             * Numbers go out as strings on purpose. JSON has one number type and
             * every parser picks its own Kotlin type back off it, which is
             * exactly the ambiguity this whole class exists to remove.
             */
            fun of(value: Any?): PrefValue? = when (value) {
                is Boolean -> PrefValue(BOOLEAN, value.toString())
                is Int -> PrefValue(INT, value.toString())
                is Long -> PrefValue(LONG, value.toString())
                is Float -> PrefValue(FLOAT, value.toString())
                is String -> PrefValue(STRING, value)
                is Set<*> -> PrefValue(STRING_SET, values = value.filterIsInstance<String>())
                else -> null
            }

            private const val BOOLEAN = "bool"
            private const val INT = "int"
            private const val LONG = "long"
            private const val FLOAT = "float"
            private const val STRING = "string"
            private const val STRING_SET = "stringSet"
        }
    }
}
