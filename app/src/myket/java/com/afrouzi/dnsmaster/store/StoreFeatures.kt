package com.afrouzi.dnsmaster.store

import com.afrouzi.dnsmaster.R
import com.afrouzi.dnsmaster.model.DnsItem
import com.afrouzi.dnsmaster.model.ExternalLink

/**
 * What the Myket build contains. Myket does not allow links to other stores, and lists services of
 * other Iranian companies only with their written permission. Users can still add them by hand.
 */
object StoreFeatures {
    const val DOH = true

    val iranianServers: List<DnsItem> = emptyList()
    val iranianTestDomain: Pair<String, String>? = null

    val extraServers: List<DnsItem> = emptyList()

    val links: List<ExternalLink> = listOf(
        ExternalLink(R.drawable.ic_myket, "برنامه‌های دیگر من در مایکت", "Other apps on Myket",
            "myket.ir/developer/dev-102174", "https://myket.ir/developer/dev-102174")
    )
}
