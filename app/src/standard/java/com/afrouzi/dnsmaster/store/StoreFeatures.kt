package com.afrouzi.dnsmaster.store

import com.afrouzi.dnsmaster.R
import com.afrouzi.dnsmaster.model.DnsCategory
import com.afrouzi.dnsmaster.model.DnsItem
import com.afrouzi.dnsmaster.model.ExternalLink

/** What the build for GitHub contains. The source sets of the stores have their own versions. */
object StoreFeatures {
    const val DOH = true

    val iranianServers: List<DnsItem> = IranianServers.list
    val iranianTestDomain: Pair<String, String>? = IranianServers.testDomain

    val extraServers: List<DnsItem> = listOf(
        DnsItem(
            id = "controld",
            name = "Control D",
            primaryIp = "76.76.2.0",
            secondaryIp = "76.76.10.0",
            category = DnsCategory.FAST.name,
            descriptionEn = "Fast, unfiltered DNS without telemetry or logging.",
            descriptionFa = "سرویس مدرن و پرسرعت بدون ذخیره گزارش و لاگ کاربر.",
            dohUrl = "https://freedns.controld.com/p0",
            isFavorite = false
        ),
        DnsItem(
            id = "dnswatch",
            name = "DNS.WATCH",
            primaryIp = "84.200.69.80",
            secondaryIp = "84.200.70.40",
            category = DnsCategory.FAST.name,
            descriptionEn = "Neutral and privacy-friendly DNS hosted in Germany.",
            descriptionFa = "دی‌ان‌اس بی‌طرف و حامی حریم شخصی در آلمان.",
            isFavorite = false
        ),
        DnsItem(
            id = "opennic",
            name = "OpenNIC Project",
            primaryIp = "23.94.60.240",
            secondaryIp = "128.52.130.209",
            category = DnsCategory.FAST.name,
            descriptionEn = "Open, community-governed alternative DNS.",
            descriptionFa = "پروژه متن‌باز و جامعه‌محور OpenNIC.",
            isFavorite = false
        )
    )

    val links: List<ExternalLink> = listOf(
        ExternalLink(R.drawable.ic_github, "گیت‌هاب (GitHub)", "GitHub Profile",
            "github.com/mostafaafrouzi", "https://github.com/mostafaafrouzi"),
        ExternalLink(R.drawable.ic_cafebazaar, "برنامه‌های دیگر در بازار", "Other apps on CafeBazaar",
            "cafebazaar.ir/developer/057657612999", "https://cafebazaar.ir/developer/057657612999"),
        ExternalLink(R.drawable.ic_myket, "برنامه‌های دیگر من در مایکت", "Other apps on Myket",
            "myket.ir/developer/dev-102174", "https://myket.ir/developer/dev-102174")
    )
}
