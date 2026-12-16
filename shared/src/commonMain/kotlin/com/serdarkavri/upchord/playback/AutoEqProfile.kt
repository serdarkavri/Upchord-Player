package com.serdarkavri.upchord.playback

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/**
 * Reads the text files AutoEq publishes for a pair of headphones.
 *
 * Two layouts are accepted: `ParametricEQ.txt`/`FixedBandEQ.txt`, whose
 * `Filter N: ON PK Fc … Hz Gain … dB Q …` lines map one-to-one onto
 * [EqBand]s, and `GraphicEQ.txt`, whose dozens of frequency points are folded
 * into the ten filters the engine can run.
 *
 * A convolution impulse response is deliberately not read here: the same
 * correction is available as parametric filters, and a per-sample FIR for
 * every track costs far more battery than the correction is worth on a phone.
 */
object AutoEqProfile {

    data class Parsed(val name: String?, val curve: EqCurve)

    fun parse(text: String): Parsed? {
        val bands = parametricBands(text).ifEmpty { graphicBands(text) }
        if (bands.isEmpty()) return null
        val extra = if (bands.size <= MAX_EXTRA_BANDS) {
            bands
        } else {
            bands.sortedByDescending { abs(it.gainDb) }.take(MAX_EXTRA_BANDS)
        }
        val flat = FloatArray(EqLayout.SLOTS)
        val flatQ = FloatArray(EqLayout.SLOTS) { 0.707f }
        return Parsed(nameOf(text), EqCurve.of(flat, flatQ, extra))
    }

    // ---- ParametricEQ / FixedBandEQ -----------------------------------------

    private fun parametricBands(text: String): List<EqBand> = buildList {
        for (line in text.lineSequence()) {
            val match = FILTER.find(line) ?: continue
            val enabled = match.groupValues[1].equals("ON", ignoreCase = true)
            if (!enabled) continue
            val kind = when (match.groupValues[2].uppercase()) {
                "PK" -> FilterKind.BELL
                "LS", "LSC" -> FilterKind.LOW_SHELF
                "HS", "HSC" -> FilterKind.HIGH_SHELF
                else -> continue
            }
            val frequency = number(match.groupValues[3]) ?: continue
            val gain = number(match.groupValues[4]) ?: continue
            val q = number(match.groupValues[5]) ?: if (kind == FilterKind.BELL) 1f else 0.707f
            add(
                EqBand(
                    kind = kind,
                    frequencyHz = frequency.coerceIn(MIN_HZ, MAX_HZ),
                    gainDb = gain.coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB),
                    q = q.coerceIn(MIN_Q, MAX_Q),
                ),
            )
        }
    }

    // ---- GraphicEQ ----------------------------------------------------------

    private fun graphicBands(text: String): List<EqBand> {
        val start = text.indexOf("GraphicEQ", ignoreCase = true)
        if (start < 0) return emptyList()
        val points = ArrayList<Point>()
        for (part in text.substring(start + "GraphicEQ".length).split(';', '\n')) {
            val match = POINT.matchEntire(part.trim().trimStart(':', ' ', '\t')) ?: continue
            val hz = number(match.groupValues[1]) ?: continue
            val gain = number(match.groupValues[2]) ?: continue
            points += Point(hz, gain)
        }
        if (points.size < 2) return emptyList()

        val ratio = (MAX_HZ / MIN_HZ).toDouble().pow(1.0 / (MAX_EXTRA_BANDS - 1))
        return List(MAX_EXTRA_BANDS) { index ->
            val centre = MIN_HZ.toDouble() * ratio.pow(index)
            val low = centre / kotlin.math.sqrt(ratio)
            val high = centre * kotlin.math.sqrt(ratio)
            val inBand = points.filter { it.hz.toDouble() in low..high }
            val gain = if (inBand.isNotEmpty()) {
                inBand.map { it.gainDb.toDouble() }.average()
            } else {
                points.minByOrNull { abs(log10(it.hz.toDouble() / centre)) }?.gainDb?.toDouble() ?: 0.0
            }
            EqBand(
                kind = FilterKind.BELL,
                frequencyHz = centre.toFloat().coerceIn(MIN_HZ, MAX_HZ),
                gainDb = gain.toFloat().coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB),
                q = GRAPHIC_Q,
            )
        }
    }

    // ---- Shared -------------------------------------------------------------

    private fun nameOf(text: String): String? = text.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("#") }
        .map { it.removePrefix("#").trim() }
        .firstOrNull { it.isNotEmpty() && !it.contains("AutoEq", ignoreCase = true) }

    private fun number(raw: String): Float? =
        raw.trim().replace(',', '.').toFloatOrNull()

    private class Point(val hz: Float, val gainDb: Float)

    private val FILTER = Regex(
        """Filter\s+\d+\s*:\s+(ON|OFF)\s+(\w+)\s+Fc\s+([0-9.,]+)\s*Hz\s+Gain\s+([-+]?[0-9.,]+)\s*dB(?:\s+Q\s+([0-9.,]+))?""",
        RegexOption.IGNORE_CASE,
    )
    private val POINT = Regex("""([-+]?[0-9.,]+)\s+([-+]?[0-9.,]+)""")

    private const val MIN_HZ = 20f
    private const val MAX_HZ = 20_000f
    private const val MAX_GAIN_DB = 15f
    private const val MIN_Q = 0.1f
    private const val MAX_Q = 10f
    private const val GRAPHIC_Q = 1.4f
}
