package com.githin.nikontransfer.ptpip

import com.githin.nikontransfer.ptpip.ip.DataPhase
import com.githin.nikontransfer.ptpip.ip.Guid
import com.githin.nikontransfer.ptpip.ip.PTPIP_DEFAULT_PORT
import com.githin.nikontransfer.ptpip.ip.PacketType
import com.githin.nikontransfer.ptpip.ip.PtpIpChannel
import com.githin.nikontransfer.ptpip.ip.PtpIpPacket
import com.githin.nikontransfer.ptpip.log.Direction
import com.githin.nikontransfer.ptpip.log.LogEntry
import com.githin.nikontransfer.ptpip.log.ProtocolLogger
import com.githin.nikontransfer.ptpip.ptp.DeviceInfo
import com.githin.nikontransfer.ptpip.ptp.OperationCode
import com.githin.nikontransfer.ptpip.ptp.ResponseCode
import com.githin.nikontransfer.ptpip.transport.SocketProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.Instant

/** Who we are to the camera. Keep the GUID stable: Nikon bodies remember paired hosts by it. */
data class ClientIdentity(val guid: Guid, val friendlyName: String)

data class PtpIpConfig(
    val host: String,
    val port: Int = PTPIP_DEFAULT_PORT,
    val identity: ClientIdentity,
    val connectTimeoutMs: Int = 5_000,
    /**
     * How long to wait for InitCommandAck. Long on purpose: on first connection the camera
     * may show a "connect to this device?" prompt that the user has to confirm.
     */
    val initTimeoutMs: Int = 60_000,
    /** Max silence while waiting for a response or the next data packet. */
    val operationTimeoutMs: Int = 15_000,
    /** Send a PTP/IP ProbeRequest on the event channel this often when > 0. */
    val keepaliveIntervalMs: Long = 0,
)

/** A PTP event, from the PTP/IP event channel or from Nikon event polling. */
data class PtpEvent(val code: Int, val transactionId: Long, val params: List<Long>, val source: Source) {
    enum class Source { EVENT_CHANNEL, VENDOR_POLL }
}

/** Result of an operation: response code/params plus any data-in phase that was buffered. */
class OperationResult(val responseCode: Int, val params: List<Long>, val data: ByteArray?)

/** Receives a data-in phase as it streams. */
interface DataSink {
    /** Called once, with the length from StartData, or -1 when the camera did not say. */
    fun onStart(totalLength: Long) {}
    fun write(buf: ByteArray, len: Int)
}

private class MemorySink(private val limit: Int) : DataSink {
    val out = ByteArrayOutputStream()
    override fun onStart(totalLength: Long) {
        if (totalLength > limit) throw PtpException.ProtocolViolation("Data phase of $totalLength bytes exceeds in-memory limit $limit")
    }
    override fun write(buf: ByteArray, len: Int) {
        if (out.size() + len > limit) throw PtpException.ProtocolViolation("Data phase exceeds in-memory limit $limit")
        out.write(buf, 0, len)
    }
}

/** What we learned from the handshake. */
data class ConnectionInfo(
    val cameraName: String,
    val cameraGuid: Guid,
    val connectionNumber: Long,
    val protocolVersion: Long,
)

enum class StageStatus { STARTED, SUCCEEDED, FAILED }

/**
 * A PTP/IP initiator (client): one command channel and one event channel to a camera.
 *
 * PTP allows one transaction at a time, so all operations are serialized with a mutex.
 * Socket I/O is blocking and runs on [Dispatchers.IO].
 */
