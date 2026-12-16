package com.serdarkavri.upchord.data.crash

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.serdarkavri.upchord.BuildConfig
import com.serdarkavri.upchord.data.TrackLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own record of its crashes, kept on the device until the listener
 * chooses to share one.
 *
 * Nothing is sent anywhere. A crash writes one text file to the app's private
 * storage; Settings › Miscellaneous offers the newest through the share sheet,
 * and the listener decides where it goes. That is the whole reason this exists
 * instead of a crash-reporting service: no account, no network, no consent
 * dialog, and a report that is only ever what the listener chose to paste.
 *
 * A report holds the build and the device ([TrackLog.headerLines]), the
 * crashing thread's stack trace, and the last [RECENT_LINES] lines of
 * [TrackLog] for what the app was doing just before. Both pass through
 * [TrackLog]'s redaction, so a signed stream URL or a token in an exception
 * message stays out of it.
 */
object CrashLog {

    /** Newest crashes kept; an older one is deleted when a new one is written. */
    private const val MAX_REPORTS = 5

    /** How much of [TrackLog] goes into a report: the last moments, not the session. */
    private const val RECENT_LINES = 200

    private const val DIRECTORY = "crashes"
    private const val PREFIX = "crash-"
    private const val SUFFIX = ".txt"

    /** Where a report is copied to be shared; the FileProvider hands out cache/shared only. */
    private const val SHARED_NAME = "shared/upchord-crash.txt"

    private val _latest = MutableStateFlow<Long?>(null)

    /** When the newest kept crash happened (epoch ms), or null when there is none. */
    val latest: StateFlow<Long?> = _latest.asStateFlow()

    @Volatile
    private var directory: File? = null

    /**
     * Records every uncaught exception from here on, then hands it to the
     * handler that was there before, so the system's own crash handling is
     * unchanged. Call first thing in `Application.onCreate`.
     */
    fun install(context: Context) {
        val dir = File(context.filesDir, DIRECTORY)
        directory = dir
        _latest.value = reports(dir).firstOrNull()?.lastModified()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Whatever goes wrong here must not stand between the crash and the
            // system's handler: a second exception would hide the first.
            runCatching { write(dir, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Opens the share sheet with the newest report. False when there is none to share. */
    fun shareLatest(context: Context): Boolean {
        val dir = directory ?: return false
        val report = reports(dir).firstOrNull() ?: return false
        val copy = File(context.cacheDir, SHARED_NAME)
        copy.parentFile?.mkdirs()
        report.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "UpChord crash report")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }

    /** Deletes every kept report. */
    fun clear() {
        directory?.let { dir -> reports(dir).forEach { it.delete() } }
        _latest.value = null
    }

    private fun write(dir: File, thread: Thread, error: Throwable) {
        dir.mkdirs()
        val now = System.currentTimeMillis()
        File(dir, "$PREFIX$now$SUFFIX").writeText(report(now, thread.name, error))
        reports(dir).drop(MAX_REPORTS).forEach { it.delete() }
    }

    private fun report(at: Long, threadName: String, error: Throwable): String = buildString {
        appendLine("UpChord crash report")
        appendLine("time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(at))}")
        val header = runCatching { TrackLog.headerLines() }.getOrNull().orEmpty()
        if (header.isEmpty()) {
            appendLine("build: ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        } else {
            header.forEach(::appendLine)
        }
        appendLine("thread: $threadName")
        appendLine()
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        appendLine(TrackLog.redact(trace).trimEnd())
        val recent = runCatching { TrackLog.recent(RECENT_LINES) }.getOrNull().orEmpty()
        if (recent.isNotEmpty()) {
            appendLine()
            appendLine("last ${recent.size} log lines:")
            recent.forEach(::appendLine)
        }
    }

    /** Kept reports, newest first. */
    private fun reports(dir: File): List<File> =
        dir.listFiles { file -> file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX) }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
}
