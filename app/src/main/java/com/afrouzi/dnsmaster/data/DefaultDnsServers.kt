package com.afrouzi.dnsmaster.data

import com.afrouzi.dnsmaster.model.DnsCategory
import com.afrouzi.dnsmaster.model.DnsItem
import com.afrouzi.dnsmaster.store.StoreFeatures

object DefaultDnsServers {
    /** Entries that were merged into another one in 1.3.0. */
    private val mergedIds = mapOf(
        "radar" to "radar_game",
        "electro_game" to "electro",
        "cloudflare_gaming" to "cloudflare",
        "google_gaming" to "google",
        "level3_gaming" to "level3"
    )

    fun currentId(id: String): String = mergedIds[id] ?: id

    val list: List<DnsItem> by lazy {
        (all + StoreFeatures.extraServers)
            .filter { StoreFeatures.IRANIAN_SERVERS || !it.isIn(DnsCategory.ANTI_SANCTION) }
            .map { if (StoreFeatures.DOH) it else it.copy(dohUrl = null) }
    }

    private fun DnsItem.isIn(wanted: DnsCategory) = category == wanted.name || wanted.name in extraCategories

    /** Categories worth offering as a filter: those that can contain a server in this build. */
    val categories: List<DnsCategory> by lazy {
        DnsCategory.values().filter { category ->
            category == DnsCategory.ALL || category == DnsCategory.CUSTOM || list.any { it.isIn(category) }
        }
    }

    /** Domains offered as examples for a lookup, with their labels. */
    fun testDomains(isPersian: Boolean): List<Pair<String, String>> = listOfNotNull(
        "google.com" to "Google",
        "docker.com" to when {
            !StoreFeatures.IRANIAN_SERVERS -> "Docker"
            isPersian -> "تحریم‌شکن (Docker)"
            else -> "Anti-Sanction"
        },
        ("shecan.ir" to "Shecan").takeIf { StoreFeatures.IRANIAN_SERVERS },
        "wikipedia.org" to "Wikipedia",
        "cloudflare.com" to "Cloudflare",
        "github.com" to "GitHub"
    )

