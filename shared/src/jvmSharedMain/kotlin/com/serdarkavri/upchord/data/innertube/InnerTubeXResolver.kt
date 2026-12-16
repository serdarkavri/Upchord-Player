package com.serdarkavri.upchord.data.innertube

import com.serdarkavri.upchord.data.MonotonicClock
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities

import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.models.YouTubeLocale
import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import com.metrolist.innertubex.sabr.SabrAudioStream
import com.metrolist.innertubex.sabr.SabrBootstrap
import com.metrolist.innertubex.sabr.SabrChunk
import com.serdarkavri.upchord.data.Http
import com.serdarkavri.upchord.data.TrackLog
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** YouTube stream extraction through InnerTubeX's live-benchmarked client catalog and cipher tiers. */
object InnerTubeXResolver {

    private const val TAG = "UpChord"

    /** A stream InnerTubeX found, and the identity its media fetch has to wear. */
    class Extracted(
        val videoId: String,
        val url: String,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double?,
        val clientName: String,
        /** InnerTubeX's catalog id for the exact client variant; what exclusions key on. */
        val profileId: String,
        val headers: Map<String, String>,
    )

    /**
     * Where the remote player config is remembered between runs — the phone's
     * SharedPreferences, a properties file on the desktop.
     */
    interface ConfigStore {
        fun getString(key: String): String?
        fun getLong(key: String): Long?
        fun putString(key: String, value: String)
        fun putLong(key: String, value: Long)
    }

    /** Whether InnerTubeX's DEBUG lines reach the track log — the phone's debug builds. */
    @Volatile
    var debugLogging: Boolean = false

    private var prefs: ConfigStore? = null
    private var poTokens: TokenProvider? = null
    private var playerDir: File? = null
    private var warmup: Job? = null

    /**
     * @param filesDir where the preprocessed EJS players are kept.
     * @param poTokenProvider the platform's BotGuard minter — the phone's
     *   WebView one. Null where there is none, which leaves the clients that
     *   need a PoToken out of the catalog.
     */
    fun init(filesDir: File, store: ConfigStore, poTokenProvider: TokenProvider?) {
        prefs = store
        poTokens = poTokenProvider
        playerDir = File(filesDir, "innertubex_players").apply { mkdirs() }
        scope.launch {
            cipherService.setPreprocessedPlayerCache(::readPlayer, ::writePlayer)
            warm(WARM_DELAY_MS)
        }
    }

    /**
     * Pays the cold costs before a track needs them: the player config, the EJS
     * solver (8.7s in QuickJS when zemer-cipher lacks the player's hash), and the
     * BotGuard WebView behind WEB_REMIX's PoToken. Measured cold, those put an
     * age-restricted track 15-20s from first audio when paid on the play path.
     */
    private fun warm(delayMs: Long) {
        warmup?.cancel()
        warmup = scope.launch {
            delay(delayMs)
            val start = MonotonicClock.nowMs()
            runCatching {
                innerTube.cookie = Innertube.cookie
                innerTube.visitorData = Innertube.ensureVisitorData()
                innerTube.locale = YouTubeLocale(gl = Innertube.currentRegion, hl = Innertube.currentLanguage)
                extractor.prewarm()
            }.onFailure { if (it is CancellationException) throw it }
                .onFailure { TrackLog.w(TAG, "InnerTubeX warm-up failed: ${it.message}") }
                .onSuccess { TrackLog.d(TAG, "InnerTubeX warmed in ${MonotonicClock.nowMs() - start}ms") }
        }
    }

    /**
     * EJS preprocessed players, kept across processes. Solving a player from
     * scratch is the 8.7s step; a preprocessed one is reused per player version,
     * so only the first launch after YouTube rotates its player pays it.
     */
    private fun readPlayer(key: String): String? =
        playerDir?.let { File(it, key) }?.takeIf { it.isFile }?.readText()

    private fun writePlayer(key: String, value: String?) {
        val dir = playerDir ?: return
        val file = File(dir, key)
        if (value == null) {
            file.delete()
            return
        }
        val tmp = File(dir, "$key.tmp")
        tmp.writeText(value)
        tmp.renameTo(file)
        // Players rotate every few days; only the newest are worth their megabytes.
        dir.listFiles()?.filter { !it.name.endsWith(".tmp") }?.sortedByDescending { it.lastModified() }
            ?.drop(KEPT_PLAYERS)?.forEach { it.delete() }
    }

