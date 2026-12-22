package jp.ac.osakau.d3c.RadioSignalMeasurement.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.SendNetwork
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Follows the network selected for sending, from construction until [close].
 * For WIFI / CARRIER this also asks Android to keep that network up, which is
 * what makes carrier usable while Wi-Fi is connected.
 */
class SendRoute(context: Context, val selection: SendNetwork) : Closeable {

    /** The network currently serving [selection], with its addresses. */
    data class Link(val network: Network, val properties: LinkProperties?, val transport: String) {
        /** IPv4 address of this phone on the network, or null on IPv6-only links. */
        val ipv4: String?
            get() = addresses().firstOrNull { it is Inet4Address }?.hostAddress

        /** Address to show: IPv4 if there is one, otherwise IPv6. */
        val address: String?
            get() = ipv4 ?: addresses().firstOrNull()?.hostAddress

        private fun addresses(): List<InetAddress> =
            properties?.linkAddresses
                ?.map { it.address }
                ?.filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?: emptyList()
    }

    private val connManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _link = MutableStateFlow<Link?>(null)
    val link: StateFlow<Link?> = _link

    private val callback = object : ConnectivityManager.NetworkCallback() {
        // onAvailable is always followed by these two, which carry the data.
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val previous = _link.value?.takeIf { it.network == network }
            _link.value = Link(
                network,
                previous?.properties ?: connManager.getLinkProperties(network),
                transportName(networkCapabilities)
            )
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val previous = _link.value?.takeIf { it.network == network }
            _link.value = Link(
                network,
                linkProperties,
                previous?.transport
                    ?: connManager.getNetworkCapabilities(network)?.let { transportName(it) }
                    ?: ""
            )
        }

        override fun onLost(network: Network) {
            if (_link.value?.network == network) _link.value = null
        }
    }

    private var registered = false

    init {
        try {
            when (selection) {
                SendNetwork.AUTO -> connManager.registerDefaultNetworkCallback(callback)
                SendNetwork.WIFI -> request(NetworkCapabilities.TRANSPORT_WIFI)
                SendNetwork.CARRIER -> request(NetworkCapabilities.TRANSPORT_CELLULAR)
            }
            registered = true
        } catch (e: Exception) {
            Log.w(TAG, "cannot follow ${selection.name} network: ${e.message}")
        }
    }

    private fun request(transport: Int) {
        connManager.requestNetwork(
            NetworkRequest.Builder()
                .addTransportType(transport)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(),
            callback
        )
    }

    private fun transportName(c: NetworkCapabilities): String = when {
        c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> SendNetwork.WIFI.label
        c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> SendNetwork.CARRIER.label
        c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Other"
    }

    override fun close() {
        if (!registered) return
        registered = false
        try {
            connManager.unregisterNetworkCallback(callback)
        } catch (e: Exception) {
            Log.w(TAG, "unregister failed: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "SendRoute"
    }
}
