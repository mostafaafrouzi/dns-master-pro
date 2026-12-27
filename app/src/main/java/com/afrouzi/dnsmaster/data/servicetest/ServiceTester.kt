package com.afrouzi.dnsmaster.data.servicetest

import com.afrouzi.dnsmaster.core.network.DnsLookupEngine
import com.afrouzi.dnsmaster.model.DnsItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class EndpointStatus {
    OK,
    /** The service refuses this connection's country (HTTP 403/451 or an "unavailable" page). */
    FORBIDDEN,
    /** The DNS answered with the address of the national filtering page or a dead address. */
    FILTERED,
    /** The DNS answered that the name does not exist or has no address. */
    NO_ADDRESS,
    /** The DNS did not answer at all. */
    DNS_SILENT,
    UNREACHABLE,
    TLS_FAILED,
    SERVER_ERROR
}

data class EndpointResult(
    val endpoint: CheckEndpoint,
    val status: EndpointStatus,
    val ip: String? = null,
    val httpCode: Int? = null,
    val connectMs: Long? = null
)

data class DnsServiceResult(val dns: DnsItem, val endpoints: List<EndpointResult>)

enum class ServiceVerdict { WORKS, PARTIAL, BLOCKED, FAILED, DNS_DOWN }

data class RankedDns(
    val result: DnsServiceResult,
    val verdict: ServiceVerdict,
    val okCount: Int,
    val totalCount: Int,
    val connectMs: Long?
)

/**
 * Tests whether a service really works with each DNS server: resolves its hosts with that server,
 * then connects to the returned addresses exactly like an app would (TCP, TLS with certificate
 * check, HTTP request) and looks at the answer.
 */
