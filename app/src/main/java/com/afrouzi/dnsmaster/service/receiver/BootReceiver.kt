package com.afrouzi.dnsmaster.service.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import androidx.core.content.ContextCompat
import com.afrouzi.dnsmaster.data.repository.DnsRepository
import com.afrouzi.dnsmaster.service.DnsVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val shouldAutoConnect = DnsRepository.getInstance(appContext).autoConnectBootFlow.first()
                // prepare() is non-null when the user has not granted (or has revoked) VPN consent
                if (shouldAutoConnect && VpnService.prepare(appContext) == null) {
                    val vpnIntent = Intent(appContext, DnsVpnService::class.java).apply {
                        action = DnsVpnService.ACTION_START
                    }
                    ContextCompat.startForegroundService(appContext, vpnIntent)
                }
            } catch (e: Exception) {
                Log.e("BootReceiver", "Auto-connect on boot failed", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
