package com.serdarkavri.upchord.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.metrolist.innertubex.sabr.SabrChunk
import com.metrolist.innertubex.sabr.SabrFailureKind
import com.metrolist.innertubex.sabr.findSabrProtocolException
import com.serdarkavri.upchord.data.TrackLog
import com.serdarkavri.upchord.data.innertube.InnerTubeXResolver
import com.serdarkavri.upchord.data.innertube.StreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Reads a track YouTube serves only over SABR, for ExoPlayer.
 *
 * SABR is not a URL that can be fetched. It is a conversation: the client says
 * where it is and what it can hold, and the server answers with the next few
 * seconds of the one format it was told to send. What comes back is the
 * file's own bytes, in order, which is what makes it possible to treat it as
 * an ordinary progressive source at all — [SabrSession] lays the answers end to
 * end, and a read at an offset waits until that offset has arrived.
 *
 * Reads are served from memory rather than by asking the server again. A seek
 * backwards, or the re-open the cache makes at the end of what it holds, costs
 * nothing; a seek forwards waits for the session to catch up, which it does
 * at network speed since it is not paced against the playhead.
 *
 * The length comes from the format the session was opened with. That is what
 * lets the cache above this know when the entry is whole, as it would from a
 * `Content-Range`.
 */
class SabrDataSource : BaseDataSource(/* isNetwork = */ true) {

    private var session: SabrSession? = null
    private var openedUri: Uri? = null
    private var position = 0L
    private var endPosition = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        require(uri.scheme == StreamResolver.SABR_SCHEME) { "SabrDataSource cannot open ${uri.scheme}" }
        val videoId = uri.getQueryParameter("v") ?: throw IOException("Not a SABR track: $uri")
        transferInitializing(dataSpec)
        val plan = StreamResolver.sabrPlanFor(videoId)
            // Not an I/O failure worth a backoff of its own: whoever asked
            // resolved a moment ago, so a plan that is gone has expired or
            // failed, and the retry resolves it afresh.
            ?: throw IOException("The SABR session for $videoId is no longer available")
        val total = plan.bootstrap.contentLengthBytes?.takeIf { it > 0 } ?: C.LENGTH_UNSET.toLong()
        position = dataSpec.position.coerceAtLeast(0)
        if (total != C.LENGTH_UNSET.toLong() && position >= total) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        endPosition = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() ->
                (position + dataSpec.length).let { if (total == C.LENGTH_UNSET.toLong()) it else minOf(it, total) }
            else -> total
        }
        session = SabrSessions.acquire(videoId, plan, total)
        openedUri = uri
        transferStarted(dataSpec)
        return if (endPosition == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else endPosition - position
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val current = session ?: throw IOException("SabrDataSource is not open")
        if (endPosition != C.LENGTH_UNSET.toLong() && position >= endPosition) return C.RESULT_END_OF_INPUT
        val wanted = if (endPosition == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), endPosition - position).toInt()
        val read = current.read(position, buffer, offset, wanted)
        if (read == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
        position += read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        val closing = session
        session = null
        openedUri = null
        if (closing != null) {
            SabrSessions.release(closing)
            transferEnded()
        }
    }

    /** Routes `sabr` to [SabrDataSource] and everything else to [downstream]. */
    class RoutingFactory(private val downstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = RoutingDataSource(downstream.createDataSource())

        private class RoutingDataSource(private val inner: DataSource) : DataSource {
            private val sabr = SabrDataSource()
            private var active: DataSource = inner

            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                inner.addTransferListener(transferListener)
                sabr.addTransferListener(transferListener)
            }

            override fun open(dataSpec: DataSpec): Long {
                active = if (dataSpec.uri.scheme == StreamResolver.SABR_SCHEME) sabr else inner
                return active.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                active.read(buffer, offset, length)

            override fun getUri(): Uri? = active.uri

            override fun close() = active.close()
        }
    }
}

/**
 * One track's bytes as they arrive over SABR, laid end to end.
 *
 * Filled by a coroutine of its own and read from ExoPlayer's loader thread, so
 * everything shared sits behind [lock]. Chunks are kept as they arrived rather
 * than copied into one array that would have to grow: a read finds its chunk by
 * offset and copies out of it.
 */
