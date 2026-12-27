package com.afrouzi.dnsmaster.core.network

/** This build has no encrypted DNS. */
object DohResolver {
    @Suppress("UNUSED_PARAMETER")
    fun resolve(dohUrl: String, bootstrapServers: List<String>, dnsQueryBytes: ByteArray): ByteArray? = null
}