class PtpIpClient(
    private val config: PtpIpConfig,
    private val sockets: SocketProvider = SocketProvider.DEFAULT,
    private val logger: ProtocolLogger = ProtocolLogger.NONE,
) : Closeable {

    private val startNanos = System.nanoTime()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val txMutex = Mutex()

    private var cmd: PtpIpChannel? = null
    private var evt: PtpIpChannel? = null
    private var nextTransactionId = 0L

    private val _events = MutableSharedFlow<PtpEvent>(extraBufferCapacity = 256)
    /** Events from the camera. Hot: collect before triggering anything that produces events. */
    val events: SharedFlow<PtpEvent> = _events.asSharedFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    var connectionInfo: ConnectionInfo? = null
        private set

    var sessionId: Long? = null
        private set

    @Volatile
    private var lastProbeResponseNanos = 0L

    /**
     * Opens both channels and runs the PTP/IP handshake. Does not open a PTP session.
     * [onStage] is told about each step, for the troubleshooter UI.
     */
    suspend fun connect(onStage: (ConnectionStage, StageStatus, Throwable?) -> Unit = { _, _, _ -> }): ConnectionInfo =
        withContext(Dispatchers.IO) {
            check(cmd == null) { "connect() called twice" }
            note("Connecting to ${config.host}:${config.port} as \"${config.identity.friendlyName}\" guid=${config.identity.guid}")
            try {
                val address = stage(ConnectionStage.TCP_CONNECT, onStage) {
                    val addr = try {
                        InetSocketAddress(sockets.resolve(config.host), config.port)
                    } catch (e: IOException) {
                        throw PtpException.ConnectFailed(ConnectionStage.TCP_CONNECT, e)
                    }
                    cmd = PtpIpChannel("cmd", openSocket(addr, ConnectionStage.TCP_CONNECT), logger, startNanos)
                    addr
                }
                val c = cmd!!

                val ack = stage(ConnectionStage.INIT_COMMAND, onStage) {
                    c.send(PtpIpPacket.InitCommandRequest(config.identity.guid, config.identity.friendlyName))
                    c.socket.soTimeout = config.initTimeoutMs
                    when (val p = readControl(c, ConnectionStage.INIT_COMMAND, "InitCommandAck", config.initTimeoutMs)) {
                        is PtpIpPacket.InitCommandAck -> p
                        is PtpIpPacket.InitFail -> throw PtpException.InitRejected(ConnectionStage.INIT_COMMAND, p.reason)
                        else -> throw PtpException.ProtocolViolation("Expected InitCommandAck, got ${p.summary()}")
                    }
                }

                stage(ConnectionStage.EVENT_CONNECT, onStage) {
                    evt = PtpIpChannel("evt", openEventSocketWithRetry(address), logger, startNanos)
                }
                val e = evt!!

                stage(ConnectionStage.INIT_EVENT, onStage) {
                    e.send(PtpIpPacket.InitEventRequest(ack.connectionNumber))
                    e.socket.soTimeout = config.initTimeoutMs
                    when (val p = readControl(e, ConnectionStage.INIT_EVENT, "InitEventAck", config.initTimeoutMs)) {
                        is PtpIpPacket.InitEventAck -> Unit
                        is PtpIpPacket.InitFail -> throw PtpException.InitRejected(ConnectionStage.INIT_EVENT, p.reason)
                        else -> throw PtpException.ProtocolViolation("Expected InitEventAck, got ${p.summary()}")
                    }
                }

                c.socket.soTimeout = config.operationTimeoutMs
                e.socket.soTimeout = 0 // the event reader blocks until the camera says something
                val info = ConnectionInfo(ack.friendlyName, ack.guid, ack.connectionNumber, ack.protocolVersion)
                connectionInfo = info
                _connected.value = true
                startEventReader(e)
                if (config.keepaliveIntervalMs > 0) startKeepalive(e)
                note("PTP/IP connected to \"${info.cameraName}\"")
                info
            } catch (t: Throwable) {
                closeChannels()
                throw t
            }
        }

    private inline fun <T> stage(
        s: ConnectionStage,
        onStage: (ConnectionStage, StageStatus, Throwable?) -> Unit,
        block: () -> T,
    ): T {
        onStage(s, StageStatus.STARTED, null)
        val t0 = System.nanoTime()
        return try {
            block().also {
                onStage(s, StageStatus.SUCCEEDED, null)
                note("${s.label}: OK (${(System.nanoTime() - t0) / 1_000_000}ms)")
            }
        } catch (t: Throwable) {
            onStage(s, StageStatus.FAILED, t)
            note("${s.label}: FAILED: ${t.message}", Direction.ERROR)
            throw t
        }
    }

    private fun openSocket(addr: InetSocketAddress, stage: ConnectionStage): Socket {
        val s = sockets.createSocket()
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            s.receiveBufferSize = 1 shl 20
            s.connect(addr, config.connectTimeoutMs)
            return s
        } catch (e: SocketTimeoutException) {
            runCatching { s.close() }
            throw PtpException.Timeout(stage, "TCP connect to $addr", config.connectTimeoutMs.toLong())
        } catch (e: IOException) {
            runCatching { s.close() }
            throw classifyConnectError(stage, addr, e)
        }
    }

    private fun classifyConnectError(stage: ConnectionStage, addr: InetSocketAddress, e: IOException): PtpException {
        val host = addr.address?.hostAddress ?: addr.hostString
        val msg = (e.message ?: "").lowercase()
        return when {
            e is java.net.ConnectException && ("refused" in msg || "econnrefused" in msg) ->
                PtpException.PortClosed(stage, host, addr.port, e)
            e is java.net.NoRouteToHostException || "ehostunreach" in msg || "enetunreach" in msg ||
                "no route to host" in msg || "network is unreachable" in msg ->
                PtpException.HostUnreachable(stage, host, e)
            e is SocketTimeoutException || "etimedout" in msg ->
                PtpException.Timeout(stage, "TCP connect to $addr", config.connectTimeoutMs.toLong())
            else -> PtpException.ConnectFailed(stage, e)
        }
    }

    /** Some cameras are not ready for the event connection right away (libgphoto2 retries too). */
    private fun openEventSocketWithRetry(addr: InetSocketAddress): Socket {
        var attempt = 0
        while (true) {
            try {
                return openSocket(addr, ConnectionStage.EVENT_CONNECT)
            } catch (e: PtpException) {
                if (e !is PtpException.ConnectFailed && e !is PtpException.PortClosed) throw e
                if (++attempt > 3) throw e
                note("Event channel connect failed (${e.cause?.message}); retry $attempt/3")
                Thread.sleep(200L * attempt)
            }
        }
    }

    private fun readControl(ch: PtpIpChannel, stage: ConnectionStage, what: String, timeoutMs: Int): PtpIpPacket =
        try {
            ch.readPacket()
        } catch (e: SocketTimeoutException) {
            throw PtpException.Timeout(stage, what, timeoutMs.toLong())
        } catch (e: EOFException) {
            throw PtpException.ConnectionLost(stage.label, e)
        } catch (e: IOException) {
            throw PtpException.ConnectionLost(stage.label, e)
        }

    private fun startEventReader(ch: PtpIpChannel) = scope.launch {
        try {
            while (isActive) {
                when (val p = ch.readPacket()) {
                    is PtpIpPacket.Event -> _events.emit(PtpEvent(p.code, p.transactionId, p.params, PtpEvent.Source.EVENT_CHANNEL))
                    is PtpIpPacket.ProbeRequest -> ch.send(PtpIpPacket.ProbeResponse)
                    is PtpIpPacket.ProbeResponse -> lastProbeResponseNanos = System.nanoTime()
                    else -> ch.note("Ignoring unexpected packet on event channel: ${p.summary()}", Direction.ERROR)
                }
            }
        } catch (t: Throwable) {
            if (!ch.closed) {
                ch.note("Event channel ended: ${t.message ?: t.javaClass.simpleName}", Direction.ERROR)
                _connected.value = false
            }
        }
    }

    private fun startKeepalive(ch: PtpIpChannel): Job = scope.launch {
        while (isActive && !ch.closed) {
            delay(config.keepaliveIntervalMs)
            val sentAt = System.nanoTime()
            runCatching { ch.send(PtpIpPacket.ProbeRequest) }.onFailure { _connected.value = false; return@launch }
            delay(minOf(config.keepaliveIntervalMs, 5_000))
            if (lastProbeResponseNanos < sentAt) {
                // Not fatal: not every camera answers probes. The log shows it for diagnosis.
                ch.note("No ProbeResponse to keepalive within 5s")
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Transactions

    /**
     * Runs one PTP transaction.
     *
     * @param dataOut bytes to send in a data-out phase, or null.
     * @param sink receives a data-in phase; when null a data-in phase is buffered in memory
     *   (up to [memoryLimit]) and returned in [OperationResult.data].
     * @param acceptCodes response codes that should not raise [PtpException.ResponseError].
     */
    suspend fun transaction(
        code: Int,
        params: List<Long> = emptyList(),
        dataOut: ByteArray? = null,
        sink: DataSink? = null,
        acceptCodes: Set<Int> = setOf(ResponseCode.OK),
        memoryLimit: Int = 64 * 1024 * 1024,
    ): OperationResult = txMutex.withLock {
        withContext(Dispatchers.IO) {
            val c = cmd ?: throw PtpException.NotConnected()
            // OpenSession always uses transaction ID 0, then IDs count up from 1 (ISO 15740 9.3.1).
            val tid = if (code == OperationCode.OPEN_SESSION) 0L.also { nextTransactionId = 1 } else nextTransactionId++
            val t0 = System.nanoTime()
            val memSink = if (sink == null) MemorySink(memoryLimit) else null
            val target = sink ?: memSink!!
            var gotData = false
            var received = 0L
            val opName = OperationCode.name(code)
            try {
                c.send(
                    PtpIpPacket.OperationRequest(
                        if (dataOut != null) DataPhase.DATA_OUT else DataPhase.NO_DATA_OR_DATA_IN, code, tid, params,
                    ),
                )
                if (dataOut != null) sendDataOut(c, tid, dataOut)

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val h = c.readHeader()
                    when (h.type) {
                        PacketType.START_DATA -> {
                            val p = PtpIpPacket.decode(h.typeCode, c.readBody(h)) as PtpIpPacket.StartData
                            c.logRx(h, p.summary(), null)
                            checkTid(p.transactionId, tid, opName)
                            gotData = true
                            target.onStart(if (p.isLengthUnknown) -1 else p.totalLength)
                        }
                        PacketType.DATA, PacketType.END_DATA -> {
                            if (!gotData) throw PtpException.ProtocolViolation("$opName: data packet before StartData")
                            val ptid = c.streamDataPayload(h) { buf, len ->
                                target.write(buf, len)
                                received += len
                            }
                            checkTid(ptid, tid, opName)
                        }
                        PacketType.OPERATION_RESPONSE -> {
                            val p = PtpIpPacket.decode(h.typeCode, c.readBody(h)) as PtpIpPacket.OperationResponse
                            c.logRx(h, p.summary(), null)
                            checkTid(p.transactionId, tid, opName)
                            logDuration(opName, p.code, t0, received)
                            if (p.code !in acceptCodes) throw PtpException.ResponseError(code, p.code, p.params)
                            return@withContext OperationResult(p.code, p.params, memSink?.out?.toByteArray()?.takeIf { gotData })
                        }
                        PacketType.PROBE_REQUEST -> {
                            c.readBody(h)
                            c.logRx(h, "ProbeRequest", null)
                            c.send(PtpIpPacket.ProbeResponse)
                        }
                        else -> {
                            val body = c.readBody(h)
                            c.logRx(h, "Unexpected packet type ${h.typeCode} (${body.size} bytes)", body)
                            throw PtpException.ProtocolViolation("$opName: unexpected packet type ${h.typeCode} on command channel")
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                throw IllegalStateException()
            } catch (e: SocketTimeoutException) {
                markBroken()
                throw PtpException.Timeout(null, "$opName response", config.operationTimeoutMs.toLong())
            } catch (e: IOException) {
                markBroken()
                throw PtpException.ConnectionLost(opName, e, bytesConfirmed = received)
            }
        }
    }

    private fun sendDataOut(c: PtpIpChannel, tid: Long, data: ByteArray) {
        c.send(PtpIpPacket.StartData(tid, data.size.toLong()))
        val chunk = 64 * 1024
        var off = 0
        // Always finish with EndData, even for an empty payload.
        do {
            val n = minOf(chunk, data.size - off)
            val last = off + n >= data.size
            c.sendData(last, tid, data, off, n)
            off += n
        } while (!last)
    }

    private fun checkTid(got: Long, expected: Long, op: String) {
        if (got != expected) throw PtpException.ProtocolViolation("$op: transaction ID $got, expected $expected")
    }

    private fun logDuration(op: String, resp: Int, t0: Long, bytes: Long) {
        if (!logger.enabled) return
        val ms = (System.nanoTime() - t0) / 1_000_000
        logger.log(
            LogEntry(
                Instant.now(), (System.nanoTime() - startNanos) / 1_000_000, "cmd", Direction.INFO, null, null,
                "$op -> ${ResponseCode.name(resp)}" + (if (bytes > 0) ", $bytes data bytes" else ""), durationMs = ms,
            ),
        )
    }

    /** After a timeout or I/O error the stream position is unknown; the connection can't be reused. */
    private fun markBroken() {
        _connected.value = false
        closeChannels()
    }

    // ---------------------------------------------------------------------------------------
    // Standard operations

    suspend fun getDeviceInfo(): DeviceInfo {
        val r = transaction(OperationCode.GET_DEVICE_INFO)
        return DeviceInfo.decode(r.data ?: throw PtpException.ProtocolViolation("GetDeviceInfo returned no data"))
    }

    /**
     * Opens session [id]. If the camera says a session is already open (e.g. after we dropped
     * without closing), we adopt it rather than fail.
     */
    suspend fun openSession(id: Long = 1): Long {
        val r = transaction(
            OperationCode.OPEN_SESSION, listOf(id),
            acceptCodes = setOf(ResponseCode.OK, ResponseCode.SESSION_ALREADY_OPEN),
        )
        if (r.responseCode == ResponseCode.SESSION_ALREADY_OPEN) note("Camera reports session already open; continuing")
        sessionId = id
        return id
    }

    suspend fun closeSession() {
        if (sessionId == null) return
        try {
            transaction(OperationCode.CLOSE_SESSION)
        } finally {
            sessionId = null
        }
    }

    private fun note(message: String, direction: Direction = Direction.INFO) {
        if (!logger.enabled) return
        logger.log(
            LogEntry(Instant.now(), (System.nanoTime() - startNanos) / 1_000_000, "-", direction, null, null, message),
        )
    }

    private fun closeChannels() {
        cmd?.close()
        evt?.close()
        cmd = null
        evt = null
    }

    /** Closes the sockets without sending CloseSession. Use [disconnect] for a polite goodbye. */
    override fun close() {
        _connected.value = false
        closeChannels()
        scope.cancel()
    }

    /** Closes the session if one is open, then the sockets. Never throws. */
    suspend fun disconnect() {
        runCatching { if (cmd != null) closeSession() }
        close()
    }
}