    private val all: List<DnsItem> = listOf(
        // Fast & General (سرورهای عمومی و پرسرعت جهانی)
        DnsItem(
            id = "cloudflare",
            name = "Cloudflare (1.1.1.1)",
            primaryIp = "1.1.1.1",
            secondaryIp = "1.0.0.1",
            category = DnsCategory.FAST.name,
            descriptionEn = "Ultra-fast global DNS by Cloudflare with strict privacy.",
            descriptionFa = "سریع‌ترین دی‌ان‌اس عمومی جهان متعلق به کلودفلر با حفظ حریم خصوصی.",
            isFavorite = true,
            dohUrl = "https://cloudflare-dns.com/dns-query",
            primaryIpv6 = "2606:4700:4700::1111",
            secondaryIpv6 = "2606:4700:4700::1001"
        ),
        DnsItem(
            id = "google",
            name = "Google Public DNS",
            primaryIp = "8.8.8.8",
            secondaryIp = "8.8.4.4",
            category = DnsCategory.FAST.name,
            descriptionEn = "Reliable, resilient, and widely distributed global DNS by Google.",
            descriptionFa = "دی‌ان‌اس پایدار و قدرتمند گوگل با پوشش سرورهای جهانی.",
            isFavorite = true,
            dohUrl = "https://dns.google/dns-query",
            primaryIpv6 = "2001:4860:4860::8888",
            secondaryIpv6 = "2001:4860:4860::8844"
        ),
        DnsItem(
            id = "quad9",
            name = "Quad9 Security",
            primaryIp = "9.9.9.9",
            secondaryIp = "149.112.112.112",
            category = DnsCategory.FAST.name,
            descriptionEn = "Blocks malicious domains, botnets, and phishing automatically.",
            descriptionFa = "مسدودکننده بدافزارها، فیشینگ و سایت‌های مخرب توسط بنیاد Quad9.",
            isFavorite = false,
            dohUrl = "https://dns.quad9.net/dns-query",
            primaryIpv6 = "2620:fe::fe",
            secondaryIpv6 = "2620:fe::9"
        ),
        DnsItem(
            id = "opendns",
            name = "OpenDNS (Cisco)",
            primaryIp = "208.67.222.222",
            secondaryIp = "208.67.220.220",
            category = DnsCategory.FAST.name,
            descriptionEn = "High performance with built-in security features from Cisco.",
            descriptionFa = "دی‌ان‌اس بسیار باکیفیت و ایمن متعلق به شرکت معتبر سیسکو.",
            isFavorite = false,
            dohUrl = "https://doh.opendns.com/dns-query",
            primaryIpv6 = "2620:119:35::35",
            secondaryIpv6 = "2620:119:53::53"
        ),
        DnsItem(
            id = "yandex_dns",
            name = "Yandex DNS",
            primaryIp = "77.88.8.8",
            secondaryIp = "77.88.8.1",
            category = DnsCategory.FAST.name,
            descriptionEn = "Fast, reliable public DNS servers provided by Yandex.",
            descriptionFa = "سرورهای عمومی و پرسرعت یاندکس با پایداری بالا.",
            isFavorite = false
        ),
        DnsItem(
            id = "comodo_secure",
            name = "Comodo Secure DNS",
            primaryIp = "8.26.56.26",
            secondaryIp = "8.20.247.20",
            category = DnsCategory.FAST.name,
            descriptionEn = "Enterprise cloud-based DNS with domain filtering and malicious URL protection.",
            descriptionFa = "سرور امن و ابری کومودو با فیلترینگ دامنه‌های فیشینگ و مخرب.",
            isFavorite = false
        ),
        DnsItem(
            id = "verisign",
            name = "VeriSign Public DNS",
            primaryIp = "64.6.64.6",
            secondaryIp = "64.6.65.6",
            category = DnsCategory.FAST.name,
            descriptionEn = "Privacy-respecting DNS by VeriSign, the root registry operator for .com.",
            descriptionFa = "دی‌ان‌اس امن شرکت وری‌ساین (اپراتور اصلی ثبت دامنه‌های دات‌کام).",
            isFavorite = false
        ),
        DnsItem(
            id = "gcore",
            name = "G-Core DNS",
            primaryIp = "95.85.95.85",
            secondaryIp = "2.56.220.2",
            category = DnsCategory.FAST.name,
            descriptionEn = "Anycast infrastructure DNS with low global latency.",
            descriptionFa = "زیرساخت ابری Anycast با تأخیر بسیار پایین در خاورمیانه و جهان.",
            isFavorite = false
        ),
        DnsItem(
            id = "safedns",
            name = "SafeDNS",
            primaryIp = "195.46.39.39",
            secondaryIp = "195.46.39.40",
            category = DnsCategory.FAST.name,
            descriptionEn = "AI-powered web filtering and secure threat prevention DNS.",
            descriptionFa = "دی‌ان‌اس هوشمند با پایش تهدیدات امنیتی و تروجان‌ها.",
            isFavorite = false
        ),
        DnsItem(
            id = "level3",
            name = "Level3 (Lumen)",
            primaryIp = "209.244.0.3",
            secondaryIp = "209.244.0.4",
            category = DnsCategory.FAST.name,
            descriptionEn = "Enterprise backbone tier-1 provider DNS.",
            descriptionFa = "دی‌ان‌اس مستقیم از ستون فقرات شبکه جهانی اینترنت (Tier-1).",
            isFavorite = false
        ),

        // Anti-Sanction & Developer (تحریم‌شکن‌های اختصاصی ایرانی)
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

        // Gaming (پینگ پایین مخصوص بازی و گیمینگ آنلاین)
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
        ),