    /** The installed PoToken provider, or one that can mint nothing when there is not one. */
    private val tokenProvider = object : TokenProvider {
        override val capabilities: TokenProviderCapabilities
            get() = poTokens?.capabilities ?: TokenProviderCapabilities(providers = emptySet(), usesWebView = false)

        override suspend fun getPoToken(videoId: String, visitorData: String, cookie: String?): PoTokenResult? =
            poTokens?.getPoToken(videoId, visitorData, cookie)

        override suspend fun close() {
            poTokens?.close()
        }
    }

    private val http = HttpClient(OkHttp) {
        engine { preconfigured = Http.client }
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 20_000
        }
        expectSuccess = false
    }

    /**
     * What SABR requests go through. Not [http]: that one negotiates JSON and
     * would tag every request with an `Accept: application/json` the media
     * server has no use for, on bodies that are protobuf.
     */
    private val sabrHttp = HttpClient(OkHttp) {
        engine { preconfigured = Http.client }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 20_000
        }
        expectSuccess = false
    }

    private val logger = InnerTubeLogger { event ->
        if (event.level == InnerTubeLogLevel.DEBUG && !debugLogging) return@InnerTubeLogger
        val details = if (event.details.isEmpty()) "" else event.details.entries.joinToString(prefix = " [", postfix = "]") { "${it.key}=${it.value}" }
        val line = "ITX ${event.tag}: ${event.message}$details"
        if (event.level == InnerTubeLogLevel.INFO || event.level == InnerTubeLogLevel.DEBUG) TrackLog.d(TAG, line) else TrackLog.w(TAG, line)
    }

    private val repository = object : PlayerConfigRepository {
        override val enabled: Boolean get() = prefs != null
        override val sourceUrl: String = PLAYER_CONFIG_URL
        override val defaultSourceUrl: String = PLAYER_CONFIG_URL
        override var cachedJson: String
            get() = prefs?.getString("json").orEmpty()
            set(value) { prefs?.putString("json", value) }
        override var cachedAtMs: Long
            get() = prefs?.getLong("cached_at_ms") ?: 0L
            set(value) { prefs?.putLong("cached_at_ms", value) }
        override var cachedSourceUrl: String
            get() = prefs?.getString("source_url").orEmpty()
            set(value) { prefs?.putString("source_url", value) }
        override var cachedEtag: String
            get() = prefs?.getString("etag").orEmpty()
            set(value) { prefs?.putString("etag", value) }
    }

    private val innerTube = InnerTube(http, logger = logger)
    private val remoteStore = RemotePlayerConfigStore(http, repository, logger)
    private val cipherService = YouTubeCipherService(http, remoteStore, logger)
    private val extractor = InnerTubeExtractor(
        configParser = YtConfigParserImpl(http, innerTube, remoteStore, logger),
        cipherService = cipherService,
        innerTube = innerTube,
        tokenProvider = tokenProvider,
        logger = logger,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What each minted URL was, so its fetch can be dressed and its refusal attributed. */
    private val minted = ConcurrentHashMap<String, Extracted>()

    /** Clients refused a track mid-playback, by videoId, and until when. */
    private val excluded = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    /**
     * InnerTubeX picks one format per ask and has no bitrate ceiling of its own:
     * [maxKbps] only chooses between its smallest and best rungs, and
     * [requireM4a] asks for its best AAC-in-MP4.
     *
     * [uploaded] says [videoId] is one of the signed-in user's own uploads. That
     * changes which clients InnerTubeX will use — authenticated ones only, login
     * cookies first, no embedded fallback — see [UploadedTracks].
     *
     * [premium] says the signed-in account has YouTube Premium. For an Opus ask
     * it sends InnerTubeX down the route age-restricted tracks already take:
     * the signed-in clients first, instead of the anonymous direct ask that
     * answers everything else. Only a signed-in client is offered Premium's
     * ~256kbps Opus (itag 774); the anonymous one tops out at itag 251. The
     * ask is then [AudioQuality.HIGH] — highest bitrate wins — since AUTO's
     * scoring would happily settle for 251. Signed out, InnerTubeX ignores it.
     *
     * @return a stream for [videoId], or null when every client InnerTubeX would
     *   try is refused or [skipClients] has ruled it out.
     * @throws com.metrolist.innertubex.extraction.StreamResolveException with a
     *   reason when InnerTubeX exhausted its catalog.
     */
    suspend fun extract(
        videoId: String,
        maxKbps: Int,
        skipClients: Set<String> = emptySet(),
        requireM4a: Boolean = false,
        uploaded: Boolean = false,
        premium: Boolean = false,
    ): Extracted? = withContext(TrackLog.about(videoId)) {
        extractAudio(videoId, maxKbps, skipClients, requireM4a, uploaded, premium)
    }

    private suspend fun extractAudio(
        videoId: String,
        maxKbps: Int,
        skipClients: Set<String>,
        requireM4a: Boolean,
        uploaded: Boolean,
        premium: Boolean,
    ): Extracted? {
        innerTube.cookie = Innertube.cookie
        innerTube.visitorData = Innertube.ensureVisitorData()
        innerTube.locale = YouTubeLocale(gl = Innertube.currentRegion, hl = Innertube.currentLanguage)
        // Premium's rung is ~256kbps; a ceiling under that couldn't keep it.
        val premiumOpus = premium && !requireM4a && maxKbps >= PREMIUM_OPUS_KBPS
        val stream = extractor.extract(
            videoId = videoId,
            hints = ContentHints(isUploaded = true.takeIf { uploaded })
                .withPremium(premiumOpus)
                .withStreamCapabilities(allowHls = false, allowSabr = false, allowBoundedRange = true),
            excludedClients = excludedFor(videoId) + skipClients,
            audioQuality = when {
                requireM4a -> AudioQuality.MP4
                maxKbps <= LOW_KBPS -> AudioQuality.LOW
                premiumOpus -> AudioQuality.HIGH
                else -> AudioQuality.AUTO
            },
            clientPlaybackNonce = generateClientPlaybackNonce(),
        ) ?: return null
        check(stream.sabrBootstrap == null) { "SABR is not supported by this playback engine" }
        val mime = stream.mimeType.orEmpty()
        val extracted = Extracted(
            videoId = videoId,
            url = stream.audioUrl,
            kbps = (stream.bitrate ?: 0) / 1000,
            mimeType = if (stream.codecs.isNullOrBlank()) mime else "$mime; codecs=\"${stream.codecs}\"",
            loudnessDb = stream.loudnessDb,
            clientName = stream.clientName,
            profileId = stream.profileId,
            headers = stream.headers,
        )
        if (minted.size >= MAX_REMEMBERED) minted.clear()
        minted[extracted.url] = extracted
        return extracted
    }

    /**
     * A track YouTube will only hand over through SABR, the streaming protocol
     * its web player speaks, instead of as a URL that can be fetched.
     *
     * There is nothing to put in a request header here: the session, the PoToken
     * and the server's own configuration all travel inside [bootstrap], and the
     * bytes arrive through [sabrChunks] rather than from a URL.
     */
    class SabrPlan(
        val videoId: String,
        val bootstrap: SabrBootstrap,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double?,
        /** InnerTubeX's catalog id for the client that minted [bootstrap]; what a refusal skips. */
        val profileId: String,
        /** Mints the streaming PoToken the server asks for part-way through, when [bootstrap] carries none. */
        val tokenSupplier: (suspend () -> ByteArray?)?,
    )

    /**
     * The SABR session for [videoId], for when no client will give a plain URL.
     *
     * SABR is asked for alone (`sabrFirst`) rather than alongside URLs: this is
     * only reached after the URL walk has found nothing, and a second walk that
     * could again settle on a refused URL would repeat that failure instead of
     * trying the one route not yet tried.
     *
     * @return null when no client offered a SABR session, or the ones that did
     *   are ruled out by [skipClients].
     * @throws com.metrolist.innertubex.extraction.StreamResolveException with a
     *   reason when InnerTubeX exhausted its catalog.
     */
    @OptIn(ExperimentalSabrApi::class)
    suspend fun extractSabr(
        videoId: String,
        maxKbps: Int,
        skipClients: Set<String> = emptySet(),
        uploaded: Boolean = false,
        premium: Boolean = false,
    ): SabrPlan? {
        innerTube.cookie = Innertube.cookie
        innerTube.visitorData = Innertube.ensureVisitorData()
        innerTube.locale = YouTubeLocale(gl = Innertube.currentRegion, hl = Innertube.currentLanguage)
        val stream = extractor.extract(
            videoId = videoId,
            hints = ContentHints(isUploaded = true.takeIf { uploaded }, sabrFirst = true)
                .withPremium(premium && maxKbps >= PREMIUM_OPUS_KBPS)
                .withStreamCapabilities(allowHls = false, allowSabr = true, allowBoundedRange = true),
            excludedClients = excludedFor(videoId) + skipClients,
            audioQuality = when {
                maxKbps <= LOW_KBPS -> AudioQuality.LOW
                else -> AudioQuality.AUTO
            },
            clientPlaybackNonce = generateClientPlaybackNonce(),
        ) ?: return null
        val bootstrap = stream.sabrBootstrap ?: return null
        val mime = stream.mimeType?.takeIf { it.isNotBlank() } ?: bootstrap.mimeType
        val kbps = (stream.bitrate ?: 0).takeIf { it > 0 }?.div(1000)
            ?: bootstrap.contentLengthBytes?.takeIf { bootstrap.durationMs > 0 }
                ?.let { (it * 8 / bootstrap.durationMs).toInt() }
            ?: 0
        return SabrPlan(
            videoId = videoId,
            bootstrap = bootstrap,
            kbps = kbps,
            mimeType = if (stream.codecs.isNullOrBlank()) mime else "$mime; codecs=\"${stream.codecs}\"",
            loudnessDb = stream.loudnessDb,
            profileId = stream.profileId,
            tokenSupplier = streamingTokenSupplier(bootstrap),
        )
    }

    /**
     * [plan]'s audio as the contiguous bytes of one file, from the start.
     *
     * Chunks arrive in order with `startRange` naming where each belongs, so a
     * consumer that appends them has the same file a plain download would have
     * written. Not paced against playback: the point is to have the bytes the
     * player is waiting on as soon as the network can bring them.
     */
    @OptIn(ExperimentalSabrApi::class)
    fun sabrChunks(plan: SabrPlan): Flow<SabrChunk> =
        SabrAudioStream(
            httpClient = sabrHttp,
            bootstrap = plan.bootstrap,
            maxRequestsWithoutProgress = 3,
            tokenSupplier = plan.tokenSupplier,
            logger = logger,
        ).chunks()

    /** Tells the PoToken provider its attestation was refused, so the next mint starts afresh. */
    suspend fun invalidateAttestation() {
        runCatching { poTokens?.invalidateAttestation() }
    }

    /**
     * The streaming PoToken for [bootstrap], decoded to the bytes SABR carries,
     * or null when it already holds one or nothing here can mint one.
     *
     * Called by the stream when the server asks for a streaming token, so it is
     * minted on demand rather than up front.
     */
    private fun streamingTokenSupplier(bootstrap: SabrBootstrap): (suspend () -> ByteArray?)? {
        if (bootstrap.poToken != null || poTokens == null) return null
        return supplier@{
            val provider = poTokens ?: return@supplier null
            val visitor = bootstrap.tokenVisitorData?.takeIf { it.isNotBlank() }
                ?: Innertube.ensureVisitorData()
                ?: return@supplier null
            val result = provider.getPoToken(bootstrap.videoId, visitor, null)
            if (result == null || result.visitorData != visitor) return@supplier null
            val token = result.streamingDataToken
            if (token.isBlank() || token.length > MAX_STREAMING_TOKEN_CHARS) return@supplier null
            // URL-safe on the wire from some providers, standard from others.
            val standard = token.replace('-', '+').replace('_', '/')
            runCatching {
                java.util.Base64.getDecoder()
                    .decode(standard.padEnd(standard.length + (4 - standard.length % 4) % 4, '='))
            }.getOrNull()?.takeIf { it.isNotEmpty() && it.size <= MAX_STREAMING_TOKEN_BYTES }
        }
    }

    /** A music video's picture: a video-only stream, and the identity its fetch has to wear. */
    class VideoStream(
        val videoId: String,
        val url: String,
        val width: Int,
        val height: Int,
        val mimeType: String,
        val headers: Map<String, String>,
        /** Every height this video is offered at, largest first — what a quality picker lists. */
        val heights: List<Int>,
        /** InnerTubeX's catalog id for the client that minted [url]; what a refusal skips. */
        val profileId: String,
    ) {
        val aspect: Float get() = if (height > 0) width.toFloat() / height else 0f
    }

    /**
     * The picture for [videoId], at most [maxHeight] tall, for the player to
     * show over its own audio — as the web player's videoDeck does. The audio
     * this resolves alongside is ignored: the main player already has its own.
     *
     * [ageRestricted] matters more for video than for audio: asked for video,
     * InnerTubeX ranks the TV, VR and iOS clients first and WEB_REMIX last, and
     * several of those front-runners can't serve an age-gated video at all, so
     * the request budget goes on `LOGIN_REQUIRED`s. Saying so drops them, puts
     * the signed-in clients first and retries a refused one with a fresh PoToken.
     *
     * @param skipClients profiles refused for this picture already.
     * @return null when InnerTubeX found no video-only stream, which for a
     *   catalogue track (a still image as its "video") is the normal answer.
     * @throws com.metrolist.innertubex.extraction.StreamResolveException with
     *   [AGE_RESTRICTED][com.metrolist.innertubex.extraction.StreamResolveException.Reason.AGE_RESTRICTED]
     *   when every client asked was turned away by the age gate.
     */
    suspend fun extractVideo(
        videoId: String,
        maxHeight: Int,
        skipClients: Set<String> = emptySet(),
        ageRestricted: Boolean = false,
        visionOsFirst: Boolean = true,
    ): VideoStream? = withContext(TrackLog.about(videoId)) {
        resolveVideo(videoId, maxHeight, skipClients, ageRestricted, visionOsFirst)
    }

    private suspend fun resolveVideo(
        videoId: String,
        maxHeight: Int,
        skipClients: Set<String>,
        ageRestricted: Boolean,
        visionOsFirst: Boolean,
    ): VideoStream? {
        innerTube.cookie = Innertube.cookie
        innerTube.visitorData = Innertube.ensureVisitorData()
        innerTube.locale = YouTubeLocale(gl = Innertube.currentRegion, hl = Innertube.currentLanguage)
        val excludedClients = excludedFor(videoId) + skipClients
        fun hints(overrideId: String?) = ContentHints(
            isAgeRestricted = true.takeIf { ageRestricted },
            wantVideo = true,
            playbackClientOverrideId = overrideId,
            maxVideoHeight = maxHeight,
        ).withStreamCapabilities(allowHls = false, allowSabr = false, allowBoundedRange = true)
        // visionOS first, when the listener leaves it on: it is the client the
        // audio already plays through without a token, and asking the others
        // first cost a walk of the token-bound ones (and their watch-page and
        // embedded retries) before every picture. Not for an age-gated video,
        // which it cannot serve.
        val first = if (visionOsFirst && !ageRestricted) videoFallback(videoId, excludedClients, ::hints) else null
        var failure: StreamResolveException? = null
        val automatic = first ?: try {
            extractor.extract(
                videoId = videoId,
                hints = hints(null),
                excludedClients = excludedClients,
                audioQuality = AudioQuality.LOW,
                clientPlaybackNonce = generateClientPlaybackNonce(),
            )
        } catch (e: StreamResolveException) {
            if (ageRestricted || e.reason in FINAL_VIDEO_REASONS) throw e
            failure = e
            null
        }
        val stream = automatic?.takeIf { it.videoUrl != null }
            ?: (if (visionOsFirst && !ageRestricted) null else videoFallback(videoId, excludedClients, ::hints))
            ?: failure?.let { throw it }
            ?: return null
        // A live broadcast's video-only URL is a window that ends in seconds,
        // like its audio one; no picture beats a frozen one.
        val url = stream.videoUrl?.takeUnless(StreamResolver::isLiveUrl) ?: return null
        val width = stream.videoWidth ?: 0
        val height = stream.videoHeight ?: 0
        val mime = stream.videoMimeType.orEmpty()
        TrackLog.d(
            TAG,
            "video: ${width}x$height $mime ${stream.videoCodecs.orEmpty()} via ${stream.profileId}" +
                if (ageRestricted) " (age-restricted)" else "",
            about = videoId,
        )
        return VideoStream(
            videoId = videoId,
            url = url,
            width = width,
            height = height,
            mimeType = mime,
            headers = stream.headers,
            heights = (stream.availableVideoHeights.orEmpty() + height)
                .filter { it > 0 }
                .distinct()
                .sortedDescending(),
            profileId = stream.profileId,
        )
    }

    /**
     * The picture from the visionOS clients, asked for by name.
     *
     * InnerTubeX leaves them out of an automatic video ask (it has only verified
     * them for audio), which leaves WEB_REMIX and TVHTML5_SIMPLY: both need a
     * PoToken, and when the minted one is short both are refused. visionOS is
     * the client the audio already plays through without a token, and it hands
     * back the video formats of the same response, so a named ask finds the
     * picture the automatic one could not.
     */
    private suspend fun videoFallback(
        videoId: String,
        excludedClients: Set<String>,
        hints: (String?) -> ContentHints,
    ): com.metrolist.innertubex.extraction.ExtractedStream? {
        for (client in VIDEO_FALLBACK_CLIENTS) {
            if (excludedClients.any { it == client || it.startsWith(client + "__") }) continue
            val stream = try {
                extractor.extract(
                    videoId = videoId,
                    hints = hints(client),
                    excludedClients = excludedClients,
                    audioQuality = AudioQuality.LOW,
                    clientPlaybackNonce = generateClientPlaybackNonce(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TrackLog.d(TAG, "video: $client gave no picture: ${e.message}", about = videoId)
                null
            }
            if (stream?.videoUrl != null) return stream
        }
        return null
    }

    /**
     * A picture's URL was refused mid-playback: the same signal [onRefused]
     * acts on for audio, minus the exclusion — the picture keeps its own, so a
     * video-only refusal doesn't bench a client the audio is fine on.
     */
    fun onVideoRefused() {
        scope.launch { runCatching { cipherService.refreshAfterStreamRejection() } }
    }

    private val _sessionGeneration = MutableStateFlow(0)

    /**
     * Bumped on every sign-in and sign-out, so what's remembered against the
     * old session elsewhere (the picture's "no video here" verdicts) can tell
     * it is stale.
     */
    val sessionGeneration: StateFlow<Int> = _sessionGeneration.asStateFlow()

    /** Headers the media fetch for [url] must carry, when InnerTubeX minted it. */
    fun headersFor(url: String): Map<String, String>? = minted[url]?.headers

    /**
     * Records that googlevideo refused [url] mid-playback.
     *
     * @return the videoId it was minted for, or null when InnerTubeX did not mint it.
     */
    fun onRefused(url: String): String? {
        val refused = minted.remove(url) ?: return null
        exclude(refused.videoId, refused.profileId)
        // A refused ciphered URL is the signal the remote cipher config may be stale; it has its own cooldown.
        scope.launch { runCatching { cipherService.refreshAfterStreamRejection() } }
        return refused.videoId
    }

    fun exclude(videoId: String, profileId: String) {
        TrackLog.w(TAG, "InnerTubeX: $profileId refused $videoId; skipping it for this track", about = videoId)
        excluded.getOrPut(videoId) { ConcurrentHashMap() }[profileId] = MonotonicClock.nowMs() + EXCLUDE_MS
    }

    fun onSessionChanged() {
        excluded.clear()
        minted.clear()
        // A new cookie or visitor means a new player config and PoToken binding.
        if (prefs != null) warm(0)
        _sessionGeneration.update { it + 1 }
    }

    private fun excludedFor(videoId: String): Set<String> {
        val entries = excluded[videoId] ?: return emptySet()
        val now = MonotonicClock.nowMs()
        entries.entries.removeAll { it.value <= now }
        return entries.keys.toSet()
    }

    /** Named clients asked for a picture when the automatic ask found none, in order. */
    private val VIDEO_FALLBACK_CLIENTS = listOf("VISIONOS_0_1", "VISIONOS")

    /** Verdicts no other client would change: the network is down, or the age gate (asked again as such). */
    private val FINAL_VIDEO_REASONS = setOf(
        StreamResolveException.Reason.NETWORK,
        StreamResolveException.Reason.AGE_RESTRICTED,
    )

    private const val PLAYER_CONFIG_URL =
        "https://raw.githubusercontent.com/ZemerTeam/zemer-cipher/master/library/src/main/assets/player_configs.json"
    private const val LOW_KBPS = 64
    /** Itag 774, Premium's Opus rung. */
    private const val PREMIUM_OPUS_KBPS = 256
    private const val EXCLUDE_MS = 10 * 60 * 1000L
    private const val MAX_REMEMBERED = 64

    private const val MAX_STREAMING_TOKEN_CHARS = 21_848
    private const val MAX_STREAMING_TOKEN_BYTES = 16 * 1024
    /** Off the cold-start path; the first tap on a track is rarely sooner. */
    private const val WARM_DELAY_MS = 2_000L
    private const val KEPT_PLAYERS = 3
}