class ServiceTester(
    private val dnsPort: Int = 53,
    private val sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
) {

    private data class ProbeKey(val endpoint: CheckEndpoint, val ip: String)
    private val probes = ConcurrentHashMap<ProbeKey, CompletableDeferred<EndpointResult>>()

    // Few at a time, so that the tests do not slow each other down
    private val dnsSlots = Semaphore(8)
    private val connectionSlots = Semaphore(4)

    /** Emits a result for each server as soon as it is complete. */
    fun test(service: CheckService, servers: List<DnsItem>): Flow<DnsServiceResult> = channelFlow {
        for (server in servers) {
            launch { send(DnsServiceResult(server, testWith(service, server))) }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun testWith(service: CheckService, dns: DnsItem): List<EndpointResult> = coroutineScope {
        service.endpoints.map { endpoint -> async { testEndpoint(endpoint, dns) } }.awaitAll()
    }

    private suspend fun testEndpoint(endpoint: CheckEndpoint, dns: DnsItem): EndpointResult {
        val lookup = dnsSlots.withPermit {
            val servers = listOf(dns.primaryIp, dns.secondaryIp).filter { it.isNotBlank() }
            var last = DnsLookupEngine.resolve(endpoint.host, servers.first(), 2000, dnsPort)
            if (last.rCode in NO_ANSWER) {
                last = DnsLookupEngine.resolve(endpoint.host, servers.last(), 2500, dnsPort)
            }
            last
        }
        if (lookup.rCode in NO_ANSWER) return EndpointResult(endpoint, EndpointStatus.DNS_SILENT)
        val ip = lookup.resolvedIps.firstOrNull() ?: return EndpointResult(endpoint, EndpointStatus.NO_ADDRESS)
        if (isBlockAddress(ip)) return EndpointResult(endpoint, EndpointStatus.FILTERED, ip)

        // Many servers return the same address: connect to it only once
        val mine = CompletableDeferred<EndpointResult>()
        val existing = probes.putIfAbsent(ProbeKey(endpoint, ip), mine)
        if (existing != null) return existing.await()
        try {
            var result = connectionSlots.withPermit { probe(endpoint, ip) }
            if (result.status == EndpointStatus.UNREACHABLE || result.status == EndpointStatus.TLS_FAILED) {
                result = connectionSlots.withPermit { probe(endpoint, ip) }
            }
            mine.complete(result)
            return result
        } catch (e: Throwable) {
            mine.completeExceptionally(e)
            throw e
        }
    }

    private fun probe(endpoint: CheckEndpoint, ip: String): EndpointResult {
        val connectMs = connectTime(ip, endpoint.port)
            ?: return EndpointResult(endpoint, EndpointStatus.UNREACHABLE, ip)
        if (!endpoint.tls) return EndpointResult(endpoint, EndpointStatus.OK, ip, connectMs = connectMs)

        return try {
            val (code, location) = request(endpoint, ip)
            EndpointResult(endpoint, classify(code, location), ip, code, connectMs)
        } catch (e: SSLException) {
            EndpointResult(endpoint, EndpointStatus.TLS_FAILED, ip, connectMs = connectMs)
        } catch (e: IOException) {
            EndpointResult(endpoint, EndpointStatus.UNREACHABLE, ip, connectMs = connectMs)
        }
    }

    private fun request(endpoint: CheckEndpoint, ip: String): Pair<Int, String?> {
        val plain = Socket()
        plain.use {
            plain.connect(InetSocketAddress(InetAddress.getByName(ip), endpoint.port), CONNECT_TIMEOUT_MS)
            plain.soTimeout = READ_TIMEOUT_MS
            val tls = sslSocketFactory.createSocket(plain, endpoint.host, endpoint.port, true) as SSLSocket
            tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            tls.startHandshake()
            tls.outputStream.write(
                ("GET ${endpoint.path} HTTP/1.1\r\nHost: ${endpoint.host}\r\n" +
                    "User-Agent: Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36\r\n" +
                    "Accept: */*\r\nConnection: close\r\n\r\n").toByteArray()
            )
            val reader = tls.inputStream.bufferedReader(Charsets.ISO_8859_1)
            val code = reader.readLine()?.split(' ')?.getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Not an HTTP response")
            var location: String? = null
            for (i in 0 until 100) {
                val line = reader.readLine()
                if (line.isNullOrEmpty()) break
                if (line.startsWith("location:", ignoreCase = true)) location = line.substringAfter(':').trim()
            }
            return code to location
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 3000
        private const val READ_TIMEOUT_MS = 5000
        private val NO_ANSWER = setOf("TIMEOUT", "ERROR")
        private val BLOCK_PAGE = Regex("unavailable|unsupported|not-?available|restricted|embargo|sanction", RegexOption.IGNORE_CASE)

        private fun isBlockAddress(ip: String) =
            ip.startsWith("10.10.34.") || ip.startsWith("127.") || ip.startsWith("0.")

        internal fun classify(code: Int, location: String?): EndpointStatus = when {
            code == 403 || code == 451 -> EndpointStatus.FORBIDDEN
            code in 300..399 && location != null && BLOCK_PAGE.containsMatchIn(location) -> EndpointStatus.FORBIDDEN
            code >= 500 -> EndpointStatus.SERVER_ERROR
            // 401 or 404 still mean that the service talks to us
            else -> EndpointStatus.OK
        }

        /** Median of three TCP handshakes in milliseconds, or null if the address is unreachable. */
        fun connectTime(ip: String, port: Int, attempts: Int = 3): Long? {
            val times = mutableListOf<Long>()
            for (i in 0 until attempts) {
                try {
                    Socket().use {
                        val start = System.nanoTime()
                        it.connect(InetSocketAddress(ip, port), CONNECT_TIMEOUT_MS)
                        times += (System.nanoTime() - start) / 1_000_000
                    }
                } catch (e: IOException) {
                    if (times.isEmpty() && i == 1) return null
                }
            }
            return times.sorted().getOrNull(times.size / 2)
        }

        /** Orders servers from most to least suitable for [service]. */
        fun rank(service: CheckService, results: List<DnsServiceResult>): List<RankedDns> {
            // A host that no server can resolve was renamed or retired. A recorded host may also
            // simply not accept HTTPS, which says nothing about the DNS.
            val pointless = service.endpoints.filter { endpoint ->
                val statuses = results.map { r -> r.endpoints.first { it.endpoint == endpoint }.status }
                    .filter { it != EndpointStatus.DNS_SILENT }
                statuses.isNotEmpty() && statuses.all {
                    it == EndpointStatus.NO_ADDRESS || service.isRecorded &&
                        (it == EndpointStatus.UNREACHABLE || it == EndpointStatus.TLS_FAILED)
                }
            }.toSet()

            return results.map { result ->
                val relevant = result.endpoints.filter { it.endpoint !in pointless }
                val ok = relevant.filter { it.status == EndpointStatus.OK }
                val verdict = when {
                    result.endpoints.all { it.status == EndpointStatus.DNS_SILENT } -> ServiceVerdict.DNS_DOWN
                    relevant.isEmpty() -> ServiceVerdict.FAILED
                    ok.size == relevant.size -> ServiceVerdict.WORKS
                    ok.isNotEmpty() -> ServiceVerdict.PARTIAL
                    relevant.any { it.status == EndpointStatus.FORBIDDEN } -> ServiceVerdict.BLOCKED
                    else -> ServiceVerdict.FAILED
                }
                val times = ok.mapNotNull { it.connectMs }.sorted()
                RankedDns(result, verdict, ok.size, relevant.size, times.getOrNull(times.size / 2))
            }.sortedWith(
                compareBy<RankedDns> { it.verdict }
                    .thenByDescending { it.okCount }
                    .thenBy { it.connectMs ?: Long.MAX_VALUE }
            )
        }
    }
}
