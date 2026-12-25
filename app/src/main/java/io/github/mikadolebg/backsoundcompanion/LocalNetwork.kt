package io.github.mikadolebg.backsoundcompanion

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL

/**
 * Follows the Wi-Fi or wired network, where the consoles are: not always the one the device
 * reaches the Internet through (mobile data, a VPN). [onChange] runs on the main thread, with
 * null when there is none.
 */
class LocalNetwork(context: Context, private val onChange: (Place?) -> Unit) {
    /** A network, and the device's address on it. */
    data class Place(val network: Network, val address: Inet4Address, val prefixLength: Int) : ConsoleSearch.Wire {
        val subnet get() = Subnet(address, prefixLength)

        override fun datagrams() = DatagramSocket().apply {
            // Android 5.0 has no such call: the search then goes where the device's own traffic does.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) try {
                network.bindSocket(this)
            } catch (e: IOException) {
                close()
                throw e
            }
        }

        override fun connection(url: URL) = network.openConnection(url) as HttpURLConnection
    }

    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val main = Handler(Looper.getMainLooper())
    private var following = false
    private var place: Place? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        // From 8 on, the addresses always follow by themselves.
        override fun onAvailable(network: Network) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return
            manager.getLinkProperties(network)?.let { onLinkPropertiesChanged(network, it) }
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            val link = properties.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return
            onMain { change(Place(network, link.address as Inet4Address, link.prefixLength)) }
        }

        override fun onLost(network: Network) = onMain { if (place?.network == network) change(null) }

        private fun onMain(change: () -> Unit) {
            main.post { if (following) change() }
        }
    }

    fun start() {
        // Without the Internet too: a home network may have none.
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        following = true
        manager.registerNetworkCallback(request, callback)
        // The callback says nothing of a network that is not there.
        if (!present()) onChange(null)
    }

    @Suppress("DEPRECATION") // its replacement is a callback, silent without a network
    private fun present() = manager.allNetworks.mapNotNull(manager::getNetworkCapabilities).any {
        it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun stop() {
        following = false
        manager.unregisterNetworkCallback(callback)
        place = null
    }

    /** Has the whole app's connections go through [network]; through the device's own choice when null. */
    fun bindProcess(network: Network?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) manager.bindProcessToNetwork(network)
        else @Suppress("DEPRECATION") ConnectivityManager.setProcessDefaultNetwork(network)
    }

    private fun change(to: Place?) {
        if (to == place) return
        place = to
        onChange(to)
    }
}
