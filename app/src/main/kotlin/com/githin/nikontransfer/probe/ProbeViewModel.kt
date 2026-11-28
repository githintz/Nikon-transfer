package com.githin.nikontransfer.probe

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.githin.nikontransfer.BuildConfig
import com.githin.nikontransfer.connectivity.CameraNetworkLease
import com.githin.nikontransfer.connectivity.CameraNetworkManager
import com.githin.nikontransfer.connectivity.NetworkSocketProvider
import com.githin.nikontransfer.ptpip.ClientIdentity
import com.githin.nikontransfer.ptpip.ConnectionStage
import com.githin.nikontransfer.ptpip.PtpException
import com.githin.nikontransfer.ptpip.PtpIpClient
import com.githin.nikontransfer.ptpip.PtpIpConfig
import com.githin.nikontransfer.ptpip.StageStatus
import com.githin.nikontransfer.ptpip.log.Direction
import com.githin.nikontransfer.ptpip.log.LogEntry
import com.githin.nikontransfer.ptpip.log.RingBufferLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

enum class StepStatus { PENDING, RUNNING, OK, FAILED, SKIPPED }

enum class ProbeStep(val label: String) {
    WIFI("Join camera Wi-Fi"),
    BIND("Bind to camera network"),
    TCP("TCP connect (command channel)"),
    INIT_COMMAND("PTP/IP handshake (command)"),
    EVENT_TCP("TCP connect (event channel)"),
    INIT_EVENT("PTP/IP handshake (event)"),
    SESSION("Open PTP session"),
    DEVICE_INFO("Read camera info"),
}

data class StepState(val step: ProbeStep, val status: StepStatus = StepStatus.PENDING, val detail: String? = null)

data class ProbeUiState(
    val settings: ProbeSettings,
    val steps: List<StepState> = ProbeStep.entries.map { StepState(it) },
    val running: Boolean = false,
    val outcome: String? = null,
    val succeeded: Boolean? = null,
    val deviceInfo: String? = null,
    val hint: String? = null,
    val logLineCount: Int = 0,
    val logTail: String = "",
)

class ProbeViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = ProbePrefs(app)
    private val net = CameraNetworkManager(app)
    val logger = RingBufferLogger(capacity = 20_000)
    private val startNanos = System.nanoTime()
    private var job: Job? = null

    private val _state = MutableStateFlow(ProbeUiState(settings = prefs.load()))
    val state: StateFlow<ProbeUiState> = _state.asStateFlow()

    fun updateSettings(transform: (ProbeSettings) -> ProbeSettings) {
        _state.update { it.copy(settings = transform(it.settings)) }
        prefs.save(_state.value.settings)
    }

    fun cancel() {
        job?.cancel()
    }

    fun clearLog() {
        logger.clear()
        refreshLog()
    }

    /** Header written at the top of exported logs, so I know what produced them. */
    fun logHeader(): String {
        val s = _state.value.settings
        return buildString {
            appendLine("Shutterlink ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) protocol log")
            appendLine("Exported: ${Instant.now()}")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Mode: ${s.mode}, SSID: \"${s.ssid}\", security: ${s.security}, camera IP: ${s.cameraIp.ifBlank { "auto" }}")
            appendLine("Client GUID: ${prefs.clientGuid()}")
            _state.value.outcome?.let { appendLine("Last result: $it") }
            appendLine("-".repeat(72))
        }
    }

    fun run() {
        if (job?.isActive == true) return
        val settings = _state.value.settings
        _state.update {
            it.copy(
                steps = ProbeStep.entries.map { s -> StepState(s) }, running = true,
                outcome = null, succeeded = null, deviceInfo = null, hint = null,
            )
        }
        note("===== Probe started (${BuildConfig.VERSION_NAME}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}) =====")
        job = viewModelScope.launch {
            var lease: CameraNetworkLease? = null
            var client: PtpIpClient? = null
            val wifiLock = runCatching { net.acquireWifiLock("shutterlink:probe") }.getOrNull()
            try {
                // 1. Wi-Fi
                val network = when (settings.mode) {
                    ProbeMode.JOIN_CAMERA_WIFI -> {
                        require(settings.ssid.isNotBlank()) { "Enter the camera's Wi-Fi name (SSID) first." }
                        step(ProbeStep.WIFI, StepStatus.RUNNING, "Tap Connect if Android asks")
                        lease = net.joinCameraAccessPoint(settings.ssid, settings.password, settings.security) { note(it) }
                        step(ProbeStep.WIFI, StepStatus.OK, "Joined \"${settings.ssid}\"")
                        lease.network
                    }
                    ProbeMode.USE_CURRENT_WIFI -> {
                        step(ProbeStep.WIFI, StepStatus.RUNNING)
                        val n = net.currentWifiNetwork()
                            ?: throw IllegalStateException("The phone is not connected to any Wi-Fi network.")
                        step(ProbeStep.WIFI, StepStatus.OK, "Using the current Wi-Fi network")
                        n
                    }
                }

                // 2. Bind
                step(ProbeStep.BIND, StepStatus.RUNNING)
                val details = net.details(network)
                note("Network details: $details")
                val host = settings.cameraIp.trim().ifBlank { details?.cameraAddressGuess ?: "192.168.1.1" }
                val sockets = lease?.socketProvider ?: NetworkSocketProvider(network)
                step(
                    ProbeStep.BIND, StepStatus.OK,
                    "Phone ${details?.addresses?.firstOrNull() ?: "?"} → camera $host" +
                        if (details?.hasInternet == false) " (no internet: expected)" else "",
                )

                // 3-6. PTP/IP handshake
                val identity = ClientIdentity(prefs.clientGuid(), "Shutterlink (${Build.MODEL})")
                client = PtpIpClient(
                    PtpIpConfig(host = host, identity = identity, initTimeoutMs = settings.initTimeoutSeconds * 1000),
                    sockets = sockets,
                    logger = logger,
                )
                val info = client.connect { stage, status, err -> onStage(stage, status, err) }
                note("Camera says it is \"${info.cameraName}\"")

                // 7. Session
                step(ProbeStep.SESSION, StepStatus.RUNNING)
                client.openSession()
                step(ProbeStep.SESSION, StepStatus.OK)

                // 8. DeviceInfo
                step(ProbeStep.DEVICE_INFO, StepStatus.RUNNING)
                val di = client.getDeviceInfo()
                step(ProbeStep.DEVICE_INFO, StepStatus.OK, "${di.manufacturer} ${di.model} ${di.deviceVersion}")
                note("DeviceInfo:\n" + di.describe())
                _state.update {
                    it.copy(deviceInfo = di.describe(), succeeded = true, outcome = "Probe OK: ${di.model} (${di.deviceVersion})")
                }
                client.disconnect()
                client = null
            } catch (e: CancellationException) {
                failRunning("Cancelled")
                _state.update { it.copy(succeeded = false, outcome = "Cancelled") }
                throw e
            } catch (e: Throwable) {
                note("FAILED: ${e.javaClass.simpleName}: ${e.message}", Direction.ERROR)
                failRunning(e.message ?: e.javaClass.simpleName)
                _state.update { it.copy(succeeded = false, outcome = "Probe failed: ${e.message}", hint = hintFor(e)) }
            } finally {
                withContext(NonCancellable) {
                    client?.close()
                    lease?.close()
                    runCatching { wifiLock?.release() }
                    note("===== Probe finished =====")
                    _state.update { s ->
                        s.copy(
                            running = false,
                            steps = s.steps.map { if (it.status == StepStatus.PENDING) it.copy(status = StepStatus.SKIPPED) else it },
                        )
                    }
                }
            }
        }
    }

    private fun onStage(stage: ConnectionStage, status: StageStatus, err: Throwable?) {
        val step = when (stage) {
            ConnectionStage.TCP_CONNECT -> ProbeStep.TCP
            ConnectionStage.INIT_COMMAND -> ProbeStep.INIT_COMMAND
            ConnectionStage.EVENT_CONNECT -> ProbeStep.EVENT_TCP
            ConnectionStage.INIT_EVENT -> ProbeStep.INIT_EVENT
            ConnectionStage.OPEN_SESSION -> ProbeStep.SESSION
        }
        when (status) {
            StageStatus.STARTED -> step(
                step, StepStatus.RUNNING,
                if (stage == ConnectionStage.INIT_COMMAND) "If the camera asks, confirm the connection on it" else null,
            )
            StageStatus.SUCCEEDED -> step(step, StepStatus.OK)
            StageStatus.FAILED -> step(step, StepStatus.FAILED, err?.message)
        }
    }

    private fun step(step: ProbeStep, status: StepStatus, detail: String? = null) {
        _state.update { s -> s.copy(steps = s.steps.map { if (it.step == step) it.copy(status = status, detail = detail) else it }) }
        refreshLog()
    }

    private fun failRunning(message: String) {
        _state.update { s ->
            s.copy(steps = s.steps.map { if (it.status == StepStatus.RUNNING) it.copy(status = StepStatus.FAILED, detail = message) else it })
        }
        refreshLog()
    }

    private fun hintFor(e: Throwable): String? = when (e) {
        is com.githin.nikontransfer.connectivity.WifiJoinException -> e.message
        is PtpException.Timeout -> if (e.stage == ConnectionStage.INIT_COMMAND) {
            "The camera accepted the connection but never answered the handshake. Look for a prompt on the camera screen, " +
                "or try a longer handshake timeout."
        } else {
            "No answer from the camera. Check the camera IP (usually 192.168.1.1) and that the camera's Wi-Fi screen is still active."
        }
        is PtpException.ConnectFailed ->
            "Couldn't reach the camera's PTP/IP port. Check the camera IP, and that the camera is in Wi-Fi connection mode."
        is PtpException.InitRejected ->
            "The camera refused this phone. It may require pairing (SnapBridge) for this mode. Please share the log."
        is PtpException.ConnectionLost ->
            "The camera closed the connection during the handshake. Please share the log: it shows exactly where."
        is PtpException -> "Please share the log."
        else -> null
    }

    private fun note(message: String, direction: Direction = Direction.INFO) {
        logger.log(LogEntry(Instant.now(), (System.nanoTime() - startNanos) / 1_000_000, "app", direction, null, null, message))
        refreshLog()
    }

    private fun refreshLog() {
        val entries = logger.snapshot()
        _state.update {
            it.copy(logLineCount = entries.size, logTail = entries.takeLast(150).joinToString("\n") { e -> e.toText() })
        }
    }

    init {
        // Packet-level entries are logged from the client's own threads; refresh the tail as they arrive.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(500)
                if (_state.value.running) refreshLog()
            }
        }
    }
}
