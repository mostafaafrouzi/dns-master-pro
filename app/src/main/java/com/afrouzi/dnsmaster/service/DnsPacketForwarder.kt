package com.afrouzi.dnsmaster.service

import android.util.Log
import com.afrouzi.dnsmaster.core.network.DohResolver
import com.afrouzi.dnsmaster.core.network.LocalDnsCache
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Forwards DNS queries read from [tun] to [upstreams], in order of preference.
 *
 * A query that a server does not answer within [failoverMs] is also sent to the next server.
 */
class DnsPacketForwarder(
    private val tun: TunDevice,
    private val upstreams: List<InetSocketAddress>,
    private val protectSocket: (DatagramSocket) -> Boolean,
    private val dohUrl: String? = null,
    private val isDohEnabled: Boolean = false,
    private val isLocalCacheEnabled: Boolean = true,
    private val failoverMs: Long = 1200,
    private val onCacheHit: (() -> Unit)? = null
) : Runnable {

    companion object {
        private const val TAG = "DnsPacketForwarder"
        private const val BUFFER_SIZE = 4096
        private const val UDP_PROTOCOL = 17
        private const val MAX_PENDING = 2048
        private const val PREFERENCE_MS = 30_000L
    }

    private val isRunning = AtomicBoolean(true)
    private val random = SecureRandom()

    /** In-flight queries by the random ID we use upstream (client IDs may collide). */
    private val pendingQueries = ConcurrentHashMap<Int, PendingQuery>()
    private val dnsCache = LocalDnsCache(500)
    private val dohExecutor = Executors.newFixedThreadPool(4)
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
        dohExecutor.shutdownNow()
        timer.shutdownNow()
    }

    override fun run() {
        Log.i(TAG, "DnsPacketForwarder started. Upstreams: $upstreams, DoH: $isDohEnabled ($dohUrl), Cache: $isLocalCacheEnabled")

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

        writeShort(response, 0, query.clientId)
        if (isLocalCacheEnabled && query.questionKey != null) {
            dnsCache.put(query.questionKey, response)
        }
        sendTunResponse(query.session, response)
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

        // 1. Check Local Cache with instant 0ms response
        if (isLocalCacheEnabled && questionKey != null) {
            val cachedResponse = dnsCache.get(questionKey, dnsTransactionId)
            if (cachedResponse != null) {
                sendTunResponse(session, cachedResponse)
                onCacheHit?.invoke()
                return
            }
        }

        // 2. DoH Mode (RFC 8484)
        if (isDohEnabled && !dohUrl.isNullOrBlank()) {
            dohExecutor.execute {
                val dohResponse = DohResolver.resolve(dohUrl, dnsPayload)
                if (dohResponse != null && dohResponse.size >= 12) {
                    writeShort(dohResponse, 0, dnsTransactionId)
                    if (isLocalCacheEnabled && questionKey != null) {
                        dnsCache.put(questionKey, dohResponse)
                    }
                    sendTunResponse(session, dohResponse)
                    return@execute
                }
                // Fallback to UDP if DoH fails
                try {
                    forwardUdp(dnsPayload, dnsTransactionId, questionKey, session, socket)
                } catch (ignored: RejectedExecutionException) {
                    // stop() was called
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
