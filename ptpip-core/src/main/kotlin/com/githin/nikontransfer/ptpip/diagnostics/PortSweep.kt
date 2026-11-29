package com.githin.nikontransfer.ptpip.diagnostics

import com.githin.nikontransfer.ptpip.transport.SocketProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

enum class PortState { OPEN, REFUSED, TIMEOUT, ERROR }

data class PortResult(val port: Int, val state: PortState, val millis: Long, val detail: String? = null) {
    override fun toString() = "$port=${state.name.lowercase()}(${millis}ms${detail?.let { ", $it" } ?: ""})"
}

/**
 * Diagnostic only: which TCP ports does the camera answer on? Run through the same
 * [SocketProvider] as PTP/IP so the probes go over the camera network.
 */
object PortSweep {
    /** PTP/IP, common HTTP ports, and a couple of neighbours seen on cameras. */
    val DEFAULT_PORTS = listOf(15740, 80, 443, 8080, 5000, 15741, 49152)

    suspend fun sweep(
        sockets: SocketProvider,
        host: String,
        ports: List<Int> = DEFAULT_PORTS,
        timeoutMs: Int = 300,
    ): List<PortResult> = coroutineScope {
        val address = sockets.resolve(host)
        ports.map { port ->
            async(Dispatchers.IO) {
                val t0 = System.nanoTime()
                fun ms() = (System.nanoTime() - t0) / 1_000_000
                val s = sockets.createSocket()
                try {
                    s.connect(InetSocketAddress(address, port), timeoutMs)
                    PortResult(port, PortState.OPEN, ms())
                } catch (e: SocketTimeoutException) {
                    PortResult(port, PortState.TIMEOUT, ms())
                } catch (e: ConnectException) {
                    val refused = (e.message ?: "").lowercase().let { "refused" in it }
                    PortResult(port, if (refused) PortState.REFUSED else PortState.ERROR, ms(), if (refused) null else e.message)
                } catch (e: IOException) {
                    PortResult(port, PortState.ERROR, ms(), e.message)
                } finally {
                    runCatching { s.close() }
                }
            }
        }.awaitAll()
    }
}
