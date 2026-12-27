package com.afrouzi.dnsmaster

import com.afrouzi.dnsmaster.data.DefaultDnsServers
import com.afrouzi.dnsmaster.data.servicetest.*
import com.afrouzi.dnsmaster.data.servicetest.EndpointStatus.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import kotlin.concurrent.thread

class ServiceTesterTest {

    private val dns = DefaultDnsServers.list.first().copy(id = "local", primaryIp = "127.0.0.1", secondaryIp = "")
    private val web = MockWebServer()
    private var dnsSocket: DatagramSocket? = null

    @After
    fun tearDown() {
        dnsSocket?.close()
        web.shutdown()
    }

    /** Answers every query with [ip], or NXDOMAIN if null. */
    private fun startDns(ip: InetAddress?): Int {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).also { dnsSocket = it }
        thread(isDaemon = true) {
            val buffer = ByteArray(512)
            while (!socket.isClosed) try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val query = packet.data.copyOf(packet.length)
                val response = ByteBuffer.allocate(query.size + 16).put(query)
                if (ip != null) response.putShort(0xC00C.toShort()).putShort(1).putShort(1).putInt(60).putShort(4).put(ip.address)
                val bytes = response.array().copyOf(response.position())
                bytes[2] = 0x81.toByte()
                bytes[3] = if (ip == null) 0x83.toByte() else 0x80.toByte()
                bytes[7] = if (ip == null) 0 else 1
                socket.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
            } catch (ignored: java.io.IOException) {}
        }
        return socket.localPort
    }

    private fun run(tester: ServiceTester, vararg endpoints: CheckEndpoint) = runBlocking {
        tester.test(CheckService("s", "s", "s", endpoints.toList()), listOf(dns)).toList().single().endpoints
    }

    @Test
    fun looksAtTheRealAnswerOfTheServer() {
        // Loopback addresses count as "filtered", so use this machine's own address
        val address = NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        assumeTrue(address != null)

        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("good.test").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(certificate)
            .addTrustedCertificate(certificate.certificate).build()
        web.useHttps(tls.sslSocketFactory(), false)
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/blocked" -> MockResponse().setResponseCode(403)
                "/moved" -> MockResponse().setResponseCode(302).setHeader("Location", "https://x.test/not-available")
                else -> MockResponse().setResponseCode(401)
            }
        }
        web.start(address!!, 0)
        val tester = ServiceTester(startDns(address), tls.sslSocketFactory())

        val results = run(
            tester,
            CheckEndpoint("good.test", "/", web.port),
            CheckEndpoint("good.test", "/blocked", web.port),
            CheckEndpoint("good.test", "/moved", web.port),
            CheckEndpoint("impostor.test", "/", web.port),
            CheckEndpoint("good.test", port = web.port, tls = false),
            CheckEndpoint("good.test", port = 1, tls = false)
        )
        assertEquals(listOf(OK, FORBIDDEN, FORBIDDEN, TLS_FAILED, OK, UNREACHABLE), results.map { it.status })
        assertEquals(401, results[0].httpCode)
        assertNotNull(results[0].connectMs)
    }

    @Test
    fun tellsDnsProblemsApart() {
        val endpoint = CheckEndpoint("any.test")
        assertEquals(NO_ADDRESS, run(ServiceTester(startDns(null)), endpoint).single().status)
        dnsSocket!!.close()
        assertEquals(FILTERED, run(ServiceTester(startDns(InetAddress.getByName("10.10.34.36"))), endpoint).single().status)
        val port = dnsSocket!!.localPort
        dnsSocket!!.close()
        assertEquals(DNS_SILENT, run(ServiceTester(port), endpoint).single().status)
    }

    private fun result(id: String, ms: Long, vararg statuses: EndpointStatus) = DnsServiceResult(
        dns.copy(id = id),
        statuses.mapIndexed { i, s -> EndpointResult(CheckEndpoint("h$i"), s, connectMs = ms) }
    )

    private fun service(count: Int, recorded: String? = null) =
        CheckService("s", "s", "s", List(count) { CheckEndpoint("h$it") }, recorded)

    @Test
    fun rankingPrefersWorkingThenFaster() {
        val ranked = ServiceTester.rank(service(2), listOf(
            result("silent", 0, DNS_SILENT, DNS_SILENT),
            result("blocked", 1, FORBIDDEN, FORBIDDEN),
            result("partial", 5, OK, FORBIDDEN),
            result("slow", 90, OK, OK),
            result("fast", 30, OK, OK)
        ))
        assertEquals(listOf("fast", "slow", "partial", "blocked", "silent"), ranked.map { it.result.dns.id })
        assertEquals(ServiceVerdict.BLOCKED, ranked[3].verdict)
    }

    @Test
    fun hostsThatExistNowhereAreIgnored() {
        val results = listOf(result("a", 1, OK, NO_ADDRESS), result("b", 1, FORBIDDEN, NO_ADDRESS))
        assertEquals(ServiceVerdict.WORKS, ServiceTester.rank(service(2), results).first().verdict)

        // Unreachable everywhere matters for a known service, but not for a recorded host
        val unreachable = listOf(result("a", 1, OK, UNREACHABLE))
        assertEquals(ServiceVerdict.PARTIAL, ServiceTester.rank(service(2), unreachable).single().verdict)
        assertEquals(ServiceVerdict.WORKS, ServiceTester.rank(service(2, "pkg"), unreachable).single().verdict)
    }

    @Test
    fun recordingKeepsOnlyUsefulHosts() {
        var recording = HostRecording("pkg", "Game")
        for (host in listOf("ads.doubleclick.net", "login.game.com", "cdn.game.com", "login.game.com", "localhost")) {
            recording = recording.plus(host)
        }
        assertEquals(listOf("login.game.com", "cdn.game.com"), recording.toService()!!.endpoints.map { it.host })
        assertNull(HostRecording("pkg", "Game").plus("app-measurement.com").toService())
    }
}
