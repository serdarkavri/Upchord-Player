package com.serdarkavri.upchord.playback.audio

import android.os.SystemClock
import com.serdarkavri.upchord.data.VideoAiSignals
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.settings.AppSettings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-layer AI-generated track & AI Cover guard (v3):
 * 1) Instant metadata, channel branding, and persistent [AiBlockStore] filter
 *    (word-boundary safe: catches explicit AI/Suno/Udio/RVC/So-VITS/Kits.ai/Turkish cover markers
 *    while preserving legitimate human/acoustic/live/instrumental covers)
 * 2) YouTube watch-page deep verification (hidden `keywords` tags, description disclosures,
 *    and YouTube's official "Altered or synthetic content" badge)
 * 3) Pure-Rust dual-channel (Mid/Side) 1024-pt FFT forensics fed from [AudioEnhancerProcessor]:
 *    separately scores full generative tracks (`genScore`) and AI vocal covers (`coverScore`)
 *    across up to 40 s so instrumental intros never blind the detector.
 */
internal object AiSongGuard {
    const val METADATA_SCORE = 95
    const val SYNTHETIC_BADGE_SCORE = 96
    const val TAGS_SCORE = 94
    const val CHANNEL_SCORE = 93
    const val DESCRIPTION_SCORE = 92

    const val GEN_THRESHOLD_BALANCED = 85
    const val GEN_THRESHOLD_STRICT = 76
    const val GEN_THRESHOLD_OFFICIAL_BALANCED = 92
    const val GEN_THRESHOLD_OFFICIAL_STRICT = 86
    const val COVER_THRESHOLD_BALANCED = 82
    const val COVER_THRESHOLD_STRICT = 76
    const val COVER_THRESHOLD_OFFICIAL_BALANCED = 90
    const val COVER_THRESHOLD_OFFICIAL_STRICT = 84
    const val COVER_SUSPICIOUS_THRESHOLD_BALANCED = 72
    const val COVER_SUSPICIOUS_THRESHOLD_STRICT = 66
    const val MIN_VOCAL_WINDOWS_FOR_COVER = 160

    private const val MAX_CONSECUTIVE_SKIPS = 5
    private const val ACTION_DEBOUNCE_MS = 1_500L

    private val EXPLICIT_AI_REGEX = Regex(
        pattern = """(?i)(?:\b(?:ai\s+cover|a\.i\.\s+cover|ai\s+version|ai\s+versiyon|ai\s+generated|ai\s+song|ai\s+songs|ai\s+music|ai\s+remix|ai\s+track|ai\s+vocal|ai\s+vocals|ai\s+singer|ai\s+artist|ai\s+band|ai\s+mashup|ai\s+duet|ai\s+düet|ai\s+duet|ai\s+ses|ai\s+seslendirme|ai\s+yorum|ai\s+yorumu|ai\s+klip|ai\s+klibi|cover\s+ai|versiyon\s+ai|version\s+ai|futuristic\s+ai|made\s+with\s+ai|created\s+with\s+ai|generated\s+by\s+ai|generated\s+with\s+ai|by\s+ai|yapay\s+zeka|yapay\s+zekâ|yapay\s+zekayla|yapay\s+ses|ses\s+klonu|ses\s+klonlama|yz\s+cover|yz\s+şarkı|yz\s+sarki|yz\s+müzik|yz\s+muzik|ai\s+şarkı|ai\s+sarki|ai\s+müzik|ai\s+muzik|ai\s+türkü|ai\s+turku|suno|suno\s*ai|suno\s*v[2-9]|udio|udio\s*ai|udio\s*v[1-9]|riffusion|musicgen|boomy|mubert|aiva|producer\.ai|ace-step|diffrhythm|stable\s+audio|lyria|made\s+with\s+suno|made\s+with\s+udio|rvc\s+cover|rvc\s+v[12]|rvc\s+model|so-vits|sovits|diff-svc|applio|kits\.ai|kits\s+ai|weights\.gg|jammable|voicify|covers\.ai|musicfy|lalals|uberduck|fineshare|revocalize|elevenlabs|voice\s+clone|voice\s+model)\b|[\(\[\{]\s*a\.?i\.?\s*[\)\]\}]|(?:^|[\s|\-•/])a\.?i\.?\s*(?:cover|versiyon|version|remix|ses|müzik|muzik|şarkı|sarki)\b|(?:[\|\-•/]\s*a\.?i\.?\s*$)|#(?:aimusic|aisong|aicover|suno|sunoai|udio|rvc|rvccover|yapayzeka|yapayzekacover|yapayzekamüzik|yapayzekamuzik)\b)""",
    )

