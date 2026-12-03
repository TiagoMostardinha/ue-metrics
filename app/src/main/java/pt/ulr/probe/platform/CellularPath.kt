package pt.ulr.probe.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import pt.ulr.probe.core.path.pickCellIpv4
import pt.ulr.probe.core.run.MobileCounters

/**
 * Keeps the cellular data network up and knows its IPv4 address, so every iperf3 test can be
 * bound to it with `-B`. Also reports whether Wi-Fi is up (runs are refused if it is) and the
 * mobile byte counters used to prove each test's traffic went over the cellular link.
 *
 * iperf3 runs as a separate process and does not inherit Android's per-app network binding,
 * so Wi-Fi off + `-B <cell IP>` + the byte check are what keep tests on 5G.
 */
class CellularPath(context: Context) : MobileCounters {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    @Volatile var network: Network? = null
        private set

    @Volatile var cellIp: String? = null
        private set

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            network = n
            cm.getLinkProperties(n)?.let { update(n, it) }
        }

        override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) = update(n, lp)

        override fun onLost(n: Network) {
            if (n == network) {
                network = null
                cellIp = null
            }
        }
    }

    private fun update(n: Network, lp: LinkProperties) {
        if (n != network) return
        cellIp = pickCellIpv4(lp.linkAddresses.mapNotNull { it.address.hostAddress })
    }

    fun start() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        cm.requestNetwork(request, callback)
    }

    fun stop() {
        runCatching { cm.unregisterNetworkCallback(callback) }
        network = null
        cellIp = null
    }

    /** Any Wi-Fi network is connected (even if not the default). */
    @Suppress("DEPRECATION") // allNetworks is the simplest complete snapshot; there is no replacement call.
    fun wifiConnected(): Boolean = cm.allNetworks.any {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    /** The default network is Wi-Fi, so unbound traffic would leave the 5G path. */
    fun wifiIsDefault(): Boolean =
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    override fun txBytes(): Long? = TrafficStats.getMobileTxBytes().takeIf { it >= 0 }

    override fun rxBytes(): Long? = TrafficStats.getMobileRxBytes().takeIf { it >= 0 }
}
