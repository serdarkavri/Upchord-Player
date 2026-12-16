package com.serdarkavri.upchord.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Answers kept for [ttlMs], with concurrent asks for the same key sharing one
 * load.
 *
 * Built for lookups that are asked again within moments of each other: the
 * same song searched twice while a queue warms, or the same PoToken asked for
 * by two clients of one extraction. A load that is already running is joined
 * rather than started again, and an answer [keep] turns down (an empty search,
 * a failed mint) is handed back without being stored, so the next ask tries
 * again.
 *
 * @param now the clock, in milliseconds; a test drives its own.
 */
class TtlCache<V>(
    private val ttlMs: Long,
    private val maxEntries: Int = 64,
    private val now: () -> Long = { MonotonicClock.nowMs() },
) {
    private class Entry<V>(val value: V, val at: Long)

    private val entries = LinkedHashMap<String, Entry<V>>()
    private val inFlight = HashMap<String, CompletableDeferred<V>>()
    private val lock = Mutex()

    /** The answer for [key]: kept, joined, or loaded now. */
    suspend fun get(key: String, keep: (V) -> Boolean = { true }, load: suspend () -> V): V {
        val pending: CompletableDeferred<V>
        val owner: Boolean
        lock.withLock {
            entries[key]?.let { entry ->
                if (now() - entry.at < ttlMs) return entry.value
                entries.remove(key)
            }
            val running = inFlight[key]
            if (running != null) {
                pending = running
                owner = false
            } else {
                pending = CompletableDeferred()
                inFlight[key] = pending
                owner = true
            }
        }
        if (!owner) return pending.await()
        val value = try {
            load()
        } catch (error: Throwable) {
            lock.withLock { inFlight.remove(key) }
            pending.completeExceptionally(error)
            throw error
        }
        lock.withLock {
            inFlight.remove(key)
            if (keep(value)) {
                entries[key] = Entry(value, now())
                while (entries.size > maxEntries) entries.remove(entries.keys.first())
            }
        }
        pending.complete(value)
        return value
    }

    /** Forgets every kept answer; loads already running finish for their own askers. */
    suspend fun clear() {
        lock.withLock { entries.clear() }
    }
}
