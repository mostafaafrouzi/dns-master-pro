package com.afrouzi.dnsmaster.service

import android.util.Log
import com.afrouzi.dnsmaster.core.network.LocalDnsCache
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Forwards DNS queries read from [tun] to [upstreams], in order of preference.
 *
 * A query that a server does not answer within [failoverMs] is also sent to the next server.
 */
class DnsPacketForwarder(
    private val tun: TunDevice,
    private val upstreams: List<InetSocketAddress>,
    private val protectSocket: (DatagramSocket) -> Boolean,
    private val protectTcpSocket: (Socket) -> Boolean = { true },
    /** Resolves a query over an encrypted channel; null if queries should be sent in plain text. */
    private val encryptedResolver: ((ByteArray) -> ByteArray?)? = null,
    /** Whether a query may be sent in plain text after [encryptedResolver] failed. */
    private val allowPlainFallback: Boolean = false,
    /** Called with true after [ENCRYPTED_FAILURES] failures in a row, and with false after a success. */
    private val onEncryptedFailing: ((Boolean) -> Unit)? = null,
    private val isLocalCacheEnabled: Boolean = true,
    private val failoverMs: Long = 1200,
    private val onCacheHit: (() -> Unit)? = null,
    /** Called with the host name of every query. */
    private val onQuery: ((String) -> Unit)? = null
) : Runnable {

    companion object {
        private const val TAG = "DnsPacketForwarder"
        private const val BUFFER_SIZE = 4096
        private const val TCP_PROTOCOL = 6
        private const val UDP_PROTOCOL = 17
        private const val TCP_TIMEOUT_MS = 3000
        private const val MAX_PENDING = 2048
        private const val MAX_UDP_PAYLOAD = 65535 - 28
        private const val PREFERENCE_MS = 30_000L
        private const val ENCRYPTED_FAILURES = 3
    }

    private val isRunning = AtomicBoolean(true)
    private val encryptedFailures = AtomicInteger()
    private val random = SecureRandom()

    /** In-flight queries by the random ID we use upstream (client IDs may collide). */
    private val pendingQueries = ConcurrentHashMap<Int, PendingQuery>()
    private val dnsCache = LocalDnsCache(500)
    /** For blocking lookups: encrypted DNS and DNS over TCP. */
    private val blockingExecutor = Executors.newFixedThreadPool(16)
    private val timer = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }

    @Volatile private var upstreamSocket: DatagramSocket? = null

    /** Server that answered after others failed; tried first until [preferredUntil]. */
    @Volatile private var preferredServer = 0
    @Volatile private var preferredUntil = Long.MIN_VALUE

    private class ClientSession(
        val clientIp: ByteArray,
        val clientPort: Int,
        val serverIp: ByteArray,
        val serverPort: Int
    )

    private class PendingQuery(
        val session: ClientSession,
        val clientId: Int,
        val upstreamId: Int,
        val payload: ByteArray,
        val questionKey: String?,
        val order: List<Int>
    ) {
        /** Number of entries of [order] already tried. */
        @Volatile var tried = 0
    }

    /** Asks the forwarder to stop; the thread executing [run] then releases the TUN device. */
    fun stop() {
        Log.i(TAG, "Stopping DnsPacketForwarder")
        isRunning.set(false)
        tun.shutdown()
        upstreamSocket?.close()
        blockingExecutor.shutdownNow()
        timer.shutdownNow()
    }

    override fun run() {
        Log.i(TAG, "DnsPacketForwarder started. Upstreams: $upstreams, encrypted: ${encryptedResolver != null}, Cache: $isLocalCacheEnabled")

        try {
            val socket = DatagramSocket()
            upstreamSocket = socket
            if (!protectSocket(socket)) {
                Log.e(TAG, "Failed to protect DatagramSocket")
            }
            Thread({ receiveLoop(socket) }, "DnsReceiverThread").start()

            val packetBuffer = ByteArray(BUFFER_SIZE)
            while (isRunning.get()) {
                val length = tun.read(packetBuffer)
                if (length < 0) break
                try {
                    handleTunPacket(packetBuffer, length, socket)
                } catch (e: RejectedExecutionException) {
                    break // stop() was called
                } catch (e: Exception) {
                    Log.w(TAG, "Dropping malformed packet", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Forwarder loop fatal error", e)
        } finally {
            Log.i(TAG, "DnsPacketForwarder shutting down")
            stop()
            tun.close()
        }
    }

    private fun receiveLoop(socket: DatagramSocket) {
        val recvBuffer = ByteArray(BUFFER_SIZE)
        while (isRunning.get()) {
            try {
                val packet = DatagramPacket(recvBuffer, recvBuffer.size)
                socket.receive(packet)
                handleUpstreamResponse(
                    recvBuffer.copyOf(packet.length),
                    InetSocketAddress(packet.address, packet.port)
                )
            } catch (e: Exception) {
                if (!isRunning.get() || socket.isClosed) break
                Log.e(TAG, "Receiver thread error", e)
            }
        }
    }

    private fun handleUpstreamResponse(response: ByteArray, sender: InetSocketAddress) {
        if (response.size < 12) return
        val id = readShort(response, 0)
        val query = pendingQueries[id] ?: return

        // Accept only a reply to this very question, from a server we actually asked.
        val position = query.order.take(query.tried).indexOfFirst { upstreams[it] == sender }
        if (position < 0 || !isResponseTo(query, response)) {
            Log.w(TAG, "Ignoring unexpected DNS response from $sender")
            return
        }
        if (!pendingQueries.remove(id, query)) return

        if (position > 0) {
            preferredServer = query.order[position]
            preferredUntil = nowMs() + PREFERENCE_MS
        }

        val truncated = (response[2].toInt() and 0x02) != 0
        if (truncated) {
            // The client could only retry over TCP, which the tunnel does not carry: do it here
            blockingExecutor.execute { deliver(query, queryOverTcp(query, sender) ?: response) }
        } else {
            deliver(query, response)
        }
    }

    private fun deliver(query: PendingQuery, response: ByteArray) {
        writeShort(response, 0, query.clientId)
        if (isLocalCacheEnabled && query.questionKey != null) {
            dnsCache.put(query.questionKey, response)
        }
        sendTunResponse(query.session, response)
    }

    private fun queryOverTcp(query: PendingQuery, server: InetSocketAddress): ByteArray? {
        return try {
            Socket().use { socket ->
                protectTcpSocket(socket)
                socket.soTimeout = TCP_TIMEOUT_MS
                socket.connect(server, TCP_TIMEOUT_MS)
                val request = ByteArray(2 + query.payload.size)
                writeShort(request, 0, query.payload.size)
                query.payload.copyInto(request, 2)
                socket.getOutputStream().write(request)

                val input = DataInputStream(socket.getInputStream())
                val response = ByteArray(input.readUnsignedShort())
                input.readFully(response)
                response.takeIf {
                    it.size in 12..MAX_UDP_PAYLOAD && readShort(it, 0) == query.upstreamId && isResponseTo(query, it)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "DNS over TCP to $server failed: ${e.message}")
            null
        }
    }

    private fun isResponseTo(query: PendingQuery, response: ByteArray): Boolean {
        val isResponse = (response[2].toInt() and 0x80) != 0
        if (!isResponse) return false
        val rcode = response[3].toInt() and 0x0F
        // Servers may omit the question in error replies
        if (readShort(response, 4) == 0) return rcode != 0
        return dnsCache.extractQuestionKey(response) == query.questionKey
    }

    private fun handleTunPacket(buffer: ByteArray, length: Int, socket: DatagramSocket) {
        if (length < 28) return

        val version = (buffer[0].toInt() shr 4) and 0x0F
        if (version != 4) return

        val protocol = buffer[9].toInt() and 0xFF
        if (protocol == TCP_PROTOCOL) {
            // Fail fast (e.g. DNS over TLS probes) instead of letting the client time out
            buildTcpReset(buffer, length)?.let { tun.write(it) }
            return
        }
        if (protocol != UDP_PROTOCOL) return

        val ipHeaderLength = (buffer[0].toInt() and 0x0F) * 4
        val dnsPayloadOffset = ipHeaderLength + 8
        if (length < dnsPayloadOffset + 12) return

        val srcPort = readShort(buffer, ipHeaderLength)
        val destPort = readShort(buffer, ipHeaderLength + 2)
        if (destPort != 53) return

        val session = ClientSession(
            clientIp = buffer.copyOfRange(12, 16),
            clientPort = srcPort,
            serverIp = buffer.copyOfRange(16, 20),
            serverPort = destPort
        )
        val dnsPayload = buffer.copyOfRange(dnsPayloadOffset, length)
        val dnsTransactionId = readShort(dnsPayload, 0)
        val questionKey = dnsCache.extractQuestionKey(dnsPayload)
        if (questionKey != null) onQuery?.invoke(questionKey.substringBeforeLast('_'))

        // 1. Check Local Cache with instant 0ms response
        if (isLocalCacheEnabled && questionKey != null) {
            val cachedResponse = dnsCache.get(questionKey, dnsTransactionId)
            if (cachedResponse != null) {
                sendTunResponse(session, cachedResponse)
                onCacheHit?.invoke()
                return
            }
        }

        // 2. Encrypted DNS
        if (encryptedResolver != null) {
            blockingExecutor.execute {
                val response = encryptedResolver.invoke(dnsPayload)
                if (!isRunning.get()) return@execute
                if (response != null) {
                    encryptedFailures.set(0)
                    onEncryptedFailing?.invoke(false)
                } else if (encryptedFailures.incrementAndGet() >= ENCRYPTED_FAILURES) {
                    onEncryptedFailing?.invoke(true)
                }
                if (response != null) {
                    writeShort(response, 0, dnsTransactionId)
                    if (isLocalCacheEnabled && questionKey != null) {
                        dnsCache.put(questionKey, response)
                    }
                    sendTunResponse(session, response)
                } else if (allowPlainFallback) {
                    try {
                        forwardUdp(dnsPayload, dnsTransactionId, questionKey, session, socket)
                    } catch (ignored: RejectedExecutionException) {
                        // stop() was called
                    }
                } else {
                    sendTunResponse(session, serverFailure(dnsPayload))
                }
            }
            return
        }

        // 3. Direct UDP query
        forwardUdp(dnsPayload, dnsTransactionId, questionKey, session, socket)
    }

    private fun forwardUdp(
        dnsPayload: ByteArray,
        clientId: Int,
        questionKey: String?,
        session: ClientSession,
        socket: DatagramSocket
    ) {
        if (upstreams.isEmpty() || pendingQueries.size >= MAX_PENDING) return

        val first = if (nowMs() < preferredUntil) preferredServer else 0
        val order = listOf(first) + upstreams.indices.filter { it != first }

        var query: PendingQuery
        do {
            val upstreamId = random.nextInt(0x10000)
            val payload = dnsPayload.copyOf().also { writeShort(it, 0, upstreamId) }
            query = PendingQuery(session, clientId, upstreamId, payload, questionKey, order)
        } while (pendingQueries.putIfAbsent(query.upstreamId, query) != null)

        sendToNextServer(query, socket)
    }

    /** Sends [query] to the next untried server, and schedules the one after it. */
    private fun sendToNextServer(query: PendingQuery, socket: DatagramSocket) {
        while (query.tried < query.order.size) {
            val server = upstreams[query.order[query.tried]]
            query.tried++
            try {
                socket.send(DatagramPacket(query.payload, query.payload.size, server))
                break
            } catch (e: Exception) {
                Log.w(TAG, "Failed to send DNS query to $server, trying next server", e)
            }
        }

        // After the last server, keep the query a little longer for late replies.
        val isLast = query.tried >= query.order.size
        timer.schedule({
            if (pendingQueries[query.upstreamId] === query) {
                if (isLast) pendingQueries.remove(query.upstreamId, query)
                else sendToNextServer(query, socket)
            }
        }, if (isLast) failoverMs * 3 else failoverMs, TimeUnit.MILLISECONDS)
    }

    private fun nowMs() = System.nanoTime() / 1_000_000

    private fun readShort(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun writeShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value shr 8).toByte()
        data[offset + 1] = value.toByte()
    }

    private fun sendTunResponse(session: ClientSession, dnsPayload: ByteArray) {
        val ipHeaderLength = 20
        val udpHeaderLength = 8
        val totalLength = ipHeaderLength + udpHeaderLength + dnsPayload.size
        val packet = ByteBuffer.allocate(totalLength)

        // 1. IPv4 Header
        packet.put(0x45.toByte())
        packet.put(0x00.toByte())
        packet.putShort(totalLength.toShort())
        packet.putShort(0.toShort())
        packet.putShort(0x4000.toShort()) // DF flag
        packet.put(64.toByte()) // TTL
        packet.put(UDP_PROTOCOL.toByte())
        packet.putShort(0.toShort()) // checksum placeholder
        packet.put(session.serverIp) // source IP (virtual DNS IP)
        packet.put(session.clientIp) // destination IP (client)

        val ipChecksum = computeIpChecksum(packet.array(), 0, ipHeaderLength)
        packet.putShort(10, ipChecksum.toShort())

        // 2. UDP Header
        val udpStart = ipHeaderLength
        packet.putShort(udpStart, session.serverPort.toShort())
        packet.putShort(udpStart + 2, session.clientPort.toShort())
        packet.putShort(udpStart + 4, (udpHeaderLength + dnsPayload.size).toShort())
        packet.putShort(udpStart + 6, 0.toShort()) // UDP checksum 0 is valid in IPv4

        // 3. DNS Payload
        packet.position(udpStart + udpHeaderLength)
        packet.put(dnsPayload)

        try {
            tun.write(packet.array())
        } catch (e: Exception) {
            if (isRunning.get()) {
                Log.e(TAG, "Error writing DNS response to TUN", e)
            }
        }
    }

    /** The query itself, turned into a SERVFAIL response. */
    private fun serverFailure(query: ByteArray): ByteArray = query.copyOf().also {
        it[2] = (it[2].toInt() or 0x80).toByte()
        it[3] = 0x82.toByte() // recursion available, SERVFAIL
    }

    /** RST for a TCP segment that a client sent into the tunnel; null if none is due. */
    private fun buildTcpReset(segment: ByteArray, length: Int): ByteArray? {
        val ipHeader = (segment[0].toInt() and 0x0F) * 4
        if (length < ipHeader + 20) return null
        val flags = segment[ipHeader + 13].toInt()
        if (flags and 0x04 != 0) return null // never answer a RST

        val input = ByteBuffer.wrap(segment)
        val dataOffset = ((segment[ipHeader + 12].toInt() shr 4) and 0x0F) * 4
        val synOrFin = (if (flags and 0x02 != 0) 1 else 0) + (if (flags and 0x01 != 0) 1 else 0)
        val consumed = length - ipHeader - dataOffset + synOrFin
        val hasAck = flags and 0x10 != 0

        val reset = ByteBuffer.allocate(40)
            .put(0x45).put(0).putShort(40).putShort(0).putShort(0x4000)
            .put(64).put(TCP_PROTOCOL.toByte()).putShort(0)
            .put(segment, 16, 4).put(segment, 12, 4)
            .put(segment, ipHeader + 2, 2).put(segment, ipHeader, 2)
            .putInt(if (hasAck) input.getInt(ipHeader + 8) else 0)
            .putInt(if (hasAck) 0 else input.getInt(ipHeader + 4) + consumed)
            .put(0x50).put(if (hasAck) 0x04 else 0x14).putShort(0)
            .putShort(0).putShort(0)
        val bytes = reset.array()
        writeShort(bytes, 10, computeIpChecksum(bytes, 0, 20))

        val pseudo = ByteBuffer.allocate(32)
            .put(bytes, 12, 8).put(0).put(TCP_PROTOCOL.toByte()).putShort(20)
            .put(bytes, 20, 20).array()
        writeShort(bytes, 36, computeIpChecksum(pseudo, 0, pseudo.size))
        return bytes
    }

    private fun computeIpChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        var i = offset
        while (i < offset + length) {
            val high = data[i].toInt() and 0xFF
            val low = if (i + 1 < offset + length) data[i + 1].toInt() and 0xFF else 0
            sum += (high shl 8) or low
            i += 2
        }
        while ((sum shr 16) > 0) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        return (sum.inv()) and 0xFFFF
    }
}
