package com.afrouzi.dnsmaster.data.servicetest

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class Region(val nameFa: String, val nameEn: String, val host: String)

data class RegionPingResult(val region: Region, val medianMs: Long?, val jitterMs: Long?, val lossPercent: Int)

/**
 * Latency of this connection to the regions where games commonly host their servers, measured
 * against AWS data centres. It depends on the internet provider, not on the DNS server.
 */
object RegionPing {

    val regions = listOf(
        Region("بحرین", "Bahrain", "dynamodb.me-south-1.amazonaws.com"),
        Region("امارات", "UAE", "dynamodb.me-central-1.amazonaws.com"),
        Region("آلمان (فرانکفورت)", "Germany (Frankfurt)", "dynamodb.eu-central-1.amazonaws.com"),
        Region("هند (بمبئی)", "India (Mumbai)", "dynamodb.ap-south-1.amazonaws.com"),
        Region("سنگاپور", "Singapore", "dynamodb.ap-southeast-1.amazonaws.com")
    )

    suspend fun measure(region: Region, attempts: Int = 10): RegionPingResult = withContext(Dispatchers.IO) {
        val times = mutableListOf<Long>()
        val address = try { InetAddress.getByName(region.host) } catch (e: IOException) { null }
        if (address != null) {
            for (i in 0 until attempts) {
                try {
                    Socket().use {
                        val start = System.nanoTime()
                        it.connect(InetSocketAddress(address, 443), 1500)
                        times += (System.nanoTime() - start) / 1_000_000
                    }
                } catch (ignored: IOException) {}
                if (i == 2 && times.isEmpty()) break
                delay(100)
            }
        }
        if (times.isEmpty()) return@withContext RegionPingResult(region, null, null, 100)
        val jitter = times.zipWithNext { a, b -> kotlin.math.abs(a - b) }.takeIf { it.isNotEmpty() }?.average()?.toLong()
        RegionPingResult(region, times.sorted()[times.size / 2], jitter, (attempts - times.size) * 100 / attempts)
    }
}
