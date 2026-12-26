package com.afrouzi.dnsmaster

import com.afrouzi.dnsmaster.data.DefaultDnsServers
import org.junit.Assert.*
import org.junit.Test

class BazaarBuildTest {
    @Test
    fun hasItsOwnPackageAndNoEncryptedDns() {
        assertEquals("com.afrouzi.dnsmaster.cafebazaar", BuildConfig.APPLICATION_ID)
        assertTrue(DefaultDnsServers.list.none { it.dohUrl != null })
    }
}
