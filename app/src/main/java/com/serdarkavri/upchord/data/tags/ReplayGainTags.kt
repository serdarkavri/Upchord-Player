package com.serdarkavri.upchord.data.tags

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

/**
 * ReplayGain (and R128) figures carried inside a file's own tags.
 *
 * [gainDb] is the gain to apply, not a measured loudness: a track mastered hot
 * carries a negative value. [trackPeak] is linear full scale, where the file
 * declares one.
 *
 * Only the containers UpChord can meet locally are read — FLAC, MP3, MP4,
 * Ogg Vorbis and Opus. Every reader is bounded by the bytes it is handed and
 * returns null rather than throwing, so a corrupt or truncated tag can only
 * mean "no figure", never a failed playback.
 */
data class ReplayGain(
    val trackGainDb: Float?,
    val trackPeak: Float?,
    val albumGainDb: Float?,
    val albumPeak: Float? = null,
) {
    val hasGain: Boolean get() = trackGainDb != null || albumGainDb != null

    /** Track gain where the file has one, album gain otherwise. */
    val gainDb: Float? get() = trackGainDb ?: albumGainDb
}

object ReplayGainTags {

    /** Enough for every metadata layout these three containers can produce. */
    const val MAX_BYTES = 8 * 1024 * 1024

    fun read(stream: InputStream, maxBytes: Int = MAX_BYTES): ReplayGain? =
        stream.use { parse(it.readAtMost(maxBytes)) }

    fun parse(head: ByteArray): ReplayGain? {
        val found = when {
            head.startsWith(FLAC_MAGIC) -> flac(head)
            head.startsWith(ID3_MAGIC) -> id3(head)
            head.startsWith(OGG_MAGIC) -> ogg(head)
            head.isMp4() -> mp4(head)
            else -> null
        }
        return found?.takeIf { it.hasGain }
    }

    // ---- FLAC / Vorbis comments --------------------------------------------

    private fun flac(bytes: ByteArray): ReplayGain? {
        var pos = FLAC_MAGIC.size
        while (pos + 4 <= bytes.size) {
            val flags = bytes[pos].toInt() and 0xFF
            val length = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            val start = pos + 4
            if (start + length > bytes.size) return null
            if (flags and 0x7F == FLAC_VORBIS_COMMENT) {
                return vorbisComment(bytes, start, start + length)
            }
            if (flags and 0x80 != 0) return null
            pos = start + length
        }
        return null
    }

    private fun vorbisComment(bytes: ByteArray, start: Int, end: Int): ReplayGain? {
        var pos = start
        fun u32(): Int? {
            if (pos + 4 > end) return null
            val value = (bytes[pos].toInt() and 0xFF) or
                ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return value
        }

        val vendor = u32() ?: return null
        if (vendor < 0 || pos + vendor > end) return null
        pos += vendor
        val count = u32() ?: return null
        if (count < 0) return null

        var trackGain: Float? = null
        var trackPeak: Float? = null
        var albumGain: Float? = null
        var albumPeak: Float? = null
        var r128Track: Float? = null
        var r128Album: Float? = null
        repeat(count.coerceAtMost(MAX_COMMENTS)) {
            val length = u32() ?: return ReplayGain(trackGain, trackPeak, albumGain, albumPeak)
            if (length < 0 || pos + length > end) {
                return ReplayGain(trackGain, trackPeak, albumGain, albumPeak)
            }
            val entry = String(bytes, pos, length, Charsets.UTF_8)
            pos += length
            val name = entry.substringBefore('=').uppercase(Locale.ROOT)
            val value = entry.substringAfter('=', "")
            when (name) {
                "REPLAYGAIN_TRACK_GAIN" -> trackGain = trackGain ?: gain(value)
                "REPLAYGAIN_TRACK_PEAK" -> trackPeak = trackPeak ?: linear(value)
                "REPLAYGAIN_ALBUM_GAIN" -> albumGain = albumGain ?: gain(value)
                "REPLAYGAIN_ALBUM_PEAK" -> albumPeak = albumPeak ?: linear(value)
                "R128_TRACK_GAIN" -> r128Track = r128Track ?: r128(value)
                "R128_ALBUM_GAIN" -> r128Album = r128Album ?: r128(value)
            }
        }
        // ReplayGain wins over R128 where a file carries both; R128's Q7.8
        // integer is the second choice, not a second correction on top.
        return ReplayGain(trackGain ?: r128Track, trackPeak, albumGain ?: r128Album, albumPeak)
    }

