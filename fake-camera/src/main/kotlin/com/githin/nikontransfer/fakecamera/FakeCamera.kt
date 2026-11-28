package com.githin.nikontransfer.fakecamera

import com.githin.nikontransfer.ptpip.ip.Guid
import com.githin.nikontransfer.ptpip.ip.InitFailReason
import com.githin.nikontransfer.ptpip.ip.PacketType
import com.githin.nikontransfer.ptpip.ip.PtpIpChannel
import com.githin.nikontransfer.ptpip.ip.PtpIpPacket
import com.githin.nikontransfer.ptpip.log.ProtocolLogger
import com.githin.nikontransfer.ptpip.ptp.DeviceInfo
import com.githin.nikontransfer.ptpip.ptp.EventCode
import com.githin.nikontransfer.ptpip.ptp.ObjectFormat
import com.githin.nikontransfer.ptpip.ptp.OperationCode
import com.githin.nikontransfer.ptpip.ptp.ResponseCode
import com.githin.nikontransfer.ptpip.ptp.VendorExtension
import java.io.Closeable
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Faults the fake camera can inject, to test error handling. */
data class FaultConfig(
    /** Answer InitCommandRequest with InitFail(reason) instead of an ack. */
    val rejectInitReason: Long? = null,
    /** Wait this long before acking InitCommandRequest (simulates the camera's confirm prompt). */
    val initAckDelayMs: Long = 0,
    /** Never answer InitCommandRequest. */
    val ignoreInit: Boolean = false,
    /** Answer every operation except OpenSession/CloseSession with this response code. */
    val forcedResponse: Int? = null,
)

data class FakeCameraConfig(
    val port: Int = 0,
    val bindAddress: InetAddress = InetAddress.getLoopbackAddress(),
    val friendlyName: String = "Fake Z8",
    val guid: Guid = Guid.parse("00112233445566778899aabbccddeeff"),
    val deviceInfo: DeviceInfo = defaultDeviceInfo(),
    val faults: FaultConfig = FaultConfig(),
    val logger: ProtocolLogger = ProtocolLogger.NONE,
)

fun defaultDeviceInfo() = DeviceInfo(
    standardVersion = 100,
    vendorExtensionId = VendorExtension.NIKON,
    vendorExtensionVersion = 100,
    vendorExtensionDesc = "microsoft.com: 1.0",
    functionalMode = 0,
    operationsSupported = listOf(
        OperationCode.GET_DEVICE_INFO, OperationCode.OPEN_SESSION, OperationCode.CLOSE_SESSION,
        OperationCode.GET_STORAGE_IDS, OperationCode.GET_STORAGE_INFO, OperationCode.GET_OBJECT_HANDLES,
        OperationCode.GET_OBJECT_INFO, OperationCode.GET_OBJECT, OperationCode.GET_THUMB,
        OperationCode.GET_PARTIAL_OBJECT, OperationCode.NIKON_GET_EVENT,
        OperationCode.NIKON_GET_OBJECT_SIZE, OperationCode.NIKON_GET_PARTIAL_OBJECT_EX,
    ),
    eventsSupported = listOf(
        EventCode.OBJECT_ADDED, EventCode.OBJECT_REMOVED, EventCode.STORE_ADDED, EventCode.STORE_REMOVED,
        EventCode.DEVICE_PROP_CHANGED, EventCode.CAPTURE_COMPLETE,
    ),
    devicePropertiesSupported = listOf(0x5001, 0x5003, 0x5007),
    captureFormats = listOf(ObjectFormat.EXIF_JPEG),
    imageFormats = listOf(ObjectFormat.EXIF_JPEG, ObjectFormat.UNDEFINED, ObjectFormat.QUICKTIME),
    manufacturer = "Nikon Corporation",
    model = "Fake Z 8",
    deviceVersion = "Fake 1.0",
    serialNumber = "0000001",
)

/**
 * A fake PTP/IP responder (camera) for tests and local development.
 *
 * It accepts one initiator at a time: a command connection, then the matching event
 * connection. It runs on plain threads so tests don't depend on coroutine scheduling.
 */
class FakeCamera(val config: FakeCameraConfig = FakeCameraConfig()) : Closeable {
    private val server = ServerSocket(config.port, 8, config.bindAddress)
    private val nextConnectionNumber = AtomicLong(1)
    private val pendingCommand = ConcurrentHashMap<Long, Connection>()
    private val connections = CopyOnWriteArrayList<Connection>()

    @Volatile private var running = true

    /** Every InitCommandRequest seen, so tests can check the GUID/name the client sent. */
    val initRequests = CopyOnWriteArrayList<PtpIpPacket.InitCommandRequest>()

    /** Every operation request seen, in order. */
    val operations = CopyOnWriteArrayList<PtpIpPacket.OperationRequest>()

    val port: Int get() = server.localPort

    init {
        thread(name = "fake-camera-accept", isDaemon = true) { acceptLoop() }
    }

    private inner class Connection(val number: Long, val cmd: PtpIpChannel) {
        @Volatile var evt: PtpIpChannel? = null
        @Volatile var sessionId: Long? = null
        fun close() {
            cmd.close()
            evt?.close()
        }
    }

    private fun acceptLoop() {
        while (running) {
            val s = try {
                server.accept()
            } catch (e: SocketException) {
                break
            }
            thread(name = "fake-camera-conn", isDaemon = true) { handleNewSocket(s) }
        }
    }

