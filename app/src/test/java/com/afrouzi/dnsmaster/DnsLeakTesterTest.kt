package com.afrouzi.dnsmaster

import com.afrouzi.dnsmaster.core.network.DnsLeakStatus
import com.afrouzi.dnsmaster.core.network.DnsLeakTester
import com.afrouzi.dnsmaster.data.DefaultDnsServers
import com.afrouzi.dnsmaster.model.DnsItem
import org.junit.Assert.assertEquals
import org.junit.Test

class DnsLeakTesterTest {

    private fun status(
        dns: DnsItem? = DefaultDnsServers.list.first(),
        privateDns: String? = null,
        intercepted: Boolean = false,
        doh: Boolean = false,
        resolverIp: String? = "162.158.1.1"
    ) = DnsLeakTester.evaluate(dns, privateDns, intercepted, doh, resolverIp, 10L).status

    @Test
    fun reportsEachSituation() {
        assertEquals(DnsLeakStatus.NO_LEAK_FOUND, status())
        assertEquals(DnsLeakStatus.NOT_CONNECTED, status(dns = null))
        assertEquals(DnsLeakStatus.LEAK, status(privateDns = "dns.example.com"))
        assertEquals(DnsLeakStatus.LEAK, status(intercepted = true))
        assertEquals(DnsLeakStatus.INCONCLUSIVE, status(resolverIp = null))
    }

    @Test
    fun interceptionOfPort53DoesNotAffectDoh() {
        assertEquals(DnsLeakStatus.NO_LEAK_FOUND, status(intercepted = true, doh = true))
    }
}
