package com.curseyoubuild.sdk.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NonceStoreTest {

    private var now = 1_000L

    private fun store() = NonceStore(nowMs = { now })

    @Test
    fun `a nonce is issued once and consumed once`() {
        val store = store()
        val nonce = store.issue("keyA")

        assertTrue(store.consume(nonce, "keyA"))
        assertFalse(store.consume(nonce, "keyA"))
    }

    @Test
    fun `a nonce is bound to the key that asked for it`() {
        val store = store()
        val nonce = store.issue("keyA")

        assertFalse(store.consume(nonce, "keyB"))
        assertEquals(0, store.size())
    }

    @Test
    fun `a nonce expires after its ttl`() {
        val store = store()
        val nonce = store.issue("keyA")
        now += 60_001L

        assertFalse(store.consume(nonce, "keyA"))
    }

    @Test
    fun `live nonces are capped and the oldest is evicted`() {
        val store = store()
        val first = store.issue("keyA")
        repeat(7) { store.issue("keyA") }
        val ninth = store.issue("keyA")

        assertEquals(8, store.size())
        assertFalse(store.consume(first, "keyA"))
        assertTrue(store.consume(ninth, "keyA"))
    }

    @Test
    fun `nonces are random and unique`() {
        val store = store()
        val nonces = (1..32).map { store.issue("keyA") }

        assertEquals(nonces.size, nonces.toSet().size)
        assertNotEquals(nonces.first(), nonces.last())
    }

    @Test
    fun `concurrent consumption yields exactly one success`() {
        val store = store()
        val nonce = store.issue("keyA")
        val threads = 16
        val successes = AtomicInteger()
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) {
                pool.execute {
                    ready.countDown()
                    go.await()
                    if (store.consume(nonce, "keyA")) successes.incrementAndGet()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertEquals(1, successes.get())
    }
}
