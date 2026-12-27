package com.afrouzi.dnsmaster.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import com.afrouzi.dnsmaster.data.repository.DnsRepository
import com.afrouzi.dnsmaster.model.DnsItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

enum class DnsLeakStatus { NO_LEAK_FOUND, LEAK, NOT_CONNECTED, INCONCLUSIVE }

data class DnsLeakReport(
    val status: DnsLeakStatus,
    val testedDns: DnsItem?,
    /** Address from which the configured resolver queries authoritative servers. */
    val detectedResolverIp: String?,
    val responseTimeMs: Long,
    val summaryEn: String,
    val summaryFa: String
)

/** Looks for the ways in which queries can bypass the selected server, using observable facts only. */
object DnsLeakTester {

    /** Resolves to the address of the resolver that asks for it. */
    private const val WHOAMI_HOST = "whoami.akamai.net"

    /**
     * RFC 5737 documentation address where no server can exist. If a query sent there is answered,
     * something on the network path intercepts port 53.
     */
    private const val UNREACHABLE_SERVER = "198.51.100.53"

    suspend fun runLeakTest(context: Context, connectedDns: DnsItem?): DnsLeakReport =
        withContext(Dispatchers.IO) {
            if (connectedDns == null) {
                return@withContext evaluate(null, null, false, false, null, 0L)
            }
            val dohActive = DnsRepository.isDohActive.value

            val intercepted = async { isPort53Intercepted() }
            val lookup = if (dohActive) lookupOverHttps(connectedDns) else lookupOverUdp(connectedDns)

            evaluate(
                connectedDns = connectedDns,
                privateDnsHost = strictPrivateDnsHost(context),
                port53Intercepted = intercepted.await(),
                dohActive = dohActive,
                resolverIp = lookup?.resolvedIps?.firstOrNull(),
                responseTimeMs = lookup?.latencyMs ?: 0L
            )
        }

    /** Whether something on the network answers DNS queries on behalf of other servers. */
    suspend fun isPort53Intercepted(): Boolean {
        val probe = DnsLookupEngine.resolve("google.com", UNREACHABLE_SERVER, 2000)
        return probe.rCode != "TIMEOUT" && probe.rCode != "ERROR"
    }

    private suspend fun lookupOverUdp(dns: DnsItem): DnsLookupResult? {
        for (ip in listOf(dns.primaryIp, dns.secondaryIp).filter { it.isNotBlank() }) {
            val result = DnsLookupEngine.resolve(WHOAMI_HOST, ip, 3000)
            if (result.isSuccess) return result
        }
        return null
    }

    private fun lookupOverHttps(dns: DnsItem): DnsLookupResult? {
        val url = dns.dohUrl ?: return null
        val start = System.nanoTime()
        val bootstrap = listOf(dns.primaryIp, dns.secondaryIp).filter { it.isNotBlank() }
        val response = DohResolver.resolve(url, bootstrap, DnsLookupEngine.buildDnsQuery(WHOAMI_HOST, 0)) ?: return null
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        return DnsLookupEngine.parseDnsResponse(WHOAMI_HOST, url, 0, response, elapsedMs)
    }

    /** Host of Android's "Private DNS" setting, which takes precedence over the DNS of a VPN. */
    private fun strictPrivateDnsHost(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return cm.getLinkProperties(cm.activeNetwork)?.privateDnsServerName
    }

    internal fun evaluate(
        connectedDns: DnsItem?,
        privateDnsHost: String?,
        port53Intercepted: Boolean,
        dohActive: Boolean,
        resolverIp: String?,
        responseTimeMs: Long
    ): DnsLeakReport {
        fun report(status: DnsLeakStatus, en: String, fa: String) =
            DnsLeakReport(status, connectedDns, resolverIp, responseTimeMs, en, fa)

        val name = connectedDns?.name
        return when {
            connectedDns == null -> report(
                DnsLeakStatus.NOT_CONNECTED,
                "DNS Master is off, so your network's default DNS is in use. Connect first, then run the test.",
                "دی‌ان‌اس مستر خاموش است و DNS پیش‌فرض شبکه استفاده می‌شود. ابتدا متصل شوید و بعد تست را اجرا کنید."
            )
            privateDnsHost != null -> report(
                DnsLeakStatus.LEAK,
                "Android's Private DNS is set to $privateDnsHost, so queries go there instead of $name. " +
                    "Turn Private DNS off in the network settings.",
                "تنظیم Private DNS اندروید روی $privateDnsHost است و درخواست‌ها به‌جای $name به آنجا می‌روند. " +
                    "آن را از تنظیمات شبکه خاموش کنید."
            )
            port53Intercepted && !dohActive -> report(
                DnsLeakStatus.LEAK,
                "Your network intercepts DNS traffic (port 53), so answers may not come from $name. " +
                    "Use a server with DoH and turn DoH on.",
                "شبکه شما ترافیک DNS (پورت ۵۳) را رهگیری می‌کند و پاسخ‌ها ممکن است از $name نباشند. " +
                    "از سروری با پشتیبانی DoH استفاده کنید و DoH را روشن کنید."
            )
            resolverIp == null -> report(
                DnsLeakStatus.INCONCLUSIVE,
                "$name did not answer the test query. Check your connection or try another server.",
                "$name به درخواست تست پاسخ نداد. اتصال اینترنت را بررسی کنید یا سرور دیگری را امتحان کنید."
            )
            else -> report(
                DnsLeakStatus.NO_LEAK_FOUND,
                "$name answered, and no Private DNS override or port 53 interception was found. " +
                    "Apps excluded by split tunneling are not covered.",
                "$name پاسخ داد و تداخل Private DNS یا رهگیری پورت ۵۳ دیده نشد. " +
                    "برنامه‌هایی که در تفکیک ترافیک استثنا شده‌اند شامل این نتیجه نیستند."
            )
        }
    }
}
