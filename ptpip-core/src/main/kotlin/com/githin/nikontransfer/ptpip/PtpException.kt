package com.githin.nikontransfer.ptpip

import com.githin.nikontransfer.ptpip.ip.InitFailReason
import com.githin.nikontransfer.ptpip.ptp.OperationCode
import com.githin.nikontransfer.ptpip.ptp.ResponseCode

/** Steps of bringing up a PTP/IP connection, in order. Used for errors and the troubleshooter. */
enum class ConnectionStage(val label: String) {
    TCP_CONNECT("TCP connect (command channel)"),
    INIT_COMMAND("PTP/IP Init Command handshake"),
    EVENT_CONNECT("TCP connect (event channel)"),
    INIT_EVENT("PTP/IP Init Event handshake"),
    OPEN_SESSION("Open PTP session"),
}

/** Base type for every error raised by `:ptpip-core`. */
sealed class PtpException(message: String, cause: Throwable? = null) : Exception(message, cause) {

    /** Could not establish TCP, e.g. wrong IP, camera Wi-Fi off, network not bound. */
    class ConnectFailed(val stage: ConnectionStage, cause: Throwable) :
        PtpException("${stage.label} failed: ${cause.message ?: cause.javaClass.simpleName}", cause)

    /**
     * The host answered but actively refused the TCP connection (RST / ECONNREFUSED): it is
     * reachable, but nothing listens on [port]. On Nikon bodies this usually means the camera
     * is in a Wi-Fi mode that doesn't serve PTP/IP (e.g. "Connect to smart device").
     */
    class PortClosed(val stage: ConnectionStage, val host: String, val port: Int, cause: Throwable) :
        PtpException("Camera reachable but not accepting PTP/IP connections on $host:$port (connection refused)", cause)

    /** No route to the host at all (wrong subnet, network gone). */
    class HostUnreachable(val stage: ConnectionStage, val host: String, cause: Throwable) :
        PtpException("Camera $host is unreachable: ${cause.message ?: cause.javaClass.simpleName}", cause)

    /** The camera answered the handshake with InitFail. Often: pairing refused or not confirmed on camera. */
    class InitRejected(val stage: ConnectionStage, val reason: Long) :
        PtpException("Camera rejected ${stage.label}: ${InitFailReason.name(reason)} (0x%08X)".format(reason))

    /** No answer in time. [stage] is null for timeouts during normal operations. */
    class Timeout(val stage: ConnectionStage?, val what: String, val timeoutMs: Long) :
        PtpException("Timed out after ${timeoutMs}ms waiting for $what" + (stage?.let { " (${it.label})" } ?: ""))

    /**
     * The socket dropped. For downloads, [bytesConfirmed] is how much of the current
     * object was received and handed to the sink before the drop: resume from there.
     */
    class ConnectionLost(val what: String, cause: Throwable?, val bytesConfirmed: Long = 0) :
        PtpException("Connection lost during $what" + (cause?.message?.let { ": $it" } ?: ""), cause)

    /** The peer sent something that violates PTP/IP framing. */
    class ProtocolViolation(message: String) : PtpException(message)

    /** The operation completed with a non-OK response code. */
    open class ResponseError(val operation: Int, val responseCode: Int, val responseParams: List<Long> = emptyList()) :
        PtpException("${OperationCode.name(operation)} failed: ${ResponseCode.name(responseCode)} (0x%04X)".format(responseCode)) {
        val kind: ResponseKind get() = ResponseKind.of(responseCode)
    }

    /** Called on a closed or never-connected client. */
    class NotConnected : PtpException("Not connected")
}

/** Coarse classification of response codes, for UI messages and retry decisions. */
enum class ResponseKind(val userMessage: String, val retryable: Boolean) {
    DEVICE_BUSY("Camera is busy (e.g. writing to card or showing a menu). Retrying…", true),
    SESSION_ALREADY_OPEN("A session is already open on the camera", false),
    SESSION_NOT_OPEN("No session open", false),
    ACCESS_DENIED("Camera denied access: pairing may be required, or confirm the connection on the camera", false),
    STORE_NOT_AVAILABLE("Memory card not ready or not inserted", true),
    NOT_SUPPORTED("Camera does not support this operation", false),
    INVALID_HANDLE("File no longer exists on camera", false),
    INCOMPLETE_TRANSFER("Transfer incomplete", true),
    CANCELLED("Transfer cancelled", false),
    OTHER("Camera reported an error", false);

    companion object {
        fun of(code: Int): ResponseKind = when (code) {
            ResponseCode.DEVICE_BUSY -> DEVICE_BUSY
            ResponseCode.SESSION_ALREADY_OPEN -> SESSION_ALREADY_OPEN
            ResponseCode.SESSION_NOT_OPEN -> SESSION_NOT_OPEN
            ResponseCode.ACCESS_DENIED -> ACCESS_DENIED
            ResponseCode.STORE_NOT_AVAILABLE -> STORE_NOT_AVAILABLE
            ResponseCode.OPERATION_NOT_SUPPORTED, ResponseCode.PARAMETER_NOT_SUPPORTED -> NOT_SUPPORTED
            ResponseCode.INVALID_OBJECT_HANDLE -> INVALID_HANDLE
            ResponseCode.INCOMPLETE_TRANSFER -> INCOMPLETE_TRANSFER
            ResponseCode.TRANSACTION_CANCELLED -> CANCELLED
            else -> OTHER
        }
    }
}
