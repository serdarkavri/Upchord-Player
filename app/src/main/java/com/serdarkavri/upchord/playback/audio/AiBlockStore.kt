package com.serdarkavri.upchord.playback.audio

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class AiCacheStats(
    val blockedVideoCount: Int = 0,
    val blockedChannelCount: Int = 0,
)

/**
 * Persistent on-device memory for AI-generated tracks, AI covers, and repeat
 * AI uploader channels.
 *
 * - Blocked video IDs survive restarts (LRU capped at [MAX_BLOCKED_VIDEOS]).
 * - Uploader channels accumulate strikes: 2 explicit/disclosure hits (or 3
 *   Rust audio forensics hits) promote the channel to the persistent channel
 *   blocklist so future uploads vanish immediately from search and discovery.
 * - Safe to call in JVM unit tests without [init]: operates purely in memory
 *   until [init] binds a [SharedPreferences] file.
 */
internal object AiBlockStore {
    private const val PREFS_NAME = "upchord_ai_block_cache"
    private const val KEY_VIDEOS = "blocked_videos"
    private const val KEY_CHANNEL_IDS = "blocked_channel_ids"
    private const val KEY_CHANNEL_NAMES = "blocked_channel_names"
    private const val KEY_EXPLICIT_STRIKES = "explicit_strikes"
    private const val KEY_AUDIO_STRIKES = "audio_strikes"
    private const val MAX_BLOCKED_VIDEOS = 2_000
    private const val MAX_BLOCKED_CHANNELS = 500
    const val EXPLICIT_STRIKES_TO_BLOCK_CHANNEL = 2
    const val AUDIO_STRIKES_TO_BLOCK_CHANNEL = 3

    private val GENERIC_CHANNEL_NAMES = setOf(
        "various artists",
        "unknown",
        "unknown artist",
        "topic",
        "music",
        "official",
        "artist",
    )

    data class StoredVideo(
        val reason: String,
        val score: Int,
        val updatedAtMs: Long,
    )

    @Volatile
    private var prefs: SharedPreferences? = null

    private val blockedVideos = ConcurrentHashMap<String, StoredVideo>()
    private val blockedChannelIds = ConcurrentHashMap.newKeySet<String>()
    private val blockedChannelNames = ConcurrentHashMap.newKeySet<String>()
    private val explicitStrikes = ConcurrentHashMap<String, MutableSet<String>>()
    private val audioStrikes = ConcurrentHashMap<String, MutableSet<String>>()

