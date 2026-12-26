package com.afrouzi.dnsmaster.core.network

/** LRU cache of raw DNS responses that honours, and counts down, their TTLs. */
class LocalDnsCache(
    private val maxEntries: Int = 1000,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }
) {

    private companion object {
        const val MAX_TTL_SECONDS = 86400L
        const val TYPE_OPT = 41
    }

    private class CachedResponse(val bytes: ByteArray, val storedAt: Long, val expiresAt: Long)

    private val lruMap = object : LinkedHashMap<String, CachedResponse>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResponse>?) =
            size > maxEntries
    }

    /** Extracts "qname_qtype" from the question of a query or response. */
    fun extractQuestionKey(dnsPayload: ByteArray): String? {
        if (dnsPayload.size < 12) return null
        var offset = 12
        val name = StringBuilder()

        while (true) {
            if (offset >= dnsPayload.size) return null
            val len = dnsPayload[offset].toInt() and 0xFF
            offset++
            if (len == 0) break
            // DNS pointer in question section is invalid
            if ((len and 0xC0) != 0) return null
            if (offset + len > dnsPayload.size) return null

            if (name.isNotEmpty()) name.append('.')
            name.append(String(dnsPayload, offset, len, Charsets.ISO_8859_1))
            offset += len
        }

        if (offset + 4 > dnsPayload.size) return null
        return "${name.toString().lowercase()}_${dnsPayload.short(offset)}"
    }

    /** Returns a valid cached response carrying the client's transaction ID and the remaining TTLs. */
    fun get(key: String, clientTransactionId: Int): ByteArray? {
        val now = nowMs()
        val entry = synchronized(lruMap) {
            val found = lruMap[key] ?: return null
            if (now >= found.expiresAt) {
                lruMap.remove(key)
                return null
            }
            found
        }

        val response = entry.bytes.clone()
        response[0] = (clientTransactionId shr 8).toByte()
        response[1] = clientTransactionId.toByte()
        val elapsedSeconds = (now - entry.storedAt) / 1000
        forEachTtl(response) { offset, ttl, _ ->
            val remaining = (ttl - elapsedSeconds).coerceAtLeast(0)
            for (i in 0..3) response[offset + i] = (remaining shr (24 - 8 * i)).toByte()
        }
        return response
    }

    /** Caches a successful, complete response for as long as its shortest-lived answer. */
    fun put(key: String, response: ByteArray) {
        if (response.size < 12) return
        val truncated = (response[2].toInt() and 0x02) != 0
        val rcode = response[3].toInt() and 0x0F
        if (truncated || rcode != 0) return

        var lowestTtl = Long.MAX_VALUE
        val complete = forEachTtl(response) { _, ttl, isAnswer ->
            if (isAnswer) lowestTtl = minOf(lowestTtl, ttl)
        }
        if (!complete || lowestTtl == Long.MAX_VALUE || lowestTtl <= 0) return

        val now = nowMs()
        val entry = CachedResponse(response.clone(), now, now + minOf(lowestTtl, MAX_TTL_SECONDS) * 1000)
        synchronized(lruMap) { lruMap[key] = entry }
    }

    /** Visits the TTL of every record except OPT. Returns false if the message is malformed. */
    private inline fun forEachTtl(data: ByteArray, visit: (offset: Int, ttl: Long, isAnswer: Boolean) -> Unit): Boolean {
        val answers = data.short(6)
        val records = answers + data.short(8) + data.short(10)
        var offset = 12
        for (i in 0 until data.short(4)) offset = skipName(data, offset) + 4

        for (i in 0 until records) {
            offset = skipName(data, offset)
            if (offset + 10 > data.size) return false
            if (data.short(offset) != TYPE_OPT) {
                val ttl = (data.short(offset + 4).toLong() shl 16) or data.short(offset + 6).toLong()
                visit(offset + 4, ttl, i < answers)
            }
            offset += 10 + data.short(offset + 8)
        }
        return offset <= data.size
    }

    private fun skipName(data: ByteArray, start: Int): Int {
        var offset = start
        while (offset < data.size) {
            val len = data[offset].toInt() and 0xFF
            if (len == 0) return offset + 1
            if ((len and 0xC0) == 0xC0) return offset + 2
            offset += 1 + len
        }
        return offset
    }

    private fun ByteArray.short(offset: Int): Int =
        ((this[offset].toInt() and 0xFF) shl 8) or (this[offset + 1].toInt() and 0xFF)
}
