package com.serdarkavri.upchord.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.ui.replay.Fonts
import com.serdarkavri.upchord.ui.replay.drawArtwork
import com.serdarkavri.upchord.ui.replay.drawBackdrop
import com.serdarkavri.upchord.ui.replay.ellipsised
import com.serdarkavri.upchord.ui.replay.loadBitmap
import com.serdarkavri.upchord.ui.replay.paletteOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class TrackShareStyle {
    GRADIENT,
    APPLE,
    SPOTIFY,
}

internal suspend fun renderTrackShareCard(
    context: Context,
    song: Song,
    style: TrackShareStyle,
    story: Boolean,
    showLogo: Boolean,
): Bitmap = withContext(Dispatchers.Default) {
    val width = CARD_W
    val height = if (story) STORY_H else COMPACT_H
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val type = Fonts(context)
    val cover = song.thumbnailUrl?.takeIf { it.isNotBlank() }?.let { loadBitmap(context, it) }
    val palette = paletteOf(cover)

    when (style) {
        TrackShareStyle.GRADIENT -> drawGradientTrackCard(
            context = context,
            canvas = canvas,
            type = type,
            song = song,
            cover = cover,
            height = height.toFloat(),
            story = story,
            showLogo = showLogo,
        )
        TrackShareStyle.APPLE -> drawAppleTrackCard(
            context = context,
            canvas = canvas,
            type = type,
            song = song,
            cover = cover,
            height = height.toFloat(),
            story = story,
            showLogo = showLogo,
        )
        TrackShareStyle.SPOTIFY -> drawSpotifyTrackCard(
            context = context,
            canvas = canvas,
            type = type,
            song = song,
            cover = cover,
            palette = palette,
            height = height.toFloat(),
            story = story,
            showLogo = showLogo,
        )
    }

    bitmap
}

private fun drawGradientTrackCard(
    context: Context,
    canvas: Canvas,
    type: Fonts,
    song: Song,
    cover: Bitmap?,
    height: Float,
    story: Boolean,
    showLogo: Boolean,
) {
    drawBackdrop(canvas, cover, hue = 0f, height = height)

    val panelW = if (story) 840f else 920f
    val panelPad = 52f
    val artW = panelW - panelPad * 2
    val artH = if (song.isVideo) artW * 9f / 16f else artW
    val footerH = if (showLogo) 62f else 0f
    val panelH = panelPad + artH + 44f + 56f + 44f + footerH + panelPad
    val left = (CARD_W - panelW) / 2f
    val top = (height - panelH) / 2f
    val panel = RectF(left, top, left + panelW, top + panelH)

    val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55000000
        setShadowLayer(42f, 0f, 18f, 0x66000000)
    }
    canvas.drawRoundRect(panel, 44f, 44f, shadow)

    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
    canvas.drawRoundRect(panel, 44f, 44f, fill)

    val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = 0x33FFFFFF
    }
    canvas.drawRoundRect(panel, 44f, 44f, rim)

    val artX = left + panelPad
    val artY = top + panelPad
    drawTrackCover(canvas, cover, song.title, artX, artY, artW, artH, 28f)

    if (song.isVideo) {
        drawVideoBadge(canvas, type, artX + 20f, artY + 20f)
    }

    var y = artY + artH + 58f
    val titlePaint = type.body(46f, Color.WHITE, bold = true)
    canvas.drawText(ellipsised(song.title, titlePaint, artW), artX, y, titlePaint)

    y += 50f
    val artistText = song.artist.ifBlank { song.albumName.orEmpty() }
    val artistPaint = type.body(36f, 0xCCFFFFFF.toInt())
    canvas.drawText(ellipsised(artistText, artistPaint, artW), artX, y, artistPaint)

    if (showLogo) {
        drawBrandFooter(context, canvas, type, artX, y + 60f, 0xB3FFFFFF.toInt())
    }
}

