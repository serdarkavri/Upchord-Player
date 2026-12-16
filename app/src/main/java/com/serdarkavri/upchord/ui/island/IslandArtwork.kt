package com.serdarkavri.upchord.ui.island

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Artwork the island needs as pixels: its colour, and a bitmap for the Live Update. */
internal object IslandArtwork {
    private const val MAX_COLORS = 32

    private val colors = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > MAX_COLORS
    }

    /** The colour already taken from [url], without loading anything. */
    fun cachedColor(url: String?): Color? {
        if (url == null) return null
        return synchronized(colors) { colors[url] }?.let { Color(it) }
    }

    /**
     * A colour from the artwork to paint the island with. Dark and vivid first,
     * because white text and controls sit on it.
     */
    suspend fun color(context: Context, url: String): Color? {
        cachedColor(url)?.let { return it }
        val image = bitmap(context, url, 96) ?: return null
        val rgb = withContext(Dispatchers.Default) {
            val palette = Palette.from(image).maximumColorCount(16).generate()
            (palette.darkVibrantSwatch ?: palette.vibrantSwatch ?: palette.darkMutedSwatch ?: palette.dominantSwatch)?.rgb
        } ?: return null
        synchronized(colors) { colors[url] = rgb }
        return Color(rgb)
    }

    /** The artwork as a software bitmap no larger than [sizePx], or null when it cannot be had. */
    suspend fun bitmap(context: Context, url: String, sizePx: Int): Bitmap? = try {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(sizePx)
            // Palette reads pixels, and a notification's icon is parcelled: neither works with a hardware bitmap.
            .allowHardware(false)
            .build()
        (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        null
    }
}
