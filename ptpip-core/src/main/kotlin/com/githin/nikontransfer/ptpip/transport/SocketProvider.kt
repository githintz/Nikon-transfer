package com.githin.nikontransfer.ptpip.transport

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket

/**
 * Creates unconnected sockets and resolves host names.
 *
 * This is how the Android app pins PTP/IP traffic to the camera's Wi-Fi network without
 * `:ptpip-core` knowing about Android: it passes a provider backed by
 * `Network.getSocketFactory()` and `Network.getByName()`.
 */
interface SocketProvider {
    fun createSocket(): Socket
    fun resolve(host: String): InetAddress = InetAddress.getByName(host)

    /** Creates a UDP socket on the same network (used for mDNS diagnostics). */
    fun createDatagramSocket(): DatagramSocket = DatagramSocket()

    companion object {
        /** Plain JVM sockets on the default route (CLI, tests). */
        val DEFAULT: SocketProvider = object : SocketProvider {
            override fun createSocket() = Socket()
        }
    }
}