internal class SabrSession(
    val videoId: String,
    private val plan: InnerTubeXResolver.SabrPlan,
    private val total: Long,
    private val scope: CoroutineScope,
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val chunks = ArrayList<ByteArray>()
    private val starts = ArrayList<Long>()
    private var written = 0L
    private var finished = false
    private var failure: Throwable? = null

    /** How many opens are reading from this; a session nobody reads is the only kind that can be dropped. */
    var readers = 0
    var lastUsedMs = System.nanoTime() / 1_000_000

    private val job: Job = scope.launch(Dispatchers.IO + TrackLog.about(videoId)) {
        try {
            InnerTubeXResolver.sabrChunks(plan).collect { append(it) }
            lock.withLock {
                finished = true
                changed.signalAll()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            fail(e)
        }
    }

    private fun append(chunk: SabrChunk) {
        lock.withLock {
            // In order and without gaps is what the transport promises. Anything
            // else means the bytes in hand are not the file, and playing them
            // would be a decoder error at some arbitrary later point.
            if (chunk.startRange > written) {
                throw IOException("SABR skipped from byte $written to ${chunk.startRange}")
            }
            val end = chunk.endRangeExclusive
            if (end <= written) return
            val skip = (written - chunk.startRange).toInt()
            val data = if (skip == 0) chunk.data else chunk.data.copyOfRange(skip, chunk.data.size)
            if (written + data.size > MAX_BYTES || (total > 0 && written + data.size > total)) {
                throw IOException("SABR sent more than the ${if (total > 0) total else MAX_BYTES} bytes it declared")
            }
            starts.add(written)
            chunks.add(data)
            written += data.size
            changed.signalAll()
        }
    }

    private fun fail(error: Throwable) {
        val protocol = error.findSabrProtocolException()
        if (protocol?.kind == SabrFailureKind.ATTESTATION_REQUIRED) {
            // The token that was minted was refused; the next one has to start
            // from a fresh attestation or it will be refused too.
            scope.launch { InnerTubeXResolver.invalidateAttestation() }
        }
        StreamResolver.onSabrFailed(videoId, error)
        lock.withLock {
            failure = error
            changed.signalAll()
        }
    }

    /**
     * Copies up to [length] bytes of the file starting at [position] into
     * [target], waiting for them to arrive if they have not.
     *
     * @return how many were copied, or [androidx.media3.common.C.RESULT_END_OF_INPUT]
     *   when [position] is at the end of a file that is complete.
     */
    fun read(position: Long, target: ByteArray, offset: Int, length: Int): Int {
        var idleSince = System.nanoTime()
        var lastSeenWritten = -1L
        lock.lock()
        try {
            while (true) {
                if (position < written) return copy(position, target, offset, length)
                failure?.let { throw IOException("SABR stream failed: ${it.message}", it) }
                if (finished) {
                    // A session that ends short is a file with its tail missing,
                    // which the decoder would only find out about at the very end.
                    if (total > 0 && written < total) {
                        throw IOException("SABR ended at $written of $total bytes")
                    }
                    return C.RESULT_END_OF_INPUT
                }
                val waited = System.nanoTime() - idleSince
                if (waited > STALL_TIMEOUT_NS) {
                    throw IOException("SABR sent nothing for ${TimeUnit.NANOSECONDS.toSeconds(waited)}s at byte $written")
                }
                try {
                    changed.await(WAIT_SLICE_MS, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Interrupted while waiting for SABR bytes")
                }
                // Progress anywhere in the file counts, not only at this offset:
                // a seek ahead of the session is not stalled while it is catching up.
                if (written > lastSeenWritten) {
                    lastSeenWritten = written
                    idleSince = System.nanoTime()
                }
            }
        } finally {
            lock.unlock()
        }
    }

    private fun copy(position: Long, target: ByteArray, offset: Int, length: Int): Int {
        var low = 0
        var high = starts.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (starts[mid] <= position) low = mid else high = mid - 1
        }
        val chunk = chunks[low]
        val inChunk = (position - starts[low]).toInt()
        val count = minOf(length, chunk.size - inChunk)
        System.arraycopy(chunk, inChunk, target, offset, count)
        return count
    }

    fun cancel() {
        job.cancel()
        lock.withLock {
            chunks.clear()
            starts.clear()
            changed.signalAll()
        }
    }

    private companion object {
        /**
         * A song is a few megabytes. This only exists so a multi-hour mix cannot
         * fill the phone's memory: it fails here, and the walk falls back to the
         * scrape for it.
         */
        const val MAX_BYTES = 64L * 1024 * 1024

        /** Longest the server may be silent before the read gives up, so the player's retry can run. */
        val STALL_TIMEOUT_NS = TimeUnit.SECONDS.toNanos(30)

        const val WAIT_SLICE_MS = 500L
    }
}

/**
 * The sessions in flight, one per track.
 *
 * A re-open of a track already being read — the cache asking again at the end
 * of what it holds, a seek — joins the session instead of starting a second
 * conversation with the server, which would send the whole file a second time.
 */
internal object SabrSessions {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sessions = ConcurrentHashMap<String, SabrSession>()

    /** Sessions nobody is reading are kept this long for a seek back into them, then dropped. */
    private const val IDLE_MS = 60_000L

    /** Only the one playing and the one being warmed are worth their memory. */
    private const val MAX_IDLE_SESSIONS = 2

    @Synchronized
    fun acquire(videoId: String, plan: InnerTubeXResolver.SabrPlan, total: Long): SabrSession {
        prune()
        val existing = sessions[videoId]
        // A failed session was removed by [release] or [onFailed]; one that is
        // still here is either filling or complete and can be read.
        val session = existing ?: SabrSession(videoId, plan, total, scope).also { sessions[videoId] = it }
        session.readers++
        session.lastUsedMs = nowMs()
        return session
    }

    @Synchronized
    fun release(session: SabrSession) {
        session.readers = (session.readers - 1).coerceAtLeast(0)
        session.lastUsedMs = nowMs()
        // The plan is dropped when a session fails, and a session whose plan is
        // gone can never be re-opened usefully — it is the failure that
        // remains in it. Forgetting it here lets the retry start clean.
        if (StreamResolver.sabrPlanFor(session.videoId) == null) {
            sessions.remove(session.videoId, session)
            session.cancel()
        }
    }

    private fun prune() {
        val now = nowMs()
        val idle = sessions.values.filter { it.readers == 0 }
        idle.filter { now - it.lastUsedMs > IDLE_MS }.forEach { drop(it) }
        val remaining = sessions.values.filter { it.readers == 0 }.sortedBy { it.lastUsedMs }
        remaining.dropLast(MAX_IDLE_SESSIONS).forEach { drop(it) }
    }

    private fun drop(session: SabrSession) {
        sessions.remove(session.videoId, session)
        session.cancel()
    }

    private fun nowMs() = System.nanoTime() / 1_000_000
}
