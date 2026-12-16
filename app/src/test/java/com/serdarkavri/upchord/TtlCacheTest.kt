package com.serdarkavri.upchord

import com.serdarkavri.upchord.data.TtlCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TtlCacheTest {
    private var clock = 0L

    @Test
    fun keptAnswerIsNotLoadedAgainWithinItsTime() = runTest {
        val cache = TtlCache<String>(ttlMs = 1_000L, now = { clock })
        var loads = 0
        repeat(3) { cache.get("song") { loads++; "stream" } }
        assertEquals(1, loads)
        clock = 1_000L
        cache.get("song") { loads++; "stream" }
        assertEquals(2, loads)
    }

    @Test
    fun overlappingAsksShareOneLoad() = runTest {
        val cache = TtlCache<String>(ttlMs = 1_000L, now = { clock })
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        val first = async { cache.get("token") { loads++; gate.await(); "minted" } }
        val second = async { cache.get("token") { loads++; "minted again" } }
        testScheduler.advanceUntilIdle()
        gate.complete(Unit)
        assertEquals("minted", first.await())
        assertEquals("minted", second.await())
        assertEquals(1, loads)
    }

    @Test
    fun rejectedAnswerIsAskedAgain() = runTest {
        val cache = TtlCache<List<String>>(ttlMs = 1_000L, now = { clock })
        var loads = 0
        repeat(2) { cache.get("query", keep = { it.isNotEmpty() }) { loads++; emptyList() } }
        assertEquals(2, loads)
    }
}
