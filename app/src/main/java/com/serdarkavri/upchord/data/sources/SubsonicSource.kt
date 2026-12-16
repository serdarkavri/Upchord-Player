package com.serdarkavri.upchord.data.sources

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * A server speaking the Subsonic API: Navidrome, Gonic, Airsonic and the
 * others that implement it.
 *
 * Signs every request with the salted token the API defines — `t` is
 * md5(password + `s`) with a fresh salt each time — so the password itself
 * never travels. A server that refuses token sign-in (error 41: Subsonic's
 * LDAP users) falls back to the API's hex-encoded password, which is what that
 * server then requires.
 *
 * Rows carry no cover. Subsonic's cover endpoint takes the same signed
 * parameters as everything else, and a row's cover URL is stored with the
 * song in history and backups, where a reusable sign-in does not belong.
 */
internal class SubsonicSource(config: SourceConfig) : MediaServerSource(config) {

    /** Set once the server has refused token sign-in; see the class note. */
    @Volatile private var plainPassword = false

    override fun check(): SourceHealth.Ok {
        val root = call("ping")
        return SourceHealth.Ok(detail = describe(root))
    }

    /** The server's own name for itself, e.g. "Navidrome 0.53.3", or null. */
    fun serverName(): String? = describe(call("ping"))?.substringBefore(' ')

    override fun searchTracks(query: String, limit: Int): List<ServerTrack> {
        val result = call(
            "search3",
            "query" to query,
            "songCount" to limit.toString(),
            "artistCount" to "0",
            "albumCount" to "0",
        ).obj("searchResult3") ?: return emptyList()
        return parseSongs(result)
    }

    override fun track(id: String): ServerTrack? = try {
        call("getSong", "id" to id).obj("song")?.let(::parseSong)
    } catch (e: ServerRefusal) {
        // 70: "The requested data was not found."
        if (e.code == NOT_FOUND) null else throw e
    }

    override fun streamOf(track: ServerTrack, plan: StreamPlan): Pair<String, Map<String, String>> {
        val url = if (plan.original) {
            url("stream", "id" to track.id, "format" to "raw")
        } else {
            url("stream", "id" to track.id, "format" to "mp3", "maxBitRate" to plan.kbps.toString())
        }
        return url to emptyMap()
    }

    override fun refused(failure: Throwable): Boolean =
        failure is ServerRefusal && failure.code in SIGN_IN_ERRORS ||
            failure is ServerHttpException && failure.refused

    /** `subsonic-response` of a successful call, or a [ServerRefusal] carrying the server's error. */
    private fun call(method: String, vararg params: Pair<String, String>): JsonObject {
        val root = read(url(method, *params))
        if (root.str("status") == "ok") return root
        val error = root.obj("error")
        val code = error?.int("code") ?: 0
        if (code == TOKEN_NOT_SUPPORTED && !plainPassword) {
            plainPassword = true
            return call(method, *params)
        }
        throw ServerRefusal(code, error?.str("message") ?: "The server refused the request ($code).")
    }

    private fun url(method: String, vararg params: Pair<String, String>): String {
        val builder = "${config.baseUrl}/rest/$method.view".toHttpUrl().newBuilder()
            .addQueryParameter("u", config.username)
        if (plainPassword) {
            builder.addQueryParameter("p", "enc:" + hex(config.secret.toByteArray(Charsets.UTF_8)))
        } else {
            val salt = salt()
            builder.addQueryParameter("t", md5(config.secret + salt))
            builder.addQueryParameter("s", salt)
        }
        builder.addQueryParameter("v", API_VERSION)
            .addQueryParameter("c", MediaServers.CLIENT)
            .addQueryParameter("f", "json")
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build().toString()
    }

    private fun describe(root: JsonObject): String? {
        val type = root.str("type")?.replaceFirstChar { it.titlecase(Locale.ROOT) }
        return listOfNotNull(type, root.str("serverVersion")).joinToString(" ").ifBlank { null }
    }

    companion object {
        private const val API_VERSION = "1.16.1"
        private const val TOKEN_NOT_SUPPORTED = 41
        private const val NOT_FOUND = 70

        /** 40 wrong username or password, 41 token sign-in refused, 44 bad API key, 50 not allowed. */
        private val SIGN_IN_ERRORS = setOf(40, 41, 44, 50)

        private val random = SecureRandom()

        /**
         * Whether a Subsonic API answers at [base]. Asked without a sign-in, so
         * the expected answer is a refusal — still a `subsonic-response`, which
         * is all this looks for.
         */
        fun answersAt(base: String): Boolean = runCatching {
            val url = "$base/rest/ping.view".toHttpUrl().newBuilder()
                .addQueryParameter("v", API_VERSION)
                .addQueryParameter("c", MediaServers.CLIENT)
                .addQueryParameter("f", "json")
                .build().toString()
            read(url)
            true
        }.getOrDefault(false)

        /** `subsonic-response`, whatever its status. Servers answer errors with 200. */
        private fun read(url: String): JsonObject =
            MediaServers.getJson(url).objOrNull()?.obj("subsonic-response")
                ?: throw IOException("Not a Subsonic server.")

        internal fun parseSongs(searchResult: JsonObject): List<ServerTrack> =
            (searchResult["song"] as? JsonArray).orEmpty().mapNotNull { it.objOrNull()?.let(::parseSong) }

        internal fun parseSong(song: JsonObject): ServerTrack? {
            if (song.str("isVideo") == "true") return null
            return ServerTrack(
                id = song.str("id") ?: return null,
                title = song.str("title") ?: return null,
                artist = song.str("artist").orEmpty(),
                album = song.str("album"),
                durationSec = song.int("duration"),
                codec = song.str("suffix")?.lowercase(Locale.ROOT),
                kbps = song.int("bitRate")?.takeIf { it > 0 },
                // OpenSubsonic fields; plain Subsonic servers leave them out.
                sampleRateHz = song.int("samplingRate")?.takeIf { it > 0 },
                bitDepth = song.int("bitDepth")?.takeIf { it > 0 },
                coverUrl = null,
            )
        }

        private fun salt(): String = ByteArray(8).also(random::nextBytes).let(::hex)

        internal fun md5(text: String): String =
            hex(MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)))

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}
