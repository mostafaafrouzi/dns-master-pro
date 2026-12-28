package com.afrouzi.dnsmaster.service

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import com.afrouzi.dnsmaster.core.utils.NetworkUtils
import com.afrouzi.dnsmaster.data.DefaultDnsServers
import com.afrouzi.dnsmaster.data.repository.DnsRepository
import com.afrouzi.dnsmaster.model.DnsItem
import com.afrouzi.dnsmaster.model.VpnConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import com.afrouzi.dnsmaster.core.network.DohResolver
import com.afrouzi.dnsmaster.data.servicetest.HostRecording
import com.afrouzi.dnsmaster.store.StoreFeatures
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetAddress
import java.net.InetSocketAddress

class DnsVpnService : VpnService() {

    companion object {
        const val TAG = "DnsVpnService"
        const val ACTION_START = "com.afrouzi.dnsmaster.ACTION_START"
        const val ACTION_STOP = "com.afrouzi.dnsmaster.ACTION_STOP"
        const val ACTION_UPDATE = "com.afrouzi.dnsmaster.ACTION_UPDATE"
        /** Connects only one app, and records which hosts it looks up. */
        const val ACTION_START_RECORDING = "com.afrouzi.dnsmaster.ACTION_START_RECORDING"
        const val EXTRA_PACKAGE = "com.afrouzi.dnsmaster.EXTRA_PACKAGE"
        const val EXTRA_APP_NAME = "com.afrouzi.dnsmaster.EXTRA_APP_NAME"
        const val EXTRA_DNS_ID = "com.afrouzi.dnsmaster.EXTRA_DNS_ID"

        // RFC 5737 Test-Net address that will not collide with any local LAN/Wi-Fi router
        const val TUN_INTERFACE_IP = "192.0.2.1"
        const val TUN_PREFIX_LENGTH = 24
        // Virtual DNS IP: inside the TUN /24 subnet so it is automatically routed
        // through tun0 without needing explicit /32 host routes for external IPs.
        const val VIRTUAL_DNS_IP = "192.0.2.53"
    }

    private var packetForwarder: DnsPacketForwarder? = null
    private var forwarderThread: Thread? = null
    private var autoDisconnectJob: kotlinx.coroutines.Job? = null
    private val serviceScope = CoroutineScope(Dispatchers.IO)
    private lateinit var repository: DnsRepository

