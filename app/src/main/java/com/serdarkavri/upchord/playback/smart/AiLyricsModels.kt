package com.serdarkavri.upchord.playback.smart

import android.content.Context
import android.util.Log
import com.serdarkavri.upchord.data.Http
import com.serdarkavri.upchord.data.settings.AiLyricsModelVariant
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.playback.audio.RustDsp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Manages the downloadable offline Whisper GGML models used by Rust AiLyrics.
 *
 * Models are stored under `filesDir/ai_lyrics/` on demand so the APK stays lean.
 */
object AiLyricsModels {

    private const val TAG = "AiLyricsModels"
    private const val DIR_NAME = "ai_lyrics"

    sealed interface State {
        data object Missing : State
        data class Downloading(val variant: AiLyricsModelVariant, val fraction: Float) : State
        data class Ready(val variant: AiLyricsModelVariant) : State
        data class Failed(val variant: AiLyricsModelVariant) : State
    }

    private val _state = MutableStateFlow<State>(State.Missing)
    val state: StateFlow<State> = _state.asStateFlow()

    private val downloadMutex = Mutex()

    fun modelFile(context: Context, variant: AiLyricsModelVariant): File {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, variant.fileName)
    }

    fun isDownloaded(context: Context, variant: AiLyricsModelVariant): Boolean {
        val f = modelFile(context, variant)
        return f.isFile && f.length() > 1_000_000L
    }

    fun refreshState(context: Context) {
        val current = _state.value
        if (current is State.Downloading) return
        val selected = AppSettings.aiLyricsModelVariant.value
        _state.value = when {
            isDownloaded(context, selected) -> State.Ready(selected)
            isDownloaded(context, AiLyricsModelVariant.BASE) -> State.Ready(AiLyricsModelVariant.BASE)
            isDownloaded(context, AiLyricsModelVariant.TINY) -> State.Ready(AiLyricsModelVariant.TINY)
            else -> State.Missing
        }
    }

    fun bestAvailableModel(context: Context): Pair<AiLyricsModelVariant, File>? {
        val preferred = AppSettings.aiLyricsModelVariant.value
        if (isDownloaded(context, preferred)) return preferred to modelFile(context, preferred)
        for (variant in AiLyricsModelVariant.entries) {
            if (isDownloaded(context, variant)) return variant to modelFile(context, variant)
        }
        return null
    }

    suspend fun ensureDownloaded(
        context: Context,
        variant: AiLyricsModelVariant = AppSettings.aiLyricsModelVariant.value,
        onProgress: (Float) -> Unit = {},
    ): File? = downloadMutex.withLock {
        val target = modelFile(context, variant)
        if (isDownloaded(context, variant)) {
            _state.value = State.Ready(variant)
            onProgress(1f)
            return@withLock target
        }

        withContext(Dispatchers.IO) {
            val part = File(target.parentFile, "${variant.fileName}.part")
            try {
                _state.value = State.Downloading(variant, 0f)
                onProgress(0f)
                val request = Request.Builder().url(variant.downloadUrl).build()
                Http.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} for ${variant.fileName}")
                    }
                    val body = response.body ?: throw IOException("Empty body for ${variant.fileName}")
                    val total = body.contentLength().takeIf { it > 0L }
                        ?: (variant.approxMb * 1024L * 1024L)
                    var read = 0L
                    body.byteStream().use { input ->
                        part.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var lastReport = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                read += n
                                if (read - lastReport >= 256 * 1024L) {
                                    lastReport = read
                                    val frac = (read.toFloat() / total.toFloat()).coerceIn(0f, 0.99f)
                                    _state.value = State.Downloading(variant, frac)
                                    onProgress(frac)
                                }
                            }
                        }
                    }
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    throw IOException("Failed to move ${part.name} to ${target.name}")
                }
                _state.value = State.Ready(variant)
                onProgress(1f)
                target
            } catch (t: Throwable) {
                Log.w(TAG, "Failed downloading ${variant.fileName}", t)
                part.delete()
                _state.value = State.Failed(variant)
                null
            }
        }
    }

    fun deleteModel(context: Context, variant: AiLyricsModelVariant) {
        RustDsp.aiLyricsClearModel()
        modelFile(context, variant).delete()
        File(modelFile(context, variant).parentFile, "${variant.fileName}.part").delete()
        refreshState(context)
    }

    fun deleteAllModels(context: Context) {
        RustDsp.aiLyricsClearModel()
        AiLyricsModelVariant.entries.forEach { variant ->
            modelFile(context, variant).delete()
            File(modelFile(context, variant).parentFile, "${variant.fileName}.part").delete()
        }
        refreshState(context)
    }
}