private fun drawAppleTrackCard(
    context: Context,
    canvas: Canvas,
    type: Fonts,
    song: Song,
    cover: Bitmap?,
    height: Float,
    story: Boolean,
    showLogo: Boolean,
) {
    drawBackdrop(canvas, cover, hue = 12f, height = height)

    // Subtle dark vignette for Apple Music story contrast
    val veil = Paint().apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            height,
            intArrayOf(0x33000000, 0x18000000, 0x55000000),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, CARD_W.toFloat(), height, veil)

    val panelW = if (story) 800f else 900f
    val pad = 44f
    val artW = panelW - pad * 2
    val artH = if (song.isVideo) artW * 9f / 16f else artW
    val bandH = if (showLogo) 196f else 152f
    val panelH = pad + artH + pad + bandH
    val left = (CARD_W - panelW) / 2f
    val top = (height - panelH) / 2f
    val panel = RectF(left, top, left + panelW, top + panelH)

    val base = Paint(Paint.ANTI_ALIAS_FLAG)
    base.color = 0x1A000000
    canvas.drawRoundRect(panel, 40f, 40f, base)
    base.color = 0x24FFFFFF
    canvas.drawRoundRect(panel, 40f, 40f, base)

    val bandTop = panel.bottom - bandH
    canvas.save()
    canvas.clipPath(Path().apply { addRoundRect(panel, 40f, 40f, Path.Direction.CW) })
    base.color = 0x1CFFFFFF
    canvas.drawRect(panel.left, bandTop, panel.right, panel.bottom, base)
    canvas.restore()

    val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = 0x2EFFFFFF
    }
    canvas.drawRoundRect(panel, 40f, 40f, rim)

    val artX = left + pad
    val artY = top + pad
    drawTrackCover(canvas, cover, song.title, artX, artY, artW, artH, 24f)
    if (song.isVideo) {
        drawVideoBadge(canvas, type, artX + 18f, artY + 18f)
    }

    val textX = left + pad
    val textW = artW
    val titlePaint = type.body(42f, Color.WHITE, bold = true)
    val artistPaint = type.body(34f, 0xD9FFFFFF.toInt())
    var baseline = bandTop + 56f
    canvas.drawText(ellipsised(song.title, titlePaint, textW), textX, baseline, titlePaint)
    baseline += 46f
    val subtitle = buildList {
        if (song.artist.isNotBlank()) add(song.artist)
        song.albumName?.takeIf { it.isNotBlank() && it != song.title }?.let(::add)
    }.joinToString(" • ")
    canvas.drawText(ellipsised(subtitle, artistPaint, textW), textX, baseline, artistPaint)

    if (showLogo) {
        drawBrandFooter(context, canvas, type, textX, baseline + 52f, 0x99FFFFFF.toInt())
    }
}

private fun drawSpotifyTrackCard(
    context: Context,
    canvas: Canvas,
    type: Fonts,
    song: Song,
    cover: Bitmap?,
    palette: List<Int>,
    height: Float,
    story: Boolean,
    showLogo: Boolean,
) {
    val primary = palette.firstOrNull() ?: 0xFF1DB954.toInt()
    val secondary = palette.getOrNull(1) ?: 0xFF191414.toInt()

    // Deep Spotify-style vertical gradient backdrop
    val bgTop = ColorUtils.blendARGB(primary, Color.BLACK, 0.42f)
    val bgBottom = ColorUtils.blendARGB(secondary, Color.BLACK, 0.78f)
    val bgPaint = Paint().apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            height,
            intArrayOf(bgTop, bgBottom),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, CARD_W.toFloat(), height, bgPaint)

    val cardW = if (story) 780f else 880f
    val pad = 42f
    val artW = cardW - pad * 2
    val artH = if (song.isVideo) artW * 9f / 16f else artW
    val waveH = 44f
    val logoH = if (showLogo) 58f else 0f
    val cardH = pad + artH + 40f + 50f + 42f + 26f + waveH + logoH + pad
    val left = (CARD_W - cardW) / 2f
    val top = (height - cardH) / 2f
    val rect = RectF(left, top, left + cardW, top + cardH)

    // Solid tinted Spotify card container
    val cardColor = ColorUtils.blendARGB(primary, 0xFF121212.toInt(), 0.56f)
    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cardColor
        setShadowLayer(48f, 0f, 20f, 0x80000000.toInt())
    }
    canvas.drawRoundRect(rect, 32f, 32f, cardPaint)

    val artX = left + pad
    val artY = top + pad
    drawTrackCover(canvas, cover, song.title, artX, artY, artW, artH, 16f)
    if (song.isVideo) {
        drawVideoBadge(canvas, type, artX + 16f, artY + 16f)
    }

    var y = artY + artH + 54f
    val titlePaint = type.body(44f, Color.WHITE, bold = true)
    canvas.drawText(ellipsised(song.title, titlePaint, artW), artX, y, titlePaint)

    y += 46f
    val artistPaint = type.body(34f, 0xCCFFFFFF.toInt())
    canvas.drawText(ellipsised(song.artist, artistPaint, artW), artX, y, artistPaint)

    // Spotify-style soundwave code bar accent
    y += 30f
    drawSoundwaveBars(canvas, song.videoId.ifBlank { song.title }, artX, y, artW, waveH)

    if (showLogo) {
        drawBrandFooter(context, canvas, type, artX, y + waveH + 48f, 0xCCFFFFFF.toInt())
    }
}