    // ---- Ogg / Vorbis and Opus ----------------------------------------------

    /**
     * The comment packet of an Ogg Vorbis or Opus stream.
     *
     * The packet is the second one in the logical stream — `OpusTags` for Opus,
     * a `0x03 "vorbis"` header for Vorbis — and it may be split across pages.
     * Pages are therefore walked only far enough to assemble the first two
     * packets; the audio pages are never touched.
     */
    private fun ogg(bytes: ByteArray): ReplayGain? {
        var pos = 0
        var packet = ByteArrayOutputStream()
        var packetIndex = 0
        var commentOffset = 0
        while (pos + 27 <= bytes.size && bytes.matchesAt(OGG_MAGIC, pos)) {
            val segments = bytes[pos + 26].toInt() and 0xFF
            val table = pos + 27
            if (table + segments > bytes.size) return null
            var body = table + segments
            for (segment in 0 until segments) {
                val length = bytes[table + segment].toInt() and 0xFF
                if (body + length > bytes.size) return null
                packet.write(bytes, body, length)
                body += length
                // Anything shorter than a full segment ends the packet.
                if (length == 255) continue
                val assembled = packet.toByteArray()
                packet.reset()
                when (packetIndex) {
                    0 -> {
                        commentOffset = when {
                            assembled.size >= 7 && assembled[0] == 0x01.toByte() &&
                                assembled.matchesAt(VORBIS_MAGIC, 1) -> 7
                            assembled.matchesAt(OPUS_TAGS_MAGIC, 0) ||
                                assembled.matchesAt(OPUS_HEAD_MAGIC, 0) -> 8
                            else -> return null
                        }
                    }
                    1 -> {
                        if (assembled.size <= commentOffset) return null
                        return vorbisComment(assembled, commentOffset, assembled.size)
                    }
                }
                packetIndex++
            }
            pos = body
        }
        return null
    }

    // ---- MP3 / ID3v2 --------------------------------------------------------

    private fun id3(head: ByteArray): ReplayGain? {
        if (head.size < 10) return null
        val major = head[3].toInt()
        if (major !in 2..4) return null
        val flags = head[5].toInt()
        val tagEnd = minOf(head.size, 10 + syncsafe(head, 6))
        val bytes = if (flags and 0x80 != 0 && major < 4) {
            deUnsync(head, 10, tagEnd)
        } else {
            head.copyOfRange(10, tagEnd)
        }
        var at = 0
        if (flags and 0x40 != 0 && major >= 3 && bytes.size >= 4) {
            at += if (major == 4) syncsafe(bytes, 0) else readU32(bytes, 0).toInt() + 4
        }
        val idLength = if (major == 2) 3 else 4
        val headerLength = if (major == 2) 6 else 10
        val wanted = if (major == 2) "TXX" else "TXXX"

        val values = HashMap<String, String>()
        while (at in 0..bytes.size - headerLength) {
            if (bytes[at] == 0.toByte()) break
            val id = String(bytes, at, idLength, Charsets.ISO_8859_1)
            val size = when (major) {
                2 -> ((bytes[at + 3].toInt() and 0xFF) shl 16) or
                    ((bytes[at + 4].toInt() and 0xFF) shl 8) or
                    (bytes[at + 5].toInt() and 0xFF)
                4 -> syncsafe(bytes, at + 4)
                else -> readU32(bytes, at + 4).toInt()
            }
            val body = at + headerLength
            if (size <= 0 || body + size > bytes.size) break
            if (id == wanted) {
                txxx(bytes, body, body + size)?.let { (name, value) ->
                    values.putIfAbsent(name.uppercase(Locale.ROOT).trim(), value)
                }
            }
            at = body + size
        }
        return ReplayGain(
            trackGainDb = values["REPLAYGAIN_TRACK_GAIN"]?.let(::gain),
            trackPeak = values["REPLAYGAIN_TRACK_PEAK"]?.let(::linear),
            albumGainDb = values["REPLAYGAIN_ALBUM_GAIN"]?.let(::gain),
            albumPeak = values["REPLAYGAIN_ALBUM_PEAK"]?.let(::linear),
        )
    }

