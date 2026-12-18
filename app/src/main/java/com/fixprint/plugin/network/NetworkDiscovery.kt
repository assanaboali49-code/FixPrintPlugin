package com.fixprint.plugin.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import com.fixprint.plugin.data.PrintProtocol
import com.fixprint.plugin.data.PrinterBrand
import com.fixprint.plugin.data.PrinterConfig
import java.util.UUID

class NetworkDiscovery(context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val activeListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val foundHosts = mutableSetOf<String>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun discover(
        durationMs: Long = 6000L,
        onFound: (PrinterConfig) -> Unit,
        onFinished: () -> Unit
    ) {
        stop()
        foundHosts.clear()

        val types = listOf("_ipp._tcp.", "_pdl-datastream._tcp.")
        for (serviceType in types) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onServiceLost(service: NsdServiceInfo) {}

                override fun onServiceFound(service: NsdServiceInfo) {
                    runCatching {
                        nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, code: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                val ip = info.host?.hostAddress ?: return
                                if (!foundHosts.add(ip)) return

                                val name = info.serviceName ?: "Printer $ip"
                                val isIpp = serviceType.startsWith("_ipp")
                                val config = PrinterConfig(
                                    id = "mdns_" + UUID.nameUUIDFromBytes(ip.toByteArray()).toString(),
                                    name = name,
                                    ip = ip,
                                    port = if (info.port > 0) info.port else if (isIpp) 631 else 9100,
                                    protocol = if (isIpp) PrintProtocol.IPP_631 else PrintProtocol.RAW_9100,
                                    brand = guessBrand(name)
                                )
                                mainHandler.post { onFound(config) }
                            }
                        })
                    }
                }
            }
            activeListeners.add(listener)
            runCatching {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            }
        }

        mainHandler.postDelayed({
            stop()
            onFinished()
        }, durationMs)
    }

    fun stop() {
        for (listener in activeListeners) {
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
        activeListeners.clear()
    }

    private fun guessBrand(name: String): PrinterBrand {
        val n = name.lowercase()
        return when {
            n.contains("xerox") || n.contains("altalink") || n.contains("versalink") || n.contains("workcentre") -> PrinterBrand.XEROX
            n.contains("ricoh") || n.contains("aficio") -> PrinterBrand.RICOH
            n.contains("kyocera") || n.contains("taskalfa") || n.contains("ecosys") -> PrinterBrand.KYOCERA
            n.contains("toshiba") || n.contains("e-studio") -> PrinterBrand.TOSHIBA
            n.contains("brother") -> PrinterBrand.BROTHER
            n.contains("lexmark") -> PrinterBrand.LEXMARK
            else -> PrinterBrand.GENERIC
        }
    }
}
