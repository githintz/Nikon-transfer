package com.githin.nikontransfer.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import com.githin.nikontransfer.ptpip.transport.SocketProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class WifiSecurity { WPA2, WPA3, OPEN }

class WifiJoinException(message: String) : Exception(message)

/**
 * A held connection to the camera's Wi-Fi. The network stays up only while the request
 * callback is registered, so keep this open for as long as you talk to the camera and
 * [close] it afterwards.
 */
class CameraNetworkLease internal constructor(
    val network: Network,
    private val onClose: () -> Unit,
) : AutoCloseable {
    @Volatile var lost = false
        internal set

    /** Sockets from here are bound to the camera network, never to mobile data. */
    val socketProvider: SocketProvider = NetworkSocketProvider(network)

    override fun close() = onClose()
}

/** Creates sockets bound to one specific [Network] and resolves names through it. */
class NetworkSocketProvider(private val network: Network) : SocketProvider {
    override fun createSocket(): Socket = network.socketFactory.createSocket()
    override fun resolve(host: String): InetAddress = network.getByName(host)
}

/** Facts about a Wi-Fi network, shown in the log and used to find the camera's IP. */
data class NetworkDetails(
    val interfaceName: String?,
    val addresses: List<String>,
    val gateway: String?,
    val dhcpServer: String?,
    val hasInternet: Boolean,
    val validated: Boolean,
) {
    /** Best guess for the camera's address: in AP mode the camera is the DHCP server/gateway. */
    val cameraAddressGuess: String? get() = dhcpServer ?: gateway

    override fun toString() =
        "iface=$interfaceName addrs=$addresses gateway=$gateway dhcp=$dhcpServer internet=$hasInternet validated=$validated"
}

class CameraNetworkManager(context: Context) {
    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(ConnectivityManager::class.java)
    private val wifi = appContext.getSystemService(WifiManager::class.java)

    /**
     * Asks Android to join the camera's access point with [WifiNetworkSpecifier]. Android shows
     * its own "connect to device" dialog the first time. The returned network has no internet,
     * which is fine: we bind our sockets to it explicitly.
     */
    suspend fun joinCameraAccessPoint(
        ssid: String,
        password: String,
        security: WifiSecurity,
        timeoutMs: Int = 60_000,
        log: (String) -> Unit,
    ): CameraNetworkLease = suspendCancellableCoroutine { cont ->
        val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
            when (security) {
                WifiSecurity.WPA2 -> setWpa2Passphrase(password)
                WifiSecurity.WPA3 -> setWpa3Passphrase(password)
                WifiSecurity.OPEN -> Unit
            }
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        var lease: CameraNetworkLease? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                log("Wi-Fi: network available ($network)")
                if (lease == null) {
                    val l = CameraNetworkLease(network) { unregister(this) }
                    lease = l
                    if (cont.isActive) cont.resume(l)
                }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                log("Wi-Fi: capabilities internet=${caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)} " +
                    "validated=${caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)}")
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                log("Wi-Fi: link ${describe(lp, null)}")
            }

            override fun onUnavailable() {
                log("Wi-Fi: request unavailable (declined, wrong password, camera not found, or timed out)")
                if (cont.isActive) {
                    cont.resumeWithException(
                        WifiJoinException(
                            "Could not join \"$ssid\". Check the camera's Wi-Fi is on, the SSID/password/security, " +
                                "and that you tapped Connect in Android's dialog.",
                        ),
                    )
                }
                unregister(this)
            }

            override fun onLost(network: Network) {
                log("Wi-Fi: network LOST ($network)")
                lease?.lost = true
            }
        }
        log("Wi-Fi: requesting network ssid=\"$ssid\" security=$security (timeout ${timeoutMs / 1000}s)")
        cm.requestNetwork(request, callback, timeoutMs)
        cont.invokeOnCancellation { unregister(callback) }
    }

    private fun unregister(cb: ConnectivityManager.NetworkCallback) {
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    /** For when the phone is already joined to the camera's Wi-Fi in system settings. */
    @Suppress("DEPRECATION")
    fun currentWifiNetwork(): Network? = cm.allNetworks.firstOrNull {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    fun details(network: Network): NetworkDetails? {
        val lp = cm.getLinkProperties(network) ?: return null
        val caps = cm.getNetworkCapabilities(network)
        val dhcp = if (Build.VERSION.SDK_INT >= 30) lp.dhcpServerAddress?.hostAddress else null
        return NetworkDetails(
            interfaceName = lp.interfaceName,
            addresses = lp.linkAddresses.map { it.toString() },
            gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
                ?: lp.routes.mapNotNull { it.gateway as? Inet4Address }.firstOrNull { !it.isAnyLocalAddress }?.hostAddress,
            dhcpServer = dhcp,
            hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
            validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        )
    }

    private fun describe(lp: LinkProperties, caps: NetworkCapabilities?): String =
        "iface=${lp.interfaceName} addrs=${lp.linkAddresses} routes=${lp.routes.map { "${it.destination}->${it.gateway}" }}" +
            (if (Build.VERSION.SDK_INT >= 30) " dhcp=${lp.dhcpServerAddress?.hostAddress}" else "")

    /** Keeps Wi-Fi at full power while we transfer. Release it when done. */
    fun acquireWifiLock(tag: String): WifiManager.WifiLock =
        wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, tag).apply {
            setReferenceCounted(false)
            acquire()
        }
}
