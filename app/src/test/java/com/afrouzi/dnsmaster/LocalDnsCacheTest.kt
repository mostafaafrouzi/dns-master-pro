package com.afrouzi.dnsmaster

import com.afrouzi.dnsmaster.core.network.LocalDnsCache
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class LocalDnsCacheTest {
    private var now = 0L
    private val cache = LocalDnsCache(maxEntries = 2, nowMs = { now })

    private fun response(ttl: Int, flags: Int = 0x8180): ByteArray = ByteBuffer.allocate(33)
        .putShort(1).putShort(flags.toShort()).putShort(1).putShort(1).putShort(0).putShort(0)
        .put(0).putShort(1).putShort(1)
        .put(0).putShort(1).putShort(1).putInt(ttl).putShort(1).put(9)
        .array().copyOf(29)

    private fun ttlOf(r: ByteArray) = ByteBuffer.wrap(r).getInt(22)

    @Test
    fun ttlCountsDownAndExpires() {
        cache.put("a", response(60))
        now = 25_000
        val hit = cache.get("a", 0xBEEF)!!
        assertEquals(35, ttlOf(hit))
        assertEquals(0xBE.toByte(), hit[0])
        now = 60_000
        assertNull(cache.get("a", 1))
    }

    @Test
    fun uncacheableResponsesAreNotStored() {
        cache.put("zero", response(0))
        cache.put("truncated", response(60, 0x8380))
        cache.put("servfail", response(60, 0x8182))
        cache.put("malformed", response(60).copyOf(20))
        for (key in listOf("zero", "truncated", "servfail", "malformed")) assertNull(key, cache.get(key, 1))
    }

    @Test
    fun oldestEntryIsEvicted() {
        for (key in listOf("a", "b", "c")) cache.put(key, response(60))
        assertNull(cache.get("a", 1))
        assertNotNull(cache.get("c", 1))
    }
}
