package com.serdarkavri.upchord.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug logging for code both applications run.
 *
 * Forwards to [sink] (logcat on debug builds, track log on desktop) and keeps
 * a small redacted ring buffer in memory so Settings › Miscellaneous › Copy
 * app log can export general app activity even on release builds.
 */
object DebugLog {
    fun interface Sink {
        fun log(level: Char, tag: String, message: String, error: Throwable?)
    }

    private class Entry(val at: Long, val level: Char, val tag: String, val text: String)

    @Volatile
    var sink: Sink? = null

    private val entries = ArrayDeque<Entry>()
    private var heldChars = 0

    private const val MAX_HELD_CHARS = 128_000
    private const val MAX_LINE_CHARS = 1_500

    fun d(tag: String, message: String) = emit('D', tag, message, null)

    fun i(tag: String, message: String) = emit('I', tag, message, null)

    fun w(tag: String, message: String) = emit('W', tag, message, null)

    fun w(tag: String, message: String, error: Throwable) = emit('W', tag, message, error)

    fun e(tag: String, message: String) = emit('E', tag, message, null)

    fun e(tag: String, message: String, error: Throwable) = emit('E', tag, message, error)

    private fun emit(level: Char, tag: String, message: String, error: Throwable?) {
        sink?.log(level, tag, message, error)
        val raw = if (error != null) {
            TrackLog.withTrace(message, error)
        } else {
            TrackLog.redact(message)
        }
        val text = if (raw.length > MAX_LINE_CHARS) {
            raw.take(MAX_LINE_CHARS) + "…(${raw.length - MAX_LINE_CHARS} more)"
        } else {
            raw
        }
        synchronized(entries) {
            entries.addLast(Entry(System.currentTimeMillis(), level, tag, text))
            heldChars += text.length
            while (heldChars > MAX_HELD_CHARS && entries.isNotEmpty()) {
                heldChars -= entries.removeFirst().text.length
            }
        }
    }

    /** Newest [count] general app log lines, oldest first, already redacted. */
    fun recent(count: Int = 400): List<String> {
        val snapshot = synchronized(entries) { entries.toList().takeLast(count) }
        val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return snapshot.map { "${clock.format(Date(it.at))} ${it.level}/${it.tag} ${it.text}" }
    }
}
