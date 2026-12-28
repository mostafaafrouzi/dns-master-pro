package com.afrouzi.dnsmaster.store

import com.afrouzi.dnsmaster.R
import com.afrouzi.dnsmaster.model.DnsItem
import com.afrouzi.dnsmaster.model.ExternalLink

/**
 * What the Cafe Bazaar build contains: no links to other places that distribute apps, no encrypted
 * DNS, and no resolvers whose selling point is unfiltered access.
 */
object StoreFeatures {
    const val DOH = false

    val iranianServers: List<DnsItem> = IranianServers.list
    val iranianTestDomain: Pair<String, String>? = IranianServers.testDomain

    val extraServers: List<DnsItem> = emptyList()

    val links: List<ExternalLink> = listOf(
        ExternalLink(R.drawable.ic_cafebazaar, "برنامه‌های دیگر در بازار", "Other apps on CafeBazaar",
            "cafebazaar.ir/developer/057657612999", "https://cafebazaar.ir/developer/057657612999")
    )
}
