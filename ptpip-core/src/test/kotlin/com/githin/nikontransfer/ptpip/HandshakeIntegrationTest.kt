package com.githin.nikontransfer.ptpip

import com.githin.nikontransfer.fakecamera.FakeCamera
import com.githin.nikontransfer.fakecamera.FakeCameraConfig
import com.githin.nikontransfer.fakecamera.FaultConfig
import com.githin.nikontransfer.ptpip.ip.Guid
import com.githin.nikontransfer.ptpip.ip.InitFailReason
import com.githin.nikontransfer.ptpip.log.RingBufferLogger
import com.githin.nikontransfer.ptpip.ptp.EventCode
import com.githin.nikontransfer.ptpip.ptp.OperationCode
import com.githin.nikontransfer.ptpip.ptp.ResponseCode
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `:ptpip-core` client against `:fake-camera` over real loopback sockets. */
class HandshakeIntegrationTest {
    private val identity = ClientIdentity(Guid.parse("0f0e0d0c0b0a09080706050403020100"), "Shutterlink Test")
    private val cameras = mutableListOf<FakeCamera>()
    private val clients = mutableListOf<PtpIpClient>()

    private fun camera(faults: FaultConfig = FaultConfig()) =
        FakeCamera(FakeCameraConfig(faults = faults)).also { cameras += it }

    private fun client(cam: FakeCamera, logger: RingBufferLogger = RingBufferLogger(), initTimeoutMs: Int = 5_000) =
        PtpIpClient(
            PtpIpConfig("127.0.0.1", cam.port, identity, initTimeoutMs = initTimeoutMs, operationTimeoutMs = 5_000),
            logger = logger,
        ).also { clients += it }

    @AfterTest
    fun tearDown() {
        clients.forEach { it.close() }
        cameras.forEach { it.close() }
    }

    @Test
    fun `full probe sequence`() = runBlocking {
        val cam = camera()
        val log = RingBufferLogger()
        val c = client(cam, log)
        val stages = mutableListOf<Pair<ConnectionStage, StageStatus>>()

        val info = c.connect { s, st, _ -> stages += s to st }
        assertEquals("Fake Z8", info.cameraName)
        assertEquals(cam.config.guid, info.cameraGuid)
        assertEquals(
            listOf(
                ConnectionStage.TCP_CONNECT, ConnectionStage.INIT_COMMAND,
                ConnectionStage.EVENT_CONNECT, ConnectionStage.INIT_EVENT,
            ),
            stages.filter { it.second == StageStatus.SUCCEEDED }.map { it.first },
        )

        // The camera saw our persistent identity.
        val init = cam.initRequests.single()
        assertEquals(identity.guid, init.guid)
        assertEquals(identity.friendlyName, init.friendlyName)

        c.openSession()
        val di = c.getDeviceInfo()
        assertEquals("Fake Z 8", di.model)
        assertTrue(di.isNikon)
        assertTrue(di.supportsOperation(OperationCode.NIKON_GET_PARTIAL_OBJECT_EX))
        c.disconnect()

        // OpenSession uses tid 0, then IDs count up.
        assertEquals(
            listOf(OperationCode.OPEN_SESSION to 0L, OperationCode.GET_DEVICE_INFO to 1L, OperationCode.CLOSE_SESSION to 2L),
            cam.operations.map { it.code to it.transactionId },
        )

        // The protocol log recorded the handshake and the operations.
        val text = log.exportText()
        assertTrue("InitCommandRequest" in text, text)
        assertTrue("InitCommandAck" in text)
        assertTrue("GetDeviceInfo -> OK" in text)
        assertTrue(log.exportJsonLines().lines().all { it.startsWith("{") && it.endsWith("}") })
    }

