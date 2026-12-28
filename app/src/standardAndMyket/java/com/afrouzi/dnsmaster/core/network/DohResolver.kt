package com.afrouzi.dnsmaster.core.network

import android.util.Log
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** DNS over HTTPS (RFC 8484). Connections are kept open and shared between queries. */
object DohResolver {

    private const val TAG = "DohResolver"
    private const val TIMEOUT_MS = 3500L
    private const val HOST_CACHE_MS = 10 * 60 * 1000L
    private val DNS_MESSAGE = "application/dns-message".toMediaType()

    private class CachedHost(val addresses: List<InetAddress>, val expiresAt: Long)
    private val hostCache = ConcurrentHashMap<String, CachedHost>()
    private val clients = ConcurrentHashMap<List<String>, OkHttpClient>()

    private val baseClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(2 * TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * Must be called off the main thread.
     * @param bootstrapServers plain DNS servers used only to find the address of [dohUrl]'s host
     * @return the raw response, or null on failure
     */
    fun resolve(dohUrl: String, bootstrapServers: List<String>, dnsQueryBytes: ByteArray): ByteArray? {
        return try {
            val client = clients.getOrPut(bootstrapServers) {
                baseClient.newBuilder().dns(BootstrapDns(bootstrapServers)).build()
            }
            val request = Request.Builder()
                .url(dohUrl)
                .header("Accept", "application/dns-message")
                .post(dnsQueryBytes.toRequestBody(DNS_MESSAGE))
                .build()
            client.newCall(request).execute().use { response ->
                val bytes = response.body?.bytes()
                if (response.isSuccessful && bytes != null && bytes.size >= 12) {
                    bytes
                } else {
                    Log.w(TAG, "DoH server answered HTTP ${response.code}, ${bytes?.size} bytes")
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "DoH resolution error for $dohUrl: ${e.message}")
            null
        }
    }

    /** Asks the DNS provider itself first, then the network's resolver. TLS authenticates either way. */
    private class BootstrapDns(private val servers: List<String>) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            hostCache[hostname]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.addresses }

            val fromProvider = servers.firstNotNullOfOrNull { server ->
                runBlocking { DnsLookupEngine.resolve(hostname, server, 1500) }
                    .resolvedIps.takeIf { it.isNotEmpty() }
            }?.map { InetAddress.getByName(it) }

            val addresses = fromProvider ?: Dns.SYSTEM.lookup(hostname)
            hostCache[hostname] = CachedHost(addresses, System.currentTimeMillis() + HOST_CACHE_MS)
            return addresses
        }
    }
}