    private val CHANNEL_AI_REGEX = Regex(
        pattern = """(?i)(?:\b(?:ai\s+covers?|ai\s+music|ai\s+songs?|ai\s+records?|ai\s+studio|ai\s+radio|ai\s+tunes|ai\s+beats|yapay\s+zeka|yapay\s+zekâ|suno|udio|rvc|voice\s+clone|ses\s+klon)\b|(?:^a\.?i\.?\s+)|(?:\s+a\.?i\.?$))""",
    )

    private val DESCRIPTION_AI_REGEX = Regex(
        pattern = """(?i)(?:\b(?:suno|suno\.ai|suno\.com|udio|udio\.ai|udio\.com|riffusion|musicgen|boomy|mubert|aiva|producer\.ai|kits\.ai|weights\.gg|jammable|voicify|covers\.ai|musicfy|lalals|uberduck|applio|elevenlabs|so-vits|sovits|rvc\s+v[12]|rvc\s+model|rvc\s+cover|diff-svc|voice\s+clone|ses\s+klon|ses\s+klonlama|ai\s+cover|ai\s+süreci|ai\s+sureci|ai\s+teknolojisi|ai\s+ile\s+yap|ai\s+is\s+used|generated\s+(?:with|by|using)\s+ai|made\s+with\s+(?:suno|udio|ai|rvc)|created\s+with\s+(?:suno|udio|ai|rvc)|yapay\s+zeka|yapay\s+zekâ|altered\s+or\s+synthetic\s+content|değiştirilmiş\s+veya\s+sentetik\s+içerik)\b|#(?:aimusic|aisong|aicover|suno|sunoai|udio|rvc|yapayzeka|yapayzekacover)\b)""",
    )

    private val SUSPICIOUS_COVER_REGEX = Regex(
        pattern = """(?i)\b(?:cover|versiyon|version|sesinden|sesiyle|söylüyor|soyluyor|okuyor|yorumu|tribute|düet|duet|mashup|parodi|parody|söyleseydi|soyleseydi|söylerse|soylerse|okursa|okusaydı|okusaydi)\b""",
    )

    private val HUMAN_COVER_SAFE_REGEX = Regex(
        pattern = """(?i)\b(?:acoustic\s+cover|akustik\s+cover|live\s+cover|canlı\s+cover|canli\s+cover|piano\s+cover|piyano\s+cover|guitar\s+cover|gitar\s+cover|violin\s+cover|keman\s+cover|drum\s+cover|bass\s+cover|cello\s+cover|flute\s+cover|ney\s+cover|bağlama\s+cover|baglama\s+cover|fingerstyle|unplugged|orchestral\s+cover|instrumental\s+cover)\b""",
    )

    private val OFFICIAL_LABEL_RELEASE_REGEX = Regex(
        pattern = """(?i)(?:provided\s+to\s+youtube\s+by|auto-generated\s+by\s+youtube)""",
    )

    data class Verdict(
        val reason: String,
        val score: Int,
    )

    data class AudioMetrics(
        val combined: Int = -1,
        val cover: Int = -1,
        val generative: Int = -1,
        val vocalWindows: Int = 0,
    )