    /** Serializes connect/disconnect so that quick toggling cannot interleave them. */
    private val stateMutex = Mutex()
    @Volatile private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        repository = DnsRepository.getInstance(this)
        NotificationHelper.createNotificationChannel(this)
        watchSettings()
    }

    /** Applies setting changes to the running connection. */
    @OptIn(FlowPreview::class)
    private fun watchSettings() {
        serviceScope.launch {
            combine(
                repository.dohEnabledFlow,
                repository.dohPlainFallbackFlow,
                repository.localCacheEnabledFlow,
                repository.splitTunnelModeFlow,
                repository.splitTunnelPackagesFlow
            ) { settings -> settings.toList() }
                .distinctUntilChanged()
                .drop(1)
                .debounce(700)
                .collect {
                    stateMutex.withLock {
                        val current = DnsRepository.connectedDns.value
                        if (DnsRepository.connectionState.value == VpnConnectionState.CONNECTED && current != null) {
                            startVpn(current.id, DnsRepository.hostRecording.value)
                        }
                    }
                }
        }
        serviceScope.launch {
            repository.autoDisconnectMinutesFlow.distinctUntilChanged().drop(1).collect { minutes ->
                stateMutex.withLock {
                    if (DnsRepository.connectionState.value == VpnConnectionState.CONNECTED) {
                        startAutoDisconnect(minutes)
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch { stateMutex.withLock { stopVpn(startId) } }
            }
            ACTION_UPDATE -> {
                val dnsId = intent.getStringExtra(EXTRA_DNS_ID)
                serviceScope.launch {
                    stateMutex.withLock {
                        if (DnsRepository.connectionState.value == VpnConnectionState.CONNECTED) {
                            startVpn(dnsId, DnsRepository.hostRecording.value)
                        } else {
                            stopSelf(startId)
                        }
                    }
                }
            }
            // ACTION_START, but also a null intent (restarted by the system after being killed)
            // and VpnService.SERVICE_INTERFACE (always-on VPN): connect to the selected server.
            else -> {
                val dnsId = intent?.getStringExtra(EXTRA_DNS_ID)
                // Must happen promptly after startForegroundService(), so before any async work
                val isPersian = DnsRepository.currentLanguage.value == "fa"
                showForeground(
                    NotificationHelper.buildVpnNotification(this, null, isPersian, isConnected = false)
                )
                val recording = intent?.takeIf { it.action == ACTION_START_RECORDING }
                    ?.getStringExtra(EXTRA_PACKAGE)
                    ?.let { HostRecording(it, intent.getStringExtra(EXTRA_APP_NAME) ?: it) }
                serviceScope.launch { stateMutex.withLock { startVpn(dnsId, recording) } }
            }
        }
        return START_STICKY
    }

    private fun showForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationHelper.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                )
            } else {
                startForeground(NotificationHelper.NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not enter foreground state", e)
        }
    }

    /** Must be called with [stateMutex] held. */
    private suspend fun startVpn(specificDnsId: String?, recording: HostRecording? = null) {
        try {
            val previousDnsId = DnsRepository.connectedDns.value?.id
            val previousStartTime = DnsRepository.connectedStartTime.value
            DnsRepository.connectionState.value = VpnConnectionState.CONNECTING

            val customList = repository.customDnsListFlow.first()
            val dnsId = specificDnsId ?: repository.selectedDnsIdFlow.first()
            val dnsItem = repository.getDnsById(dnsId, customList) ?: DefaultDnsServers.list.first()

            val dohRequested = StoreFeatures.DOH && repository.dohEnabledFlow.first()
            val dohUrl = dnsItem.dohUrl?.takeIf { dohRequested && it.isNotBlank() }
            val dohPlainFallback = repository.dohPlainFallbackFlow.first()
            val localCacheEnabled = repository.localCacheEnabledFlow.first()
            val splitMode = repository.splitTunnelModeFlow.first()
            val splitPackages = repository.splitTunnelPackagesFlow.first()
            val autoDisconnectMinutes = repository.autoDisconnectMinutesFlow.first()

            val isPersian = repository.languageFlow.first() == "fa"
            showForeground(
                NotificationHelper.buildVpnNotification(this, dnsItem, isPersian, isConnected = false)
            )

            cleanupForwarder()

            val builder = Builder()
                .setSession("DNS Master - ${dnsItem.name}")
                .setMtu(1500)
                .addAddress(TUN_INTERFACE_IP, 32)
                .addDnsServer(VIRTUAL_DNS_IP)
                .addRoute(VIRTUAL_DNS_IP, 32)
                // Without an IPv6 address, Android would block all IPv6 traffic of the apps
                .allowFamily(OsConstants.AF_INET6)

            // Apply Split Tunneling configurations
            if (recording != null) {
                // Throws if the app was uninstalled, which ends in the error handling below
                builder.addAllowedApplication(recording.packageName)
            } else when (splitMode) {
                com.afrouzi.dnsmaster.model.SplitTunnelMode.BYPASS_SELECTED -> {
                    try { builder.addDisallowedApplication(packageName) } catch (e: Exception) {}
                    for (pkg in splitPackages) {
                        if (pkg != packageName) {
                            try {
                                builder.addDisallowedApplication(pkg)
                            } catch (e: Exception) {
                                Log.w(TAG, "Could not disallow package $pkg", e)
                            }
                        }
                    }
                }
                com.afrouzi.dnsmaster.model.SplitTunnelMode.ONLY_SELECTED -> {
                    var allowedCount = 0
                    for (pkg in splitPackages) {
                        if (pkg != packageName) {
                            try {
                                builder.addAllowedApplication(pkg)
                                allowedCount++
                            } catch (e: Exception) {
                                Log.w(TAG, "Could not allow package $pkg", e)
                            }
                        }
                    }
                    // Android takes an empty allow-list as "all apps". Our own sockets are protected,
                    // so allowing only ourselves affects nothing.
                    if (allowedCount == 0) builder.addAllowedApplication(packageName)
                }
                com.afrouzi.dnsmaster.model.SplitTunnelMode.ALL_APPS -> {
                    try { builder.addDisallowedApplication(packageName) } catch (e: Exception) {}
                }
            }

            builder.allowBypass()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                builder.setUnderlyingNetworks(null)
            }

            val pfd = builder.establish()
            if (pfd == null) {
                Log.e(TAG, "Failed to establish VPN interface (null)")
                stopVpn(lastStartId)
                return
            }
            val tun = try {
                ParcelTunDevice(pfd)
            } catch (e: Exception) {
                pfd.close()
                throw e
            }

            val forwarder = DnsPacketForwarder(
                tun = tun,
                upstreams = upstreamsOf(dnsItem),
                protectSocket = { protect(it) },
                protectTcpSocket = { protect(it) },
                encryptedResolver = dohUrl?.let { url ->
                    val bootstrap = listOf(dnsItem.primaryIp, dnsItem.secondaryIp).filter { it.isNotBlank() }
                    ({ query: ByteArray -> DohResolver.resolve(url, bootstrap, query) })
                },
                allowPlainFallback = dohPlainFallback,
                onEncryptedFailing = { DnsRepository.isDohFailing.value = it },
                isLocalCacheEnabled = localCacheEnabled,
                onCacheHit = {
                    DnsRepository.cacheHitsCount.update { it + 1 }
                },
                onQuery = if (recording == null) null else { host ->
                    DnsRepository.hostRecording.update { it?.plus(host) }
                }
            )
            packetForwarder = forwarder

            DnsRepository.hostRecording.value = recording
            val thread = Thread(forwarder, "DnsForwarderThread")
            forwarderThread = thread
            thread.start()

            // Re-applying settings to the same server does not restart the clock
            val startTime = previousStartTime.takeIf { it > 0 && previousDnsId == dnsItem.id }
                ?: System.currentTimeMillis()
            DnsRepository.connectionState.value = VpnConnectionState.CONNECTED
            DnsRepository.connectedDns.value = dnsItem
            DnsRepository.connectedStartTime.value = startTime
            DnsRepository.isDohActive.value = dohUrl != null
            DnsRepository.isDohUnavailable.value = dohRequested && dohUrl == null

            startAutoDisconnect(autoDisconnectMinutes)

            // Update notification to Connected state with live Chronometer (v2rayNG style)
            try {
                val connectedNotification = NotificationHelper.buildVpnNotification(
                    context = this,
                    dnsItem = dnsItem,
                    isPersian = isPersian,
                    startTime = startTime,
                    isConnected = true
                )
                val notifManager = getSystemService(NotificationManager::class.java)
                notifManager?.notify(NotificationHelper.NOTIFICATION_ID, connectedNotification)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to update notification with chronometer", e)
            }

            DnsQuickTileService.updateTileState(this, true)
            Log.i(TAG, "DNS VPN started successfully with ${dnsItem.name} (${dnsItem.primaryIp}) [DoH: ${DnsRepository.isDohActive.value}]")
        } catch (e: Exception) {
            Log.e(TAG, "Error starting DNS VPN", e)
            stopVpn(lastStartId)
        }
    }

    private fun startAutoDisconnect(minutes: Int) {
        autoDisconnectJob?.cancel()
        DnsRepository.autoDisconnectRemainingSeconds.value = null
        if (minutes <= 0) return

        val end = SystemClock.elapsedRealtime() + minutes * 60_000L
        autoDisconnectJob = serviceScope.launch {
            while (true) {
                val remaining = (end - SystemClock.elapsedRealtime()) / 1000
                if (remaining <= 0) break
                DnsRepository.autoDisconnectRemainingSeconds.value = remaining
                kotlinx.coroutines.delay(1000)
            }
            Log.i(TAG, "Auto-disconnect timer expired. Shutting down VPN.")
            stateMutex.withLock { stopVpn(lastStartId) }
        }
    }

    /** Servers in order of preference. IPv6 ones come last and serve IPv6-only networks. */
    private fun upstreamsOf(dnsItem: DnsItem): List<InetSocketAddress> =
        listOf(dnsItem.primaryIp, dnsItem.secondaryIp, dnsItem.primaryIpv6, dnsItem.secondaryIpv6)
            .mapNotNull { it?.trim() }
            .filter { NetworkUtils.isValidIp(it) }
            .distinct()
            .map { InetSocketAddress(InetAddress.getByName(it), 53) }

    private fun cleanupForwarder() {
        try {
            autoDisconnectJob?.cancel()
            autoDisconnectJob = null
            DnsRepository.autoDisconnectRemainingSeconds.value = null
            DnsRepository.isDohActive.value = false
            DnsRepository.cacheHitsCount.value = 0L

            // The forwarder thread closes the VPN interface on its way out
            packetForwarder?.stop()
            DnsRepository.isDohFailing.value = false
            packetForwarder = null
            forwarderThread?.join(500)
            forwarderThread = null
        } catch (e: Exception) {
            Log.e(TAG, "Error during cleanup", e)
        }
    }

    /** Must be called with [stateMutex] held. */
    private fun stopVpn(startId: Int) {
        DnsRepository.connectionState.value = VpnConnectionState.DISCONNECTING
        cleanupForwarder()

        DnsRepository.connectionState.value = VpnConnectionState.DISCONNECTED
        DnsRepository.connectedDns.value = null
        DnsRepository.connectedStartTime.value = 0L
        DnsRepository.autoDisconnectRemainingSeconds.value = null
        DnsRepository.isDohUnavailable.value = false
        DnsRepository.hostRecording.value = null

        DnsQuickTileService.updateTileState(this, false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        try {
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager?.cancel(NotificationHelper.NOTIFICATION_ID)
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling notification", e)
        }
        // No-op if a newer start request is already queued
        stopSelf(startId)
    }

    override fun onRevoke() {
        // Not calling super: it would stop the service before the cleanup below has run
        serviceScope.launch { stateMutex.withLock { stopVpn(lastStartId) } }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        cleanupForwarder()
        DnsRepository.connectionState.value = VpnConnectionState.DISCONNECTED
        DnsRepository.connectedDns.value = null
        DnsRepository.connectedStartTime.value = 0L
        DnsRepository.hostRecording.value = null
        DnsQuickTileService.updateTileState(this, false)
        super.onDestroy()
    }
}
