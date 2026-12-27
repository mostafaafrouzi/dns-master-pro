package com.afrouzi.dnsmaster

import com.afrouzi.dnsmaster.core.network.DohResolver
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class DohResolverTest {
    @Test
    fun reusesTheConnectionAndRejectsErrors() {
        val answer = ByteArray(20) { it.toByte() }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(answer)))
            server.enqueue(MockResponse().setBody(Buffer().write(answer)))
            server.enqueue(MockResponse().setResponseCode(502))
            val url = "http://127.0.0.1:${server.port}/dns-query"
            val query = ByteArray(17)

            assertArrayEquals(answer, DohResolver.resolve(url, emptyList(), query))
            assertArrayEquals(answer, DohResolver.resolve(url, emptyList(), query))
            assertNull(DohResolver.resolve(url, emptyList(), query))

            val first = server.takeRequest()
            assertEquals("application/dns-message", first.getHeader("Content-Type"))
            assertArrayEquals(query, first.body.readByteArray())
            assertEquals(1, server.takeRequest().sequenceNumber)
        }
    }
}
