package com.afrouzi.dnsmaster.store

import com.afrouzi.dnsmaster.model.DnsCategory
import com.afrouzi.dnsmaster.model.DnsItem

/** Resolvers of Iranian companies. Not compiled into the Myket build, which may not list them. */
object IranianServers {
    val testDomain = "shecan.ir" to "Shecan"

    val list: List<DnsItem> = listOf(
        DnsItem(
            id = "shecan",
            name = "شکن (Shecan)",
            primaryIp = "178.22.122.100",
            secondaryIp = "185.51.200.2",
            category = DnsCategory.ANTI_SANCTION.name,
            descriptionEn = "Bypasses international technological sanctions on developer services.",
            descriptionFa = "محبوب‌ترین سامانه تحریم‌شکن ایرانی برای دسترسی به سایت‌های تحریم‌شده.",
            isFavorite = true
        ),
        DnsItem(
            id = "403online",
            name = "۴۰۳ آنلاین (403.online)",
            primaryIp = "10.202.10.202",
            secondaryIp = "10.202.10.102",
            category = DnsCategory.ANTI_SANCTION.name,
            descriptionEn = "Specialized anti-sanction service for developers, designers, and webmasters.",
            descriptionFa = "سرویس رفع تحریم‌های اعمال‌شده علیه برنامه‌نویسان، طراحان و مدیران سایت.",
            isFavorite = true
        ),
        DnsItem(
            id = "electro",
            name = "الکترو (Electro)",
            primaryIp = "78.157.42.101",
            secondaryIp = "78.157.42.100",
            category = DnsCategory.ANTI_SANCTION.name,
            extraCategories = setOf(DnsCategory.GAMING.name),
            descriptionEn = "Iranian anti-sanction DNS for games, downloads and online services.",
            descriptionFa = "دی‌ان‌اس پرسرعت الکترو برای رفع تحریم‌ها، دانلود و دسترسی به سرویس‌ها.",
            isFavorite = true
        ),
        DnsItem(
            id = "begzar",
            name = "بگذر (Begzar)",
            primaryIp = "185.55.226.26",
            secondaryIp = "185.55.225.25",
            category = DnsCategory.ANTI_SANCTION.name,
            descriptionEn = "Popular anti-sanction DNS for accessing developer platforms and tools.",
            descriptionFa = "سامانه بگذر برای عبور از سدهای تحریمی ابزارها و پلتفرم‌های کاربردی.",
            isFavorite = false
        ),
        DnsItem(
            id = "radar_game",
            name = "Radar Game (رادار گیم)",
            primaryIp = "10.202.10.10",
            secondaryIp = "10.202.10.11",
            category = DnsCategory.GAMING.name,
            extraCategories = setOf(DnsCategory.ANTI_SANCTION.name),
            descriptionEn = "Iranian anti-sanction DNS focused on online games.",
            descriptionFa = "دی‌ان‌اس ایرانی رفع تحریم با تمرکز بر بازی‌های آنلاین.",
            isFavorite = true
        )
    )
}