    private val currentTrackId = AtomicReference<String?>(null)
    private val latestMetrics = AtomicReference(AudioMetrics())
    private val consecutiveSkips = AtomicInteger(0)
    private val lastActionVideoId = AtomicReference<String?>(null)
    private val lastActionAtMs = AtomicLong(0L)
    private val sessionBlockedTracks = ConcurrentHashMap<String, Verdict>()
    private val userAllowedTracks = ConcurrentHashMap.newKeySet<String>()
    private val verifiedOfficialTracks = ConcurrentHashMap.newKeySet<String>()
    private val watchChecked = ConcurrentHashMap.newKeySet<String>()
    private val watchVerdicts = ConcurrentHashMap<String, Verdict>()

    fun isExplicitAiText(vararg fields: String?): Boolean {
        for (field in fields) {
            val trimmed = field?.trim()
            if (!trimmed.isNullOrEmpty() && EXPLICIT_AI_REGEX.containsMatchIn(trimmed)) {
                return true
            }
        }
        return false
    }

    fun isAiChannelName(channel: String?): Boolean =
        !channel.isNullOrBlank() && CHANNEL_AI_REGEX.containsMatchIn(channel.trim())

    /**
     * True for rows that look like unofficial covers/impersonations (e.g.
     * "Sanatçı - Şarkı (Cover)" or "X sesinden Y") without an obvious human
     * acoustic/live/instrument label. Eligible for background YouTube watch
     * tag/disclosure verification and stricter Rust vocal cover scoring.
     */
    fun isSuspiciousCoverCandidate(title: String?, artist: String? = null): Boolean {
        val combined = listOfNotNull(title, artist).joinToString(" ").trim()
        if (combined.isEmpty()) return false
        if (HUMAN_COVER_SAFE_REGEX.containsMatchIn(combined)) return false
        return SUSPICIOUS_COVER_REGEX.containsMatchIn(combined)
    }

    fun shouldHideFromSearch(
        videoId: String?,
        title: String?,
        artist: String?,
        album: String? = null,
        artistId: String? = null,
    ): Boolean {
        if (AiBlockStore.isBlocked(videoId, artistId, artist)) return true
        if (!videoId.isNullOrBlank() && sessionBlockedTracks.containsKey(videoId)) return true
        if (isExplicitAiText(title, artist, album)) return true
        if (isAiChannelName(artist)) return true
        return false
    }

    fun shouldHideFromDiscovery(song: Song): Boolean {
        if (!AppSettings.rustAiBlockEnabled.value) return false
        return shouldHideFromSearch(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            album = song.albumName,
            artistId = song.artistId,
        )
    }

    fun shouldHideSuggestion(suggestion: String): Boolean {
        if (!AppSettings.rustAiBlockEnabled.value) return false
        return isExplicitAiText(suggestion)
    }

    fun metadataScore(title: String, artist: String, album: String?): Int = when {
        isExplicitAiText(title, artist, album) -> METADATA_SCORE
        isAiChannelName(artist) -> CHANNEL_SCORE
        else -> 0
    }

    fun descriptionScore(description: String?): Int =
        if (!description.isNullOrBlank() && DESCRIPTION_AI_REGEX.containsMatchIn(description)) {
            DESCRIPTION_SCORE
        } else {
            0
        }