    /** A `TXXX` body: encoding, a terminated description, then the value. */
    private fun txxx(bytes: ByteArray, from: Int, until: Int): Pair<String, String>? {
        if (until - from < 3) return null
        val encoding = bytes[from].toInt()
        val charset = charsetOf(encoding) ?: return null
        val wide = encoding == 1 || encoding == 2
        val step = if (wide) 2 else 1
        val start = from + 1
        var end = start
        while (end + step <= until) {
            if (wide) {
                if (bytes[end] == 0.toByte() && bytes[end + 1] == 0.toByte()) break
            } else if (bytes[end] == 0.toByte()) {
                break
            }
            end += step
        }
        if (end + step > until) return null
        val name = String(bytes, start, end - start, charset)
        val valueAt = end + step
        if (valueAt >= until) return null
        val value = String(bytes, valueAt, until - valueAt, charset).trimEnd('\u0000').trim()
        return if (name.isBlank() || value.isBlank()) null else name to value
    }

    // ---- MP4 / M4A ----------------------------------------------------------

    private fun mp4(bytes: ByteArray): ReplayGain? {
        val moov = topLevelBox(bytes, "moov") ?: return null
        val end = moov.last + 1
        val values = HashMap<String, String>()
        for (key in MP4_KEYS) {
            val at = bytes.indexOfIgnoreCase(key, moov.first, end) ?: continue
            val data = bytes.indexOf(DATA_ATOM, at, end) ?: continue
            dataText(bytes, data, end)?.let { values.putIfAbsent(key.uppercase(Locale.ROOT), it) }
        }
        return ReplayGain(
            trackGainDb = values["REPLAYGAIN_TRACK_GAIN"]?.let(::gain),
            trackPeak = values["REPLAYGAIN_TRACK_PEAK"]?.let(::linear),
            albumGainDb = values["REPLAYGAIN_ALBUM_GAIN"]?.let(::gain),
            albumPeak = values["REPLAYGAIN_ALBUM_PEAK"]?.let(::linear),
        )
    }

    private fun topLevelBox(bytes: ByteArray, type: String): IntRange? {
        var pos = 0
        while (pos + 8 <= bytes.size) {
            val declared = readU32(bytes, pos)
            var headerLength = 8
            var size = declared
            if (declared == 1L) {
                if (pos + 16 > bytes.size) return null
                size = readU64(bytes, pos + 8)
                headerLength = 16
            } else if (declared == 0L) {
                size = (bytes.size - pos).toLong()
            }
            if (size < headerLength || size > Int.MAX_VALUE) return null
            val end = (pos + size).toInt().coerceAtMost(bytes.size)
            if (String(bytes, pos + 4, 4, Charsets.ISO_8859_1) == type) return pos until end
            pos += size.toInt()
        }
        return null
    }

    private fun dataText(bytes: ByteArray, dataAt: Int, endExclusive: Int): String? {
        val start = dataAt - 4
        if (start < 0 || dataAt + 12 > endExclusive) return null
        val size = readU32(bytes, start).toInt()
        if (size <= 16 || start + size > endExclusive) return null
        if (readU32(bytes, dataAt + 4).toInt() != 1) return null
        return String(bytes, dataAt + 12, start + size - (dataAt + 12), Charsets.UTF_8)
    }

    // ---- Values -------------------------------------------------------------

    private fun gain(value: String): Float? = number(value)?.coerceIn(-24f, 24f)

    private fun linear(value: String): Float? = number(value)?.coerceIn(0f, 8f)

    /** R128 stores the gain as Q7.8 decibels, with no unit and no decimal point. */
    private fun r128(value: String): Float? = number(value)?.div(256f)?.coerceIn(-24f, 24f)

