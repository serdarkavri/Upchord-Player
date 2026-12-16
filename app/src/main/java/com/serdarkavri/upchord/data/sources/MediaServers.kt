package com.serdarkavri.upchord.data.sources

import com.serdarkavri.upchord.data.Http
import com.serdarkavri.upchord.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * One track as a personal music server describes it, before it becomes a [Song].
 *
 * Jellyfin and Subsonic servers name the same facts differently; both are read
 * into this so the choice of what to stream — see [MediaServers.plan] — is
 * written once.
 */
internal data class ServerTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int?,
    /** The file's codec or suffix as the server names it, lowercased: `flac`, `mp3`, `m4a`. */
    val codec: String?,
    val kbps: Int?,
    val sampleRateHz: Int?,
    val bitDepth: Int?,
    val coverUrl: String?,
) {
    val format: StreamFormat
        get() = StreamFormat(codec = codec, kbps = kbps, sampleRateHz = sampleRateHz, bitDepth = bitDepth)

    fun toSong(configId: String): Song = Song(
        videoId = SourceRegistry.trackKey(configId, id),
        title = title,
        artist = artist.ifBlank { "Unknown Artist" },
        albumName = album?.ifBlank { null },
        thumbnailUrl = coverUrl,
        durationText = durationSec?.let { "${it / 60}:${"%02d".format(Locale.ROOT, it % 60)}" },
        sourceQuality = codec?.let { ModuleSource.qualityTier(it) },
        sourceHiRes = format.isLossless == true &&
            ((bitDepth ?: 0) > 16 || (sampleRateHz ?: 0) > 48_000),
    )
}

/**
 * What to ask a personal server for, given the file it holds and the request.
 *
 * @property original whether to stream the file as stored. False means a
 *   transcode at [kbps].
 */
internal data class StreamPlan(val original: Boolean, val kbps: Int? = null)

/**
 * The parts Jellyfin and Subsonic servers share: recognising which one is at
 * an address, signing in, and deciding what to stream.
 *
 * These are the listener's own servers holding the listener's own files. The
 * app reads what the server's own API serves to any of its clients and
 * nothing else.
 */
object MediaServers {

    /** The client name both protocols ask for. */
    internal const val CLIENT = "UpChord"

    /**
     * The version Jellyfin is told. Fixed rather than the app's own: the TV
     * build compiles these sources without the phone app's BuildConfig, and
     * the server only needs it to be present.
     */
    internal const val CLIENT_VERSION = "2.0"

    /** The ceiling a lossy transcode is asked for. Above this, MP3 gains nothing. */
    private const val MAX_TRANSCODE_KBPS = 320

