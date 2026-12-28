package com.afrouzi.dnsmaster

import com.afrouzi.dnsmaster.data.DefaultDnsServers
import com.afrouzi.dnsmaster.model.DnsCategory
import com.afrouzi.dnsmaster.store.StoreFeatures
import org.junit.Assert.*
import org.junit.Test

class MyketBuildTest {
    @Test
    fun followsTheRulesOfMyket() {
        assertEquals("com.afrouzi.dnsmaster", BuildConfig.APPLICATION_ID)
        val iranian = setOf("shecan", "403online", "electro", "begzar", "radar_game")
        assertTrue(DefaultDnsServers.list.none { it.id in iranian })
        assertFalse(DnsCategory.ANTI_SANCTION in DefaultDnsServers.categories)
        assertTrue(DefaultDnsServers.testDomains(true).none { "shecan" in it.first })
        assertTrue(StoreFeatures.links.all { "myket.ir" in it.url })
    }
}