    private fun number(value: String): Float? =
        NUMBER.find(value)?.value?.replace(',', '.')?.toFloatOrNull()

    private fun charsetOf(encoding: Int): java.nio.charset.Charset? = when (encoding) {
        0 -> Charsets.ISO_8859_1
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> null
    }

    // ---- Bytes --------------------------------------------------------------

    private fun InputStream.readAtMost(max: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, 1 shl 16))
        val buffer = ByteArray(1 shl 16)
        var total = 0
        while (total < max) {
            val read = read(buffer, 0, minOf(buffer.size, max - total))
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { this[it] == prefix[it] }
    }

    private fun ByteArray.matchesAt(prefix: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + prefix.size > size) return false
        return prefix.indices.all { this[offset + it] == prefix[it] }
    }

    private fun ByteArray.isMp4(): Boolean =
        size > 12 && this[4] == 'f'.code.toByte() && this[5] == 't'.code.toByte() &&
            this[6] == 'y'.code.toByte() && this[7] == 'p'.code.toByte()

    private fun ByteArray.indexOf(needle: ByteArray, from: Int, until: Int): Int? {
        if (needle.isEmpty()) return null
        val last = minOf(until, size) - needle.size
        var i = from.coerceAtLeast(0)
        outer@ while (i <= last) {
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) {
                    i++
                    continue@outer
                }
            }
            return i
        }
        return null
    }

    private fun ByteArray.indexOfIgnoreCase(needle: String, from: Int, until: Int): Int? {
        val last = minOf(until, size) - needle.length
        var i = from.coerceAtLeast(0)
        outer@ while (i <= last) {
            for (j in needle.indices) {
                val a = this[i + j].toInt() and 0xFF
                val b = needle[j].code
                val lowerA = if (a in 'A'.code..'Z'.code) a + 32 else a
                val lowerB = if (b in 'A'.code..'Z'.code) b + 32 else b
                if (lowerA != lowerB) {
                    i++
                    continue@outer
                }
            }
            return i
        }
        return null
    }

    private fun syncsafe(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0x7F) shl 21) or ((b[off + 1].toInt() and 0x7F) shl 14) or
            ((b[off + 2].toInt() and 0x7F) shl 7) or (b[off + 3].toInt() and 0x7F)

    private fun deUnsync(b: ByteArray, from: Int, until: Int): ByteArray {
        val out = ByteArrayOutputStream(until - from)
        var i = from
        while (i < until) {
            out.write(b[i].toInt())
            i += if (b[i] == 0xFF.toByte() && i + 1 < until && b[i + 1] == 0.toByte()) 2 else 1
        }
        return out.toByteArray()
    }

    private fun readU32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)

    private fun readU64(b: ByteArray, off: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (b[off + i].toLong() and 0xFF)
        return value
    }

    private const val FLAC_VORBIS_COMMENT = 4
    private const val MAX_COMMENTS = 4_096
    private val NUMBER = Regex("""[-+]?\d+(?:[.,]\d+)?""")
    private val FLAC_MAGIC = "fLaC".toByteArray(Charsets.US_ASCII)
    private val ID3_MAGIC = "ID3".toByteArray(Charsets.US_ASCII)
    private val OGG_MAGIC = "OggS".toByteArray(Charsets.US_ASCII)
    private val VORBIS_MAGIC = "vorbis".toByteArray(Charsets.US_ASCII)
    private val OPUS_HEAD_MAGIC = "OpusHead".toByteArray(Charsets.US_ASCII)
    private val OPUS_TAGS_MAGIC = "OpusTags".toByteArray(Charsets.US_ASCII)
    private val DATA_ATOM = "data".toByteArray(Charsets.ISO_8859_1)
    private val MP4_KEYS = listOf(
        "REPLAYGAIN_TRACK_GAIN",
        "REPLAYGAIN_TRACK_PEAK",
        "REPLAYGAIN_ALBUM_GAIN",
        "REPLAYGAIN_ALBUM_PEAK",
    )
}