    /** Evaluates scraped YouTube watch-page signals (synthetic badge, hidden keywords, description, channel). */
    fun evaluateWatchSignals(
        videoId: String,
        signals: VideoAiSignals?,
    ): Verdict? {
        if (videoId.isBlank() || signals == null) return null
        val verdict = when {
            signals.syntheticContentDisclosed ->
                Verdict(reason = "youtube-synthetic", score = SYNTHETIC_BADGE_SCORE)
            signals.keywords.any { kw ->
                EXPLICIT_AI_REGEX.containsMatchIn(kw) || DESCRIPTION_AI_REGEX.containsMatchIn(kw)
            } ->
                Verdict(reason = "youtube-tags", score = TAGS_SCORE)
            descriptionScore(signals.description) >= DESCRIPTION_SCORE ->
                Verdict(reason = "description", score = DESCRIPTION_SCORE)
            isAiChannelName(signals.author) ->
                Verdict(reason = "ai-channel", score = CHANNEL_SCORE)
            else -> null
        }
        if (verdict == null) {
            val desc = signals.description
            if (!desc.isNullOrBlank() &&
                OFFICIAL_LABEL_RELEASE_REGEX.containsMatchIn(desc)
            ) {
                if (verifiedOfficialTracks.size >= 512) verifiedOfficialTracks.clear()
                verifiedOfficialTracks.add(videoId)
            }
            return null
        }

        watchVerdicts[videoId] = verdict
        sessionBlockedTracks[videoId] = verdict
        AiBlockStore.recordBlockedVideo(
            videoId = videoId,
            reason = verdict.reason,
            score = verdict.score,
            channelId = signals.channelId,
            channelName = signals.author,
            isExplicitOrDisclosure = true,
            immediateChannelBlock = isAiChannelName(signals.author),
        )
        return verdict
    }

    fun claimWatchCheck(videoId: String): Boolean {
        if (videoId.isBlank()) return false
        if (watchChecked.size >= 512) {
            watchChecked.clear()
            watchVerdicts.clear()
        }
        return watchChecked.add(videoId)
    }

    fun publishWatchSignals(videoId: String, signals: VideoAiSignals?): Verdict? =
        evaluateWatchSignals(videoId, signals)

    fun onTrackChanged(videoId: String?) {
        val prev = currentTrackId.getAndSet(videoId)
        if (prev != videoId) {
            latestMetrics.set(AudioMetrics())
        }
    }

    fun publishAudioScore(score: Int) {
        if (score in 0..100) {
            latestMetrics.set(AudioMetrics(combined = score, generative = score))
        }
    }

    fun publishAudioMetrics(combined: Int, cover: Int, generative: Int, vocalWindows: Int) {
        if (combined in 0..100 || cover in 0..100 || generative in 0..100) {
            latestMetrics.set(
                AudioMetrics(
                    combined = combined,
                    cover = cover,
                    generative = generative,
                    vocalWindows = vocalWindows,
                ),
            )
        }
    }

    fun currentAudioScore(): Int = latestMetrics.get().combined

    fun currentAudioMetrics(): AudioMetrics = latestMetrics.get()

    fun resetSkipStreak() {
        consecutiveSkips.set(0)
    }

    /**
     * When the listener explicitly re-selects a track that was skipped ONLY by
     * heuristic Rust audio analysis, treat that as a manual false-positive
     * override and allow it for the rest of the session. Explicit metadata /
     * YouTube synthetic disclosures remain blocked.
     */
    fun onUserSelectedTrack(videoId: String?) {
        if (videoId.isNullOrBlank()) return
        val existing = sessionBlockedTracks[videoId]
        if (existing != null && existing.reason.startsWith("rust-")) {
            sessionBlockedTracks.remove(videoId)
            AiBlockStore.removeVideo(videoId)
            userAllowedTracks.add(videoId)
            consecutiveSkips.set(0)
        }
    }

    /** Test-only / settings clear reset for in-memory session caches. */
    fun clearSessionState() {
        sessionBlockedTracks.clear()
        userAllowedTracks.clear()
        verifiedOfficialTracks.clear()
        watchChecked.clear()
        watchVerdicts.clear()
        latestMetrics.set(AudioMetrics())
        consecutiveSkips.set(0)
        lastActionVideoId.set(null)
        lastActionAtMs.set(0L)
    }

    /**
     * Evaluates the currently playing track. Returns a non-null [Verdict] when
     * the track should be skipped/paused, or null if clean / still analyzing / skip cap reached.
     */
    fun evaluateForSkip(
        videoId: String,
        title: String,
        artist: String,
        album: String?,
        positionMs: Long,
        strict: Boolean = false,
        artistId: String? = null,
        isVideo: Boolean = false,
    ): Verdict? {
        if (videoId.isBlank()) return null
        val now = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.currentTimeMillis())
        if (lastActionVideoId.get() == videoId && (now - lastActionAtMs.get()) < ACTION_DEBOUNCE_MS) {
            return null
        }
        if (consecutiveSkips.get() >= MAX_CONSECUTIVE_SKIPS) return null

