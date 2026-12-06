package org.ear.watches.session.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** IPv4 address of this device on a Wi-Fi network, with its subnet. */
data class WifiLan(
    val network: Network?,
    val address: Inet4Address,
    val prefixLength: Int
) {
    /** True if [host] (a numeric IPv4 address) is on the same subnet, i.e. directly reachable. */
    fun isSameSubnet(host: String): Boolean {
        val other = parseIpv4(host) ?: return false
        return sameSubnet(address.address, other, prefixLength)
    }

    companion object {
        internal fun parseIpv4(host: String): ByteArray? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            val bytes = parts.map { it.toIntOrNull()?.takeIf { v -> v in 0..255 } ?: return null }
            return ByteArray(4) { bytes[it].toByte() }
        }

        internal fun sameSubnet(a: ByteArray, b: ByteArray, prefixLength: Int): Boolean {
            if (a.size != b.size) return false
            var remaining = prefixLength.coerceIn(0, a.size * 8)
            for (i in a.indices) {
                if (remaining <= 0) return true
                val bits = minOf(8, remaining)
                val mask = (0xFF shl (8 - bits)) and 0xFF
                if ((a[i].toInt() and mask) != (b[i].toInt() and mask)) return false
                remaining -= bits
            }
            return true
        }

        internal fun fromLinkProperties(network: Network?, properties: LinkProperties): WifiLan? =
            properties.linkAddresses
                .firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
                ?.let { WifiLan(network, it.address as Inet4Address, it.prefixLength) }
    }
}

/**
 * Watches the Wi-Fi connection. Only used while shared watches are enabled and a session is
 * hosted or joined; creating it registers nothing.
 */
class WifiLanMonitor(context: Context) {

    private val connectivityManager = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** Current Wi-Fi LAN, or null while there is no Wi-Fi with an IPv4 address. */
    val wifiLan: Flow<WifiLan?> = callbackFlow {
        val networks = linkedMapOf<Network, WifiLan>()
        fun publish() = trySend(networks.values.lastOrNull())

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val lan = WifiLan.fromLinkProperties(network, linkProperties)
                if (lan != null) networks[network] = lan else networks.remove(network)
                publish()
            }

            override fun onLost(network: Network) {
                networks.remove(network)
                publish()
            }
        }
        // No NET_CAPABILITY_INTERNET: a track-side router or venue Wi-Fi without internet is fine.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        publish()
        connectivityManager.registerNetworkCallback(request, callback)
        awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    /** Current Wi-Fi LAN, waiting briefly for the first callback. */
    suspend fun current(timeout: Duration = 1.seconds): WifiLan? =
        withTimeoutOrNull(timeout) { wifiLan.first { it != null } }

    companion object {
        /** True if [address] is a usable IPv4 address of a LAN host. */
        fun isLanAddress(address: InetAddress): Boolean =
            address is Inet4Address && !address.isLoopbackAddress && !address.isAnyLocalAddress
    }
}
