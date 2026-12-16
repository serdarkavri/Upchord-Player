package com.serdarkavri.upchord.data.sources

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale

/**
 * A Jellyfin server.
 *
 * Signs in once, from the editor, and stores the access token the server
 * issues instead of the password. Every request — streams included, through
 * [SourceStream.headers] — carries that token in the `Authorization` header,
 * so no URL this source hands out holds a credential. Cover images are
 * served by Jellyfin without a sign-in, which is why rows can show them.
 */
internal class JellyfinSource(config: SourceConfig) : MediaServerSource(config) {

    private val headers: Map<String, String>
        get() = mapOf("Authorization" to authorization(config.id, config.secret))

    override fun check(): SourceHealth.Ok {
        val info = MediaServers.getJson("${config.baseUrl}/System/Info", headers).objOrNull()
        val version = info?.str("Version")
        return SourceHealth.Ok(detail = version?.let { "Jellyfin $it" })
    }

    override fun searchTracks(query: String, limit: Int): List<ServerTrack> =
        items("searchTerm" to query, "limit" to limit.toString())

    override fun track(id: String): ServerTrack? = items("ids" to id).firstOrNull()

    override fun streamOf(track: ServerTrack, plan: StreamPlan): Pair<String, Map<String, String>> {
        val url = "${config.baseUrl}/Audio/${track.id}/stream".toHttpUrl().newBuilder().apply {
            if (plan.original) {
                addQueryParameter("static", "true")
            } else {
                addQueryParameter("container", "mp3")
                addQueryParameter("audioCodec", "mp3")
                addQueryParameter("audioBitRate", ((plan.kbps ?: 320) * 1000).toString())
            }
        }.build().toString()
        return url to headers
    }

    override fun refused(failure: Throwable): Boolean =
        failure is ServerHttpException && failure.refused

    private fun items(vararg params: Pair<String, String>): List<ServerTrack> {
        val url = "${config.baseUrl}/Items".toHttpUrl().newBuilder()
            .addQueryParameter("userId", config.userId)
            .addQueryParameter("includeItemTypes", "Audio")
            .addQueryParameter("recursive", "true")
            .addQueryParameter("fields", "MediaSources")
            .apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build().toString()
        val root = MediaServers.getJson(url, headers).objOrNull() ?: return emptyList()
        return parseItems(root, config.baseUrl)
    }

    companion object {

        /**
         * The `Authorization` value Jellyfin expects from a client. [deviceId]
         * is the source's own id: stable for as long as the source exists,
         * which is what the server keys a sign-in's session on.
         */
        fun authorization(deviceId: String, token: String?): String = buildString {
            append("MediaBrowser Client=\"").append(MediaServers.CLIENT).append('"')
            append(", Device=\"Android\"")
            append(", DeviceId=\"").append(deviceId).append('"')
            append(", Version=\"").append(MediaServers.CLIENT_VERSION).append('"')
            if (!token.isNullOrEmpty()) append(", Token=\"").append(token).append('"')
        }

        /**
         * The server's name if a Jellyfin server answers at [base], or null.
         * The public info endpoint needs no sign-in, so it tells Jellyfin from
         * anything else before a password is sent anywhere.
         */
        fun publicInfo(base: String): String? = runCatching {
            val info = MediaServers.getJson("$base/System/Info/Public").objOrNull() ?: return null
            val product = info.str("ProductName").orEmpty()
            if (info.str("Id") == null || (!product.contains("Jellyfin", ignoreCase = true) && info.str("Version") == null)) {
                return null
            }
            info.str("ServerName").orEmpty()
        }.getOrNull()

        /** Signs in and returns the access token and the user's id. */
        fun signIn(base: String, username: String, password: String, deviceId: String): Pair<String, String> {
            val answer = try {
                MediaServers.postJson(
                    "$base/Users/AuthenticateByName",
                    MediaServers.body("Username" to username, "Pw" to password),
                    mapOf("Authorization" to authorization(deviceId, null)),
                ).objOrNull()
            } catch (e: ServerHttpException) {
                if (e.refused) throw ServerSetupException("Wrong username or password.")
                throw e
            }
            val token = answer?.str("AccessToken")
            val userId = answer?.obj("User")?.str("Id")
            if (token == null || userId == null) throw ServerSetupException("The server did not sign you in.")
            return token to userId
        }

        internal fun parseItems(root: JsonObject, base: String): List<ServerTrack> =
            (root["Items"] as? JsonArray).orEmpty().mapNotNull { it.objOrNull()?.let { item -> parseItem(item, base) } }

        internal fun parseItem(item: JsonObject, base: String): ServerTrack? {
            val id = item.str("Id") ?: return null
            val source = (item["MediaSources"] as? JsonArray)?.firstOrNull()?.objOrNull()
            val audio = (source?.get("MediaStreams") as? JsonArray).orEmpty()
                .mapNotNull { it.objOrNull() }
                .firstOrNull { it.str("Type") == "Audio" }
            val container = source?.str("Container")?.lowercase(Locale.ROOT)
            // A WAV file reports its PCM sample format as the codec, which says
            // nothing to a reader expecting a format name.
            val codec = audio?.str("Codec")?.lowercase(Locale.ROOT)?.takeUnless { it.startsWith("pcm") } ?: container
            val artists = (item["Artists"] as? JsonArray).orEmpty().mapNotNull { it.strOrNull() }
            return ServerTrack(
                id = id,
                title = item.str("Name") ?: return null,
                artist = artists.joinToString(", ").ifBlank { item.str("AlbumArtist").orEmpty() },
                album = item.str("Album"),
                durationSec = item.long("RunTimeTicks")?.let { (it / TICKS_PER_SECOND).toInt() },
                codec = codec,
                kbps = (audio?.int("BitRate") ?: source?.int("Bitrate"))?.takeIf { it > 0 }?.let { it / 1000 },
                sampleRateHz = audio?.int("SampleRate")?.takeIf { it > 0 },
                bitDepth = audio?.int("BitDepth")?.takeIf { it > 0 },
                coverUrl = coverOf(item, id, base),
            )
        }

        private fun coverOf(item: JsonObject, id: String, base: String): String? {
            item.obj("ImageTags")?.str("Primary")?.let { tag -> return image(base, id, tag) }
            val albumId = item.str("AlbumId") ?: return null
            val tag = item.str("AlbumPrimaryImageTag") ?: return null
            return image(base, albumId, tag)
        }

        private fun image(base: String, id: String, tag: String): String =
            "$base/Items/$id/Images/Primary".toHttpUrl().newBuilder()
                .addQueryParameter("maxHeight", "544")
                .addQueryParameter("tag", tag)
                .build().toString()

        private const val TICKS_PER_SECOND = 10_000_000L
    }
}
