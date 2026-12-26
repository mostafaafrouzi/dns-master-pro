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