private fun drawTrackCover(
    canvas: Canvas,
    cover: Bitmap?,
    fallbackTitle: String,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    radius: Float,
) {
    if (width == height) {
        drawArtwork(canvas, cover, fallbackTitle, x, y, width, circular = false)
        return
    }
    val bounds = RectF(x, y, x + width, y + height)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (cover != null && cover.width > 0 && cover.height > 0) {
        val scale = maxOf(width / cover.width.toFloat(), height / cover.height.toFloat())
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                x - (cover.width * scale - width) / 2f,
                y - (cover.height * scale - height) / 2f,
            )
        }
        paint.shader = BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .apply { setLocalMatrix(matrix) }
        canvas.drawRoundRect(bounds, radius, radius, paint)
    } else {
        paint.color = 0x33FFFFFF
        canvas.drawRoundRect(bounds, radius, radius, paint)
    }
}

private fun drawVideoBadge(canvas: Canvas, type: Fonts, x: Float, y: Float) {
    val label = "VIDEO"
    val textPaint = type.body(24f, Color.WHITE, bold = true)
    val textW = textPaint.measureText(label)
    val pill = RectF(x, y, x + textW + 28f, y + 42f)
    val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAA000000.toInt() }
    canvas.drawRoundRect(pill, 21f, 21f, bg)
    canvas.drawText(label, x + 14f, y + 29f, textPaint)
}

private fun drawSoundwaveBars(
    canvas: Canvas,
    seed: String,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
) {
    val barCount = 32
    val gap = 8f
    val barW = ((width - gap * (barCount - 1)) / barCount).coerceAtLeast(4f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB8FFFFFF.toInt() }
    var hash = seed.hashCode().toLong() and 0xFFFFFFFFL
    val centerY = y + height / 2f
    for (i in 0 until barCount) {
        hash = (hash * 1664525L + 1013904223L) and 0xFFFFFFFFL
        val norm = ((hash ushr 16) and 0xFF).toFloat() / 255f
        val envelope = 0.45f + 0.55f * kotlin.math.sin(Math.PI * i / (barCount - 1)).toFloat()
        val barH = (height * (0.22f + 0.78f * norm * envelope)).coerceAtLeast(8f)
        val bx = x + i * (barW + gap)
        val rect = RectF(bx, centerY - barH / 2f, bx + barW, centerY + barH / 2f)
        canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
    }
}

private fun drawBrandFooter(
    context: Context,
    canvas: Canvas,
    type: Fonts,
    x: Float,
    baseline: Float,
    tint: Int,
) {
    val brandPaint = type.body(30f, tint, bold = true)
    val mark = runCatching { ResourcesCompat.getDrawable(context.resources, R.drawable.ic_logo, null) }.getOrNull()
    var textX = x
    if (mark != null) {
        val markH = 24f
        val markW = markH * mark.intrinsicWidth / mark.intrinsicHeight.coerceAtLeast(1)
        mark.setTint(tint)
        mark.setBounds(
            textX.toInt(),
            (baseline - markH).toInt(),
            (textX + markW).toInt(),
            baseline.toInt(),
        )
        mark.draw(canvas)
        textX += markW + 10f
    }
    canvas.drawText(BRAND, textX, baseline, brandPaint)
}

private const val CARD_W = 1080
private const val STORY_H = 1920
private const val COMPACT_H = 1350
private const val BRAND = "UpChord"