        sessionBlockedTracks[videoId]?.let { cached ->
            if (!cached.reason.startsWith("rust-") || videoId !in userAllowedTracks) {
                return cached
            }
        }
        AiBlockStore.getBlockedVideo(videoId)?.let { stored ->
            return Verdict(reason = stored.reason, score = stored.score)
        }
        if (AiBlockStore.isChannelBlocked(artistId, artist)) {
            return Verdict(reason = "ai-channel", score = CHANNEL_SCORE)
        }

        val meta = metadataScore(title, artist, album)
        if (meta >= CHANNEL_SCORE) {
            val reason = if (meta >= METADATA_SCORE) "metadata" else "ai-channel"
            return Verdict(reason = reason, score = meta)
        }

        watchVerdicts[videoId]?.let { return it }

        if (videoId in userAllowedTracks) return null

        if (currentTrackId.get() == videoId) {
            val metrics = latestMetrics.get()
            val suspiciousCover = isSuspiciousCoverCandidate(title, artist)
            val isOfficialAlbumTrack = !album.isNullOrBlank() && !isVideo && !suspiciousCover
            val isVerifiedLabel = videoId in verifiedOfficialTracks

            val genThreshold = when {
                isOfficialAlbumTrack && strict -> GEN_THRESHOLD_OFFICIAL_STRICT
                isOfficialAlbumTrack -> GEN_THRESHOLD_OFFICIAL_BALANCED
                strict -> GEN_THRESHOLD_STRICT
                else -> GEN_THRESHOLD_BALANCED
            }
            val coverThreshold = when {
                suspiciousCover && strict -> COVER_SUSPICIOUS_THRESHOLD_STRICT
                suspiciousCover -> COVER_SUSPICIOUS_THRESHOLD_BALANCED
                isOfficialAlbumTrack && strict -> COVER_THRESHOLD_OFFICIAL_STRICT
                isOfficialAlbumTrack -> COVER_THRESHOLD_OFFICIAL_BALANCED
                strict -> COVER_THRESHOLD_STRICT
                else -> COVER_THRESHOLD_BALANCED
            }

            if (!isVerifiedLabel &&
                metrics.vocalWindows >= MIN_VOCAL_WINDOWS_FOR_COVER &&
                metrics.cover >= coverThreshold
            ) {
                return Verdict(reason = "rust-ai-cover", score = metrics.cover)
            }
            if (metrics.generative >= genThreshold) {
                return Verdict(reason = "rust-ai-gen", score = metrics.generative)
            }
            if (positionMs > 42_000L && metrics.combined in 0 until minOf(genThreshold, coverThreshold)) {
                consecutiveSkips.set(0)
            }
        }
        return null
    }

    fun markBlocked(
        videoId: String,
        verdict: Verdict,
        channelId: String? = null,
        channelName: String? = null,
    ) {
        if (sessionBlockedTracks.size >= 512) {
            sessionBlockedTracks.clear()
        }
        sessionBlockedTracks[videoId] = verdict
        lastActionVideoId.set(videoId)
        lastActionAtMs.set(runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.currentTimeMillis()))
        consecutiveSkips.incrementAndGet()

        val explicit = verdict.reason in setOf(
            "metadata",
            "description",
            "youtube-tags",
            "youtube-synthetic",
            "ai-channel",
        )
        AiBlockStore.recordBlockedVideo(
            videoId = videoId,
            reason = verdict.reason,
            score = verdict.score,
            channelId = channelId,
            channelName = channelName,
            isExplicitOrDisclosure = explicit,
            immediateChannelBlock = verdict.reason == "ai-channel",
        )
    }
}
