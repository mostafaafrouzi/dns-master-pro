package com.afrouzi.dnsmaster

import com.afrouzi.dnsmaster.service.DnsPacketForwarder
import com.afrouzi.dnsmaster.service.TunDevice
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class DnsPacketForwarderTest {

    private class FakeTun : TunDevice {
        val incoming = LinkedBlockingQueue<ByteArray>()
        val outgoing = LinkedBlockingQueue<ByteArray>()
        @Volatile var closed = false

        override fun read(buffer: ByteArray): Int {
            val packet = incoming.take()
            if (packet.isEmpty()) return -1
            packet.copyInto(buffer)
            return packet.size
        }
        override fun write(packet: ByteArray) { outgoing.add(packet) }
        override fun shutdown() { incoming.add(ByteArray(0)) }
        override fun close() { closed = true }
    }

    /** A DNS server on a loopback port, driven step by step by the test. */
    private class FakeServer {
        val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val address get() = InetSocketAddress(socket.localAddress, socket.localPort)

        fun receive(timeoutMs: Int = 2000): DatagramPacket? {
            socket.soTimeout = timeoutMs
            val packet = DatagramPacket(ByteArray(1500), 1500)
            return try { socket.receive(packet); packet } catch (e: SocketTimeoutException) { null }
        }
        fun answer(query: DatagramPacket, response: ByteArray = responseTo(query.bytes())) {
            socket.send(DatagramPacket(response, response.size, query.socketAddress))
        }
    }

    private val tun = FakeTun()
    private val servers = mutableListOf<FakeServer>()
    private var forwarder: DnsPacketForwarder? = null
    private var thread: Thread? = null

    private fun server() = FakeServer().also { servers.add(it) }

    private fun start(vararg upstreams: FakeServer) {
        forwarder = DnsPacketForwarder(
            tun = tun,
            upstreams = upstreams.map { it.address },
            protectSocket = { true },
            failoverMs = 200
        )
        thread = Thread(forwarder).also { it.start() }
    }

    @After
    fun tearDown() {
        forwarder?.stop()
        servers.forEach { it.socket.close() }
    }

    private fun reply(timeoutMs: Long = 2000): ByteArray? = tun.outgoing.poll(timeoutMs, TimeUnit.MILLISECONDS)

    @Test
    fun answerReachesClientWithItsOwnTransactionId() {
        val server = server()
        start(server)
        tun.incoming.add(clientPacket(port = 1111, id = 7, domain = "a.com"))
        server.answer(server.receive()!!)

        val reply = reply()!!
        assertEquals(1111, reply.short(22))
        assertEquals(7, reply.short(28))
    }

    @Test
    fun silentPrimaryFailsOverToSecondaryWhichIsThenPreferred() {
        val primary = server()
        val secondary = server()
        start(primary, secondary)

        tun.incoming.add(clientPacket(1111, 7, "a.com"))
        assertNotNull(primary.receive())
        secondary.answer(secondary.receive()!!)
        assertEquals(1111, reply()!!.short(22))

        tun.incoming.add(clientPacket(2222, 8, "b.com"))
        secondary.answer(secondary.receive()!!)
        assertEquals(2222, reply()!!.short(22))
        assertNull("Primary should be skipped after failing", primary.receive(100))
    }

    @Test
    fun equalClientIdsDoNotGetMixedUp() {
        val server = server()
        start(server)
        tun.incoming.add(clientPacket(1111, 7, "a.com"))
        tun.incoming.add(clientPacket(2222, 7, "b.com"))
        val first = server.receive()!!
        val second = server.receive()!!

        server.answer(second)
        assertEquals(2222, reply()!!.short(22))
        server.answer(first)
        assertEquals(1111, reply()!!.short(22))
    }

    @Test
    fun forgedResponsesAreIgnored() {
        val server = server()
        val attacker = server()
        start(server)
        tun.incoming.add(clientPacket(1111, 7, "a.com"))
        val query = server.receive()!!

        attacker.answer(query)
        assertNull("Reply from another address", reply(150))

        val wrongQuestion = query.bytes().also { it[13] = 'z'.code.toByte() }
        server.answer(query, responseTo(wrongQuestion))
        assertNull("Reply to another question", reply(150))

        server.answer(query)
        assertEquals(1111, reply()!!.short(22))
    }

    @Test
    fun stopReleasesTheTunDevice() {
        start(server())
        forwarder!!.stop()
        thread!!.join(2000)
        assertFalse(thread!!.isAlive)
        assertTrue(tun.closed)
    }

    @Test
    fun truncatedAnswerIsFetchedAgainOverTcp() {
        val server = server()
        java.net.ServerSocket(server.address.port, 5, server.address.address).use { tcp ->
            start(server)
            tun.incoming.add(clientPacket(1111, 7, "a.com"))
            val query = server.receive()!!
            server.answer(query, responseTo(query.bytes()).also { it[2] = 0x83.toByte() })

            tcp.soTimeout = 2000
            tcp.accept().use { client ->
                val input = java.io.DataInputStream(client.getInputStream())
                val request = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
                val full = responseTo(request) + ByteArray(1800)
                client.getOutputStream().write(ByteBuffer.allocate(2 + full.size).putShort(full.size.toShort()).put(full).array())
            }
            val reply = reply()!!
            assertEquals(7, reply.short(28))
            assertTrue("Complete answer", reply.size > 1800 && reply[30].toInt() and 0x02 == 0)
        }
    }

    @Test
    fun encryptedFailureIsNotSentInPlainTextUnlessAllowed() {
        for (allowed in listOf(false, true)) {
            val server = server()
            val device = FakeTun()
            val forwarder = DnsPacketForwarder(
                tun = device, upstreams = listOf(server.address), protectSocket = { true },
                encryptedResolver = { null }, allowPlainFallback = allowed
            )
            Thread(forwarder).start()
            device.incoming.add(clientPacket(1111, 7, "a.com"))
            val query = server.receive(if (allowed) 2000 else 200)
            assertEquals(allowed, query != null)
            if (!allowed) {
                val reply = device.outgoing.poll(2, TimeUnit.SECONDS)!!
                assertEquals("SERVFAIL", 2, reply[31].toInt() and 0x0F)
            }
            forwarder.stop()
        }
    }

    @Test
    fun reportsWhenEncryptedDnsKeepsFailingAndWhenItRecovers() {
        val reports = java.util.concurrent.LinkedBlockingQueue<Boolean>()
        var working = false
        val device = FakeTun()
        val forwarder = DnsPacketForwarder(
            tun = device, upstreams = emptyList(), protectSocket = { true },
            encryptedResolver = { if (working) responseTo(it) else null },
            onEncryptedFailing = { reports.add(it) }
        )
        Thread(forwarder).start()
        fun ask(id: Int) {
            device.incoming.add(clientPacket(1111, id, "a$id.com"))
            assertNotNull(device.outgoing.poll(2, TimeUnit.SECONDS))
        }
        ask(1)
        ask(2)
        assertNull("Two failures may be a hiccup", reports.poll())
        ask(3)
        assertEquals(true, reports.poll())
        working = true
        ask(4)
        assertEquals(false, reports.poll())
        forwarder.stop()
    }

    @Test
    fun tcpConnectionsAreRefusedAtOnce() {
        start(server())
        tun.incoming.add(ByteBuffer.allocate(40)
            .put(0x45).put(0).putShort(40).putInt(0).put(64).put(6).putShort(0)
            .put(byteArrayOf(10, 0, 0, 2)).put(byteArrayOf(10, 0, 0, 1))
            .putShort(5555).putShort(853).putInt(1000).putInt(0)
            .put(0x50).put(0x02).putShort(100).putInt(0).array())
        val reset = reply()!!
        assertEquals(853, reset.short(20))
        assertEquals(5555, reset.short(22))
        assertEquals("Acknowledges the SYN", 1001, ByteBuffer.wrap(reset).getInt(28))
        assertEquals("RST and ACK", 0x14, reset[33].toInt())
        val pseudo = reset.copyOfRange(12, 20) + byteArrayOf(0, 6, 0, 20) + reset.copyOfRange(20, 40)
        for (block in listOf(reset.copyOf(20), pseudo)) {
            var sum = (block.indices step 2).sumOf { block.short(it) }
            while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
            assertEquals("Checksum", 0xFFFF, sum)
        }
    }

    private companion object {
        fun DatagramPacket.bytes(): ByteArray = data.copyOf(length)

        fun ByteArray.short(offset: Int) = ByteBuffer.wrap(this).getShort(offset).toInt() and 0xFFFF

        fun query(id: Int, domain: String): ByteArray {
            val name = domain.split(".").flatMap { listOf(it.length.toByte()) + it.toByteArray().toList() }
            return ByteBuffer.allocate(12 + name.size + 1 + 4)
                .putShort(id.toShort()).putShort(0x0100).putShort(1).putShort(0).putShort(0).putShort(0)
                .put(name.toByteArray()).put(0).putShort(1).putShort(1)
                .array()
        }

        /** Echoes the question and adds one A record. */
        fun responseTo(query: ByteArray): ByteArray =
            ByteBuffer.allocate(query.size + 16)
                .put(query)
                .putShort(0xC00C.toShort()).putShort(1).putShort(1).putInt(60).putShort(4)
                .put(byteArrayOf(1, 2, 3, 4))
                .putShort(2, 0x8180.toShort())
                .putShort(6, 1)
                .array()

        /** IPv4/UDP packet as an app would send it into the tunnel. */
        fun clientPacket(port: Int, id: Int, domain: String): ByteArray {
            val dns = query(id, domain)
            return ByteBuffer.allocate(28 + dns.size)
                .put(0x45).put(0).putShort((28 + dns.size).toShort()).putInt(0)
                .put(64).put(17).putShort(0)
                .put(byteArrayOf(192.toByte(), 0, 2, 1)).put(byteArrayOf(192.toByte(), 0, 2, 53))
                .putShort(port.toShort()).putShort(53).putShort((8 + dns.size).toShort()).putShort(0)
                .put(dns)
                .array()
        }
    }
}
