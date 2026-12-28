package android.net

/** A PC is taken to be on an unmetered, fast connection: there is no mobile data to spare. */
class Network

class NetworkCapabilities {
    val linkDownstreamBandwidthKbps = 100_000
    fun hasCapability(capability: Int) = true
    fun hasTransport(transport: Int) = transport == TRANSPORT_WIFI

    companion object {
        const val TRANSPORT_CELLULAR = 0
        const val TRANSPORT_WIFI = 1
        const val TRANSPORT_ETHERNET = 3
        const val NET_CAPABILITY_NOT_METERED = 11
        const val NET_CAPABILITY_INTERNET = 12
        const val NET_CAPABILITY_VALIDATED = 16
    }
}

class ConnectivityManager {
    /** A PC's connection does not come and go with the pocket it is in; nothing is reported. */
    abstract class NetworkCallback {
        open fun onAvailable(network: Network) = Unit
        open fun onLost(network: Network) = Unit
        open fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = Unit
    }

    fun registerDefaultNetworkCallback(callback: NetworkCallback) = Unit
    fun unregisterNetworkCallback(callback: NetworkCallback) = Unit
    val activeNetwork: Network? = Network()
    val isActiveNetworkMetered = false
    fun getNetworkCapabilities(network: Network?): NetworkCapabilities? = network?.let { NetworkCapabilities() }
}