    @Test
    fun `camera rejecting the client surfaces InitRejected`() = runBlocking {
        val cam = camera(FaultConfig(rejectInitReason = InitFailReason.REJECTED_INITIATOR))
        val c = client(cam)
        var failedStage: ConnectionStage? = null
        val e = assertFailsWith<PtpException.InitRejected> {
            c.connect { s, st, _ -> if (st == StageStatus.FAILED) failedStage = s }
        }
        assertEquals(InitFailReason.REJECTED_INITIATOR, e.reason)
        assertEquals(ConnectionStage.INIT_COMMAND, failedStage)
    }

    @Test
    fun `slow confirmation on the camera is waited for`() = runBlocking {
        val cam = camera(FaultConfig(initAckDelayMs = 1_500))
        val c = client(cam, initTimeoutMs = 5_000)
        assertEquals("Fake Z8", c.connect().cameraName)
    }

    @Test
    fun `silent camera times out at the init stage`() = runBlocking {
        val cam = camera(FaultConfig(ignoreInit = true))
        val c = client(cam, initTimeoutMs = 800)
        val e = assertFailsWith<PtpException.Timeout> { c.connect() }
        assertEquals(ConnectionStage.INIT_COMMAND, e.stage)
    }

    @Test
    fun `refused connection is reported as PortClosed`() = runBlocking {
        val cam = camera()
        val port = cam.port
        cam.close()
        val c = PtpIpClient(PtpIpConfig("127.0.0.1", port, identity, connectTimeoutMs = 1_000)).also { clients += it }
        val e = assertFailsWith<PtpException.PortClosed> { c.connect() }
        assertEquals(ConnectionStage.TCP_CONNECT, e.stage)
        assertEquals(port, e.port)
        assertTrue("not accepting PTP/IP" in e.message!!)
    }

    @Test
    fun `session already open is adopted`() = runBlocking {
        val cam = camera()
        val c = client(cam)
        c.connect()
        c.openSession()
        c.openSession() // camera answers SessionAlreadyOpen
        assertEquals(1L, c.sessionId)
        assertEquals(2, cam.operations.count { it.code == OperationCode.OPEN_SESSION })
    }

    @Test
    fun `error responses are typed`() = runBlocking {
        val cam = camera(FaultConfig(forcedResponse = ResponseCode.DEVICE_BUSY))
        val c = client(cam)
        c.connect()
        c.openSession()
        val e = assertFailsWith<PtpException.ResponseError> { c.getDeviceInfo() }
        assertEquals(ResponseKind.DEVICE_BUSY, e.kind)
        assertTrue(e.kind.retryable)
    }

    @Test
    fun `events from the event channel are delivered`() = runBlocking {
        val cam = camera()
        val c = client(cam)
        c.connect()
        c.openSession()
        val ev = async { withTimeout(5_000) { c.events.first() } }
        // Give the collector a moment to subscribe to the hot flow, then emit.
        kotlinx.coroutines.delay(200)
        cam.emitEvent(EventCode.OBJECT_ADDED, 0x1234)
        val got = ev.await()
        assertEquals(EventCode.OBJECT_ADDED, got.code)
        assertEquals(listOf(0x1234L), got.params)
        assertEquals(PtpEvent.Source.EVENT_CHANNEL, got.source)
    }

    @Test
    fun `camera dropping the connection is reported`() = runBlocking {
        val cam = camera()
        val c = client(cam)
        c.connect()
        c.openSession()
        cam.dropAllConnections()
        withTimeout(5_000) { c.connected.first { !it } }
        assertFailsWith<PtpException> { c.getDeviceInfo() }
        Unit
    }

    @Test
    fun `keepalive probes are answered`() = runBlocking {
        val cam = camera()
        val log = RingBufferLogger()
        val c = PtpIpClient(
            PtpIpConfig("127.0.0.1", cam.port, identity, keepaliveIntervalMs = 200),
            logger = log,
        ).also { clients += it }
        c.connect()
        withTimeout(5_000) {
            while ("ProbeResponse" !in log.exportText()) kotlinx.coroutines.delay(50)
        }
        assertTrue(c.connected.value)
    }
}
