package com.afrouzi.dnsmaster.data.servicetest

/** Hosts that one app looked up while its DNS queries were being recorded. Kept on the device only. */
data class HostRecording(
    val packageName: String,
    val appName: String,
    val queriesByHost: Map<String, Int> = emptyMap()
) {
    fun plus(host: String) = if (host.isEmpty() || (host !in queriesByHost && queriesByHost.size >= 300)) this
    else copy(queriesByHost = queriesByHost + (host to (queriesByHost[host] ?: 0) + 1))

    /** The hosts most likely to matter for the app, or null if nothing useful was recorded. */
    fun toService(): CheckService? {
        val hosts = queriesByHost.entries
            .filter { (host, _) -> '.' in host && !host.endsWith(".arpa") && NOISE.none { host == it || host.endsWith(".$it") } }
            .sortedByDescending { it.value }
            .take(MAX_HOSTS)
            .map { CheckEndpoint(it.key) }
        if (hosts.isEmpty()) return null
        return CheckService("recorded_$packageName", appName, appName, hosts, packageName)
    }

    private companion object {
        const val MAX_HOSTS = 12

        /** Ads and analytics: the app works without them. */
        val NOISE = listOf(
            "google-analytics.com", "googleadservices.com", "googlesyndication.com", "doubleclick.net",
            "app-measurement.com", "crashlytics.com", "firebaselogging-pa.googleapis.com",
            "firebase-settings.crashlytics.com", "app-analytics-services.com", "appsflyer.com", "appsflyersdk.com",
            "adjust.com", "adjust.world", "graph.facebook.com", "applovin.com", "unityads.unity3d.com",
            "vungle.com", "inmobi.com", "mopub.com", "branch.io", "bugly.qq.com", "sentry.io"
        )
    }
}