        // Privacy & Ad-Blocking (ضد تبلیغات و ردیابی)
        DnsItem(
            id = "adguard_default",
            name = "AdGuard DNS (AdBlock)",
            primaryIp = "94.140.14.14",
            secondaryIp = "94.140.15.15",
            category = DnsCategory.PRIVACY.name,
            descriptionEn = "Blocks banners, popups, video ads, trackers, and telemetry.",
            descriptionFa = "مسدودسازی تبلیغات مزاحم وبسایت‌ها، بنرها و سیستم‌های ردیابی آنلاین.",
            isFavorite = true,
            dohUrl = "https://dns.adguard-dns.com/dns-query",
            primaryIpv6 = "2a10:50c0::ad1:ff",
            secondaryIpv6 = "2a10:50c0::ad2:ff"
        ),
        DnsItem(
            id = "nextdns",
            name = "NextDNS",
            primaryIp = "45.90.28.0",
            secondaryIp = "45.90.30.0",
            category = DnsCategory.PRIVACY.name,
            descriptionEn = "Modern security and privacy DNS with customizable firewall capabilities.",
            descriptionFa = "سرویس پیشرفته محافظت از حریم خصوصی با فایروال ضدجاسوسی.",
            isFavorite = false
        ),
        DnsItem(
            id = "alternate_dns",
            name = "Alternate DNS",
            primaryIp = "76.76.19.19",
            secondaryIp = "76.223.122.150",
            category = DnsCategory.PRIVACY.name,
            descriptionEn = "Blocks annoying ads before they reach your browser or apps.",
            descriptionFa = "مسدودکننده تبلیغات قبل از بارگذاری در برنامه‌ها و مرورگر.",
            isFavorite = false
        ),

        // Family & Safe Search (حفاظت خانواده و فیلتر محتوا)
        DnsItem(
            id = "cleanbrowsing_family",
            name = "CleanBrowsing Family",
            primaryIp = "185.228.168.168",
            secondaryIp = "185.228.169.168",
            category = DnsCategory.FAMILY.name,
            descriptionEn = "Blocks adult content, enables Google SafeSearch, and protects children.",
            descriptionFa = "فیلتر محتوای نامناسب، فعال‌سازی جستجوی امن و مراقبت از کودکان.",
            isFavorite = true
        ),
        DnsItem(
            id = "adguard_family",
            name = "AdGuard Family",
            primaryIp = "94.140.14.15",
            secondaryIp = "94.140.15.16",
            category = DnsCategory.FAMILY.name,
            descriptionEn = "Ad-blocking combined with strict family-safe filters.",
            descriptionFa = "مسدودسازی تبلیغات به همراه حفاظت و فیلترینگ ایمن برای کل خانواده.",
            isFavorite = false
        ),
        DnsItem(
            id = "opendns_family",
            name = "OpenDNS FamilyShield",
            primaryIp = "208.67.222.123",
            secondaryIp = "208.67.220.123",
            category = DnsCategory.FAMILY.name,
            descriptionEn = "Pre-configured adult domain blocking from Cisco OpenDNS.",
            descriptionFa = "حفاظت خودکار از خانواده و مسدودسازی پیش‌فرض سایت‌های مخرب توسط سیسکو.",
            isFavorite = false
        ),
        DnsItem(
            id = "yandex_family",
            name = "Yandex Family DNS",
            primaryIp = "77.88.8.7",
            secondaryIp = "77.88.8.3",
            category = DnsCategory.FAMILY.name,
            descriptionEn = "Filters adult websites and enforces safe search for families.",
            descriptionFa = "فیلتر محتوای غیراخلاقی و اعمال جستجوی پاک برای اعضای خانواده.",
            isFavorite = false
        ),
        DnsItem(
            id = "cloudflare_family",
            name = "Cloudflare 1.1.1.3 (Family)",
            primaryIp = "1.1.1.3",
            secondaryIp = "1.0.0.3",
            category = DnsCategory.FAMILY.name,
            descriptionEn = "Automated malware and adult content blocking with high Cloudflare speed.",
            descriptionFa = "مسدودسازی خودکار بدافزارها و محتوای بزرگسالان با سرعت بالای کلودفلر.",
            dohUrl = "https://family.cloudflare-dns.com/dns-query",
            isFavorite = false
        )
    )
}