    private val _stats = MutableStateFlow(AiCacheStats())
    val stats: StateFlow<AiCacheStats> = _stats.asStateFlow()

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = store
        val purged = loadFromPrefs(store)
        publishStats()
        if (purged) persist()
    }

    fun removeVideo(videoId: String) {
        if (videoId.isBlank()) return
        if (blockedVideos.remove(videoId) != null) {
            publishStats()
            persist()
        }
    }

    fun getBlockedVideo(videoId: String): StoredVideo? {
        if (videoId.isBlank()) return null
        return blockedVideos[videoId]
    }

    fun isChannelBlocked(channelId: String?, channelName: String?): Boolean {
        val normId = normalizeChannelId(channelId)
        if (normId != null && normId in blockedChannelIds) return true
        val normName = normalizeChannelName(channelName)
        if (normName != null && normName in blockedChannelNames) return true
        return false
    }

    fun isBlocked(videoId: String?, channelId: String? = null, channelName: String? = null): Boolean {
        if (!videoId.isNullOrBlank() && blockedVideos.containsKey(videoId)) return true
        return isChannelBlocked(channelId, channelName)
    }

    fun recordBlockedVideo(
        videoId: String,
        reason: String,
        score: Int,
        channelId: String? = null,
        channelName: String? = null,
        isExplicitOrDisclosure: Boolean = false,
        immediateChannelBlock: Boolean = false,
    ) {
        if (videoId.isBlank()) return
        // Only persist explicit metadata / YouTube disclosure blocks to disk so
        // pure heuristic audio false positives never permanently lock out a song.
        if (!isExplicitOrDisclosure) return
        if (blockedVideos.size >= MAX_BLOCKED_VIDEOS && !blockedVideos.containsKey(videoId)) {
            evictOldestVideos()
        }
        blockedVideos[videoId] = StoredVideo(
            reason = reason,
            score = score,
            updatedAtMs = System.currentTimeMillis(),
        )

        val normId = normalizeChannelId(channelId)
        val normName = normalizeChannelName(channelName)

        if (immediateChannelBlock) {
            if (normId != null && blockedChannelIds.size < MAX_BLOCKED_CHANNELS) {
                blockedChannelIds.add(normId)
            }
            if (normName != null && blockedChannelNames.size < MAX_BLOCKED_CHANNELS) {
                blockedChannelNames.add(normName)
            }
        } else {
            val strikeKey = normId ?: normName
            if (strikeKey != null) {
                val map = if (isExplicitOrDisclosure) explicitStrikes else audioStrikes
                val threshold = if (isExplicitOrDisclosure) {
                    EXPLICIT_STRIKES_TO_BLOCK_CHANNEL
                } else {
                    AUDIO_STRIKES_TO_BLOCK_CHANNEL
                }
                val set = map.computeIfAbsent(strikeKey) { ConcurrentHashMap.newKeySet() }
                set.add(videoId)
                if (set.size >= threshold) {
                    if (normId != null && blockedChannelIds.size < MAX_BLOCKED_CHANNELS) {
                        blockedChannelIds.add(normId)
                    }
                    if (normName != null && blockedChannelNames.size < MAX_BLOCKED_CHANNELS) {
                        blockedChannelNames.add(normName)
                    }
                }
            }
        }

        publishStats()
        persist()
    }

    fun clear() {
        blockedVideos.clear()
        blockedChannelIds.clear()
        blockedChannelNames.clear()
        explicitStrikes.clear()
        audioStrikes.clear()
        publishStats()
        prefs?.edit()?.clear()?.apply()
    }

    private fun evictOldestVideos() {
        val toDrop = blockedVideos.entries
            .sortedBy { it.value.updatedAtMs }
            .take(MAX_BLOCKED_VIDEOS / 5)
            .map { it.key }
        for (id in toDrop) {
            blockedVideos.remove(id)
        }
    }

    private fun normalizeChannelId(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.length >= 6 } ?: return null
        return trimmed
    }

    internal fun normalizeChannelName(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.length < 3) return null
        // Never learn multi-artist credits as a single AI channel name.
        if (trimmed.contains(',') || trimmed.contains('&') || trimmed.contains('•')) return null
        val lowered = trimmed.lowercase(Locale.ROOT)
        if (lowered in GENERIC_CHANNEL_NAMES) return null
        if (lowered.endsWith(" - topic")) return null
        return lowered
    }

    private fun publishStats() {
        val channels = (blockedChannelIds.size + blockedChannelNames.size).coerceAtLeast(
            maxOf(blockedChannelIds.size, blockedChannelNames.size),
        )
        _stats.value = AiCacheStats(
            blockedVideoCount = blockedVideos.size,
            blockedChannelCount = channels,
        )
    }

    private fun loadFromPrefs(store: SharedPreferences): Boolean {
        blockedVideos.clear()
        blockedChannelIds.clear()
        blockedChannelNames.clear()
        explicitStrikes.clear()
        audioStrikes.clear()
        var purgedLegacyHeuristic = false

        runCatching {
            val arr = JSONArray(store.getString(KEY_VIDEOS, "[]"))
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val reason = obj.optString("r", "cached")
                if (reason.startsWith("rust-")) {
                    purgedLegacyHeuristic = true
                    continue
                }
                blockedVideos[id] = StoredVideo(
                    reason = reason,
                    score = obj.optInt("s", 90),
                    updatedAtMs = obj.optLong("t", 0L),
                )
            }
        }
        runCatching {
            val arr = JSONArray(store.getString(KEY_CHANNEL_IDS, "[]"))
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let(blockedChannelIds::add)
            }
        }
        runCatching {
            val arr = JSONArray(store.getString(KEY_CHANNEL_NAMES, "[]"))
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let(blockedChannelNames::add)
            }
        }
        loadStrikes(store.getString(KEY_EXPLICIT_STRIKES, "{}"), explicitStrikes)
        loadStrikes(store.getString(KEY_AUDIO_STRIKES, "{}"), audioStrikes)
        return purgedLegacyHeuristic
    }

    private fun loadStrikes(raw: String?, dest: ConcurrentHashMap<String, MutableSet<String>>) {
        runCatching {
            val obj = JSONObject(raw ?: "{}")
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = obj.optJSONArray(k) ?: continue
                val set = ConcurrentHashMap.newKeySet<String>()
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let(set::add)
                }
                if (set.isNotEmpty()) dest[k] = set
            }
        }
    }

    private fun persist() {
        val store = prefs ?: return
        runCatching {
            val videosArr = JSONArray()
            for ((id, entry) in blockedVideos) {
                videosArr.put(
                    JSONObject()
                        .put("id", id)
                        .put("r", entry.reason)
                        .put("s", entry.score)
                        .put("t", entry.updatedAtMs),
                )
            }
            val chIds = JSONArray().apply { blockedChannelIds.forEach(::put) }
            val chNames = JSONArray().apply { blockedChannelNames.forEach(::put) }
            val expObj = serializeStrikes(explicitStrikes)
            val audObj = serializeStrikes(audioStrikes)
            store.edit()
                .putString(KEY_VIDEOS, videosArr.toString())
                .putString(KEY_CHANNEL_IDS, chIds.toString())
                .putString(KEY_CHANNEL_NAMES, chNames.toString())
                .putString(KEY_EXPLICIT_STRIKES, expObj.toString())
                .putString(KEY_AUDIO_STRIKES, audObj.toString())
                .apply()
        }
    }

    private fun serializeStrikes(src: Map<String, Set<String>>): JSONObject = JSONObject().apply {
        for ((key, vids) in src) {
            if (vids.isNotEmpty()) {
                put(key, JSONArray().apply { vids.forEach(::put) })
            }
        }
    }
}