    /** The first packet tells us whether this is a command or an event connection. */
    private fun handleNewSocket(s: Socket) {
        s.tcpNoDelay = true
        // The camera side logs on channel "cam" so it's distinguishable from the client log.
        val ch = PtpIpChannel("cam", s, config.logger)
        try {
            when (val first = ch.readPacket()) {
                is PtpIpPacket.InitCommandRequest -> handleCommandInit(ch, first)
                is PtpIpPacket.InitEventRequest -> handleEventInit(ch, first)
                else -> ch.close()
            }
        } catch (e: Exception) {
            ch.close()
        }
    }

    private fun handleCommandInit(ch: PtpIpChannel, req: PtpIpPacket.InitCommandRequest) {
        initRequests += req
        val f = config.faults
        if (f.ignoreInit) return // leave the socket open and silent
        if (f.initAckDelayMs > 0) Thread.sleep(f.initAckDelayMs)
        f.rejectInitReason?.let {
            ch.send(PtpIpPacket.InitFail(it))
            ch.close()
            return
        }
        val conn = Connection(nextConnectionNumber.getAndIncrement(), ch)
        pendingCommand[conn.number] = conn
        connections += conn
        ch.send(PtpIpPacket.InitCommandAck(conn.number, config.guid, config.friendlyName))
        commandLoop(conn)
    }

    private fun handleEventInit(ch: PtpIpChannel, req: PtpIpPacket.InitEventRequest) {
        val conn = pendingCommand.remove(req.connectionNumber)
        if (conn == null) {
            ch.send(PtpIpPacket.InitFail(InitFailReason.REJECTED_INITIATOR))
            ch.close()
            return
        }
        conn.evt = ch
        ch.send(PtpIpPacket.InitEventAck)
        // Answer probes; ignore anything else.
        try {
            while (!ch.closed) {
                if (ch.readPacket() is PtpIpPacket.ProbeRequest) ch.send(PtpIpPacket.ProbeResponse)
            }
        } catch (_: Exception) {
            ch.close()
        }
    }

    private fun commandLoop(conn: Connection) {
        val ch = conn.cmd
        try {
            while (!ch.closed) {
                val h = ch.readHeader()
                when (h.type) {
                    PacketType.OPERATION_REQUEST -> {
                        val req = PtpIpPacket.decode(h.typeCode, ch.readBody(h)) as PtpIpPacket.OperationRequest
                        ch.logRx(h, req.summary(), null)
                        operations += req
                        handleOperation(conn, req)
                    }
                    PacketType.PROBE_REQUEST -> {
                        ch.readBody(h)
                        ch.send(PtpIpPacket.ProbeResponse)
                    }
                    else -> ch.readBody(h) // ignore
                }
            }
        } catch (_: EOFException) {
        } catch (_: SocketException) {
        } finally {
            conn.close()
            connections -= conn
        }
    }

    private fun handleOperation(conn: Connection, req: PtpIpPacket.OperationRequest) {
        val ch = conn.cmd
        val tid = req.transactionId
        fun respond(code: Int, params: List<Long> = emptyList()) =
            ch.send(PtpIpPacket.OperationResponse(code, tid, params))

        if (req.code == OperationCode.OPEN_SESSION) {
            if (conn.sessionId != null) return respond(ResponseCode.SESSION_ALREADY_OPEN)
            conn.sessionId = req.params.firstOrNull() ?: 0
            return respond(ResponseCode.OK)
        }
        if (req.code == OperationCode.CLOSE_SESSION) {
            if (conn.sessionId == null) return respond(ResponseCode.SESSION_NOT_OPEN)
            conn.sessionId = null
            return respond(ResponseCode.OK)
        }
        config.faults.forcedResponse?.let { return respond(it) }

        when (req.code) {
            OperationCode.GET_DEVICE_INFO -> {
                sendDataIn(ch, tid, config.deviceInfo.encode())
                respond(ResponseCode.OK)
            }
            else -> respond(
                if (req.code in config.deviceInfo.operationsSupported && conn.sessionId == null) {
                    ResponseCode.SESSION_NOT_OPEN
                } else {
                    ResponseCode.OPERATION_NOT_SUPPORTED
                },
            )
        }
    }

    /** Sends a data-in phase: StartData, then Data packets of at most [packetSize], then EndData. */
    fun sendDataIn(ch: PtpIpChannel, tid: Long, data: ByteArray, packetSize: Int = 64 * 1024) {
        ch.send(PtpIpPacket.StartData(tid, data.size.toLong()))
        var off = 0
        do {
            val n = minOf(packetSize, data.size - off)
            val last = off + n >= data.size
            ch.sendData(last, tid, data, off, n)
            off += n
        } while (!last)
    }

    /** Sends an event to every connected initiator. */
    fun emitEvent(code: Int, vararg params: Long) {
        for (c in connections) {
            runCatching { c.evt?.send(PtpIpPacket.Event(code, 0xFFFFFFFFL, params.toList())) }
        }
    }

    /** Abruptly drops every connection (simulates the camera going to sleep / Wi-Fi loss). */
    fun dropAllConnections() {
        connections.forEach { it.close() }
        connections.clear()
    }

    val connectionCount: Int get() = connections.size

    override fun close() {
        running = false
        runCatching { server.close() }
        dropAllConnections()
    }
}