    /**
     * The transport for these servers.
     *
     * [Http.transportClient] for the same reason addons use it: a request to
     * this server must never carry the saved WebDAV credential, even when the
     * two share a host. A home server on a phone's mobile connection can take
     * a while, so the whole call is bounded rather than each read.
     */
    internal val client: OkHttpClient by lazy {
        Http.transportClient.newBuilder()
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    internal val json = Json { ignoreUnknownKeys = true }

    /**
     * Original or transcode for [track] under [request].
     *
     * - **Lossless**: always the original. A lossy file is still the best this
     *   server has; the stream says so through its format, and
     *   [MediaServerSourceBase] marks it [SourceStream.belowRequest].
     * - **Best**: the original unless it is lossless, which is more than a
     *   lossy request asked for, so a 320 kbps transcode instead.
     * - **Capped**: the original only when it is known to be lossy and within
     *   the cap; otherwise a transcode at the cap.
     */
    internal fun plan(track: ServerTrack, request: StreamRequest): StreamPlan {
        val lossless = track.format.isLossless
        return when (request) {
            StreamRequest.Lossless -> StreamPlan(original = true)
            StreamRequest.Best ->
                if (lossless == true) StreamPlan(original = false, kbps = MAX_TRANSCODE_KBPS)
                else StreamPlan(original = true)
            is StreamRequest.Capped -> {
                val fits = lossless == false && track.kbps != null && track.kbps <= request.maxKbps
                if (fits) StreamPlan(original = true)
                else StreamPlan(original = false, kbps = request.maxKbps.coerceAtMost(MAX_TRANSCODE_KBPS))
            }
        }
    }

    /**
     * [url] with a scheme and no trailing slash, or null when it is not an
     * address at all. A bare host is taken as HTTPS.
     */
    internal fun normalizeBase(url: String): String? {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        return parsed.toString().trimEnd('/')
    }

    /**
     * Find out what is at [url], sign in to it, and return the config to store.
     *
     * Jellyfin is asked first, through its public info endpoint, then the
     * Subsonic API that Navidrome, Gonic, Airsonic and others speak. A blank
     * [password] while editing keeps the stored sign-in, as long as the
     * address and the user are unchanged.
     */
    suspend fun connect(
        url: String,
        username: String,
        password: String,
        existing: SourceConfig?,
    ): Result<SourceConfig> = runCatching {
        val base = normalizeBase(url) ?: throw ServerSetupException("That is not a server address.")
        if (base.startsWith("http://") && !cleartextPermitted(base)) {
            throw ServerSetupException("This server has no HTTPS address. Use its https:// address.")
        }
        val user = username.trim()
        if (user.isEmpty()) throw ServerSetupException("Enter your username.")
        val sameSignIn = existing != null && existing.baseUrl == base && existing.username == user &&
            existing.secret.isNotEmpty()
        val start = (existing ?: SourceConfig(kind = SourceKind.SUBSONIC))

        val jellyfin = JellyfinSource.publicInfo(base)
        if (jellyfin != null) {
            val keep = sameSignIn && existing?.kind == SourceKind.JELLYFIN && password.isEmpty()
            val (token, userId) = if (keep) {
                existing!!.secret to existing.userId
            } else {
                if (password.isEmpty()) throw ServerSetupException("Enter your password.")
                JellyfinSource.signIn(base, user, password, deviceId = start.id)
            }
            return@runCatching start.copy(
                kind = SourceKind.JELLYFIN,
                baseUrl = base,
                label = jellyfin.ifBlank { start.label },
                username = user,
                secret = token,
                userId = userId,
            )
        }

        if (SubsonicSource.answersAt(base)) {
            val keep = sameSignIn && existing?.kind == SourceKind.SUBSONIC && password.isEmpty()
            val secret = if (keep) existing!!.secret else password
            if (secret.isEmpty()) throw ServerSetupException("Enter your password.")
            val config = start.copy(
                kind = SourceKind.SUBSONIC,
                baseUrl = base,
                username = user,
                secret = secret,
                userId = "",
            )
            val name = SubsonicSource(config).serverName()
            return@runCatching config.copy(label = name ?: start.label)
        }

        throw ServerSetupException("No Jellyfin or Subsonic server answered at this address.")
    }

    // ── HTTP ──────────────────────────────────────────────────────────────

    /** The JSON body of a GET, or a [ServerHttpException] carrying the status. */
    internal fun getJson(url: String, headers: Map<String, String> = emptyMap()): JsonElement =
        execute(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.get().build())

    internal fun postJson(url: String, body: JsonObject, headers: Map<String, String>): JsonElement =
        execute(
            Request.Builder().url(url)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build(),
        )

    private fun execute(request: Request): JsonElement =
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ServerHttpException(response.code)
            val text = response.body?.string().orEmpty()
            runCatching { json.parseToJsonElement(text) }
                .getOrElse { throw IOException("The server did not answer with JSON.") }
        }

    internal fun body(vararg pairs: Pair<String, String>): JsonObject =
        buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }
}

/** Something about the address or sign-in that the user has to change; the message is shown to them. */
class ServerSetupException(message: String) : Exception(message)

/** A server answered with a non-2xx status. 401 and 403 mean the sign-in was refused. */
internal class ServerHttpException(val code: Int) : IOException("HTTP $code") {
    val refused: Boolean get() = code == 401 || code == 403
}

// ── JSON reading ──────────────────────────────────────────────────────────

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let {
    it.intOrNull ?: it.contentOrNull?.toIntOrNull()
}

internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.let {
    it.longOrNull ?: it.contentOrNull?.toLongOrNull()
}

internal fun JsonObject.obj(key: String): JsonObject? = runCatching { this[key]?.jsonObject }.getOrNull()

internal fun JsonElement.objOrNull(): JsonObject? = runCatching { jsonObject }.getOrNull()

internal fun JsonElement.strOrNull(): String? = runCatching { jsonPrimitive.contentOrNull }.getOrNull()
