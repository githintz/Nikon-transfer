package com.githin.nikontransfer.probe

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.githin.nikontransfer.BuildConfig
import com.githin.nikontransfer.connectivity.CameraNetworkLease
import com.githin.nikontransfer.connectivity.CameraNetworkManager
import com.githin.nikontransfer.connectivity.NetworkSocketProvider
import com.githin.nikontransfer.connectivity.WifiJoinException
import com.githin.nikontransfer.ptpip.ClientIdentity
import com.githin.nikontransfer.ptpip.ConnectionStage
import com.githin.nikontransfer.ptpip.PtpException
import com.githin.nikontransfer.ptpip.PtpIpClient
import com.githin.nikontransfer.ptpip.PtpIpConfig
import com.githin.nikontransfer.ptpip.StageStatus
import com.githin.nikontransfer.ptpip.diagnostics.Mdns
import com.githin.nikontransfer.ptpip.diagnostics.PortState
import com.githin.nikontransfer.ptpip.diagnostics.PortSweep
import com.githin.nikontransfer.ptpip.log.Direction
import com.githin.nikontransfer.ptpip.log.LogEntry
import com.githin.nikontransfer.ptpip.log.RingBufferLogger
import com.githin.nikontransfer.ptpip.transport.SocketProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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
    DIAGNOSTICS("Network diagnostics (ports, mDNS)"),
}

data class StepState(val step: ProbeStep, val status: StepStatus = StepStatus.PENDING, val detail: String? = null)

/** What the error card offers besides sharing the log. */
enum class FailureAction { NONE, EDIT_PROFILE }

data class ProbeUiState(
    val settings: ProbeSettings,
    val steps: List<StepState> = ProbeStep.entries.map { StepState(it) },
    val running: Boolean = false,
    val outcome: String? = null,
    val succeeded: Boolean? = null,
    val deviceInfo: String? = null,
    val hint: String? = null,
    val failureAction: FailureAction = FailureAction.NONE,
    val diagnostics: String? = null,
    val logLineCount: Int = 0,
    val logTail: String = "",
    val nearbySsids: List<String>? = null,
    val scanning: Boolean = false,
)

private class WifiLostException : Exception("Camera Wi-Fi was lost (Android reported the network gone)")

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
        logger.captureHex = _state.value.settings.hexAllPackets
    }

    fun cancel() {
        job?.cancel()
    }

    fun clearLog() {
        logger.clear()
        refreshLog()
    }

    fun scanNearby() {
        if (_state.value.scanning) return
        _state.update { it.copy(scanning = true) }
        viewModelScope.launch {
            val list = runCatching { net.nearbySsids() }.getOrDefault(emptyList())
            note("Nearby networks: ${list.joinToString()}")
            _state.update { it.copy(scanning = false, nearbySsids = list) }
        }
    }

    fun dismissNearby() = _state.update { it.copy(nearbySsids = null) }

    /** Header written at the top of exported logs, so the reader knows what produced them. */
    fun logHeader(): String {
        val s = _state.value.settings
        return buildString {
            appendLine("Shutterlink ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) protocol log")
            appendLine("Exported: ${Instant.now()}")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Mode: ${s.mode}, profile type: ${s.profileType.label}")
            appendLine("SSID: \"${s.ssid}\", security: ${s.security}, camera IP: ${s.cameraIp.ifBlank { "auto" }}")
            appendLine("Client GUID: ${prefs.clientGuid()}")
            _state.value.outcome?.let { appendLine("Last result: $it") }
            _state.value.diagnostics?.let { appendLine("Diagnostics: ${it.replace("\n", " | ")}") }
            if (s.testerNote.isNotBlank()) {
                appendLine("Tester note:")
                s.testerNote.lines().forEach { appendLine("  $it") }
            }
            appendLine("-".repeat(72))
        }
    }

    fun run() {
        if (job?.isActive == true) return
        val settings = _state.value.settings
        logger.captureHex = settings.hexAllPackets
        _state.update {
            it.copy(
                steps = ProbeStep.entries.map { s -> StepState(s) }, running = true, outcome = null, succeeded = null,
                deviceInfo = null, hint = null, failureAction = FailureAction.NONE, diagnostics = null,
            )
        }
        note("===== Probe started (${BuildConfig.VERSION_NAME}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, " +
            "profile ${settings.profileType.label}) =====")
        job = viewModelScope.launch {
            var lease: CameraNetworkLease? = null
            var client: PtpIpClient? = null
            var watcher: Job? = null
            var wifiLost = false
            var sockets: SocketProvider? = null
            var host: String? = null
            var failure: Throwable? = null
            val wifiLock = runCatching { net.acquireWifiLock("shutterlink:probe") }.getOrNull()
            try {
                // 1. Wi-Fi
                val network = when (settings.mode) {
                    ProbeMode.JOIN_CAMERA_WIFI -> {
                        require(settings.ssid.isNotBlank()) { "Enter the camera's Wi-Fi name (SSID) first." }
                        step(ProbeStep.WIFI, StepStatus.RUNNING, "Tap Connect if Android asks")
                        val l = net.joinCameraAccessPoint(settings.ssid, settings.password, settings.security) { note(it) }
                        lease = l
                        step(ProbeStep.WIFI, StepStatus.OK, "Joined \"${settings.ssid}\"")
                        // Only an actual loss of the network aborts; capability changes are ignored.
                        val probeJob = coroutineContext[Job]
                        watcher = launch {
                            l.lost.first { it }
                            wifiLost = true
                            note("Wi-Fi lost during probe: aborting", Direction.ERROR)
                            probeJob?.cancel()
                        }
                        l.network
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
                val h = settings.cameraIp.trim().ifBlank { details?.cameraAddressGuess ?: "192.168.1.1" }
                host = h
                val sp = lease?.socketProvider ?: NetworkSocketProvider(network)
                sockets = sp
                step(
                    ProbeStep.BIND, StepStatus.OK,
                    "Phone ${details?.addresses?.firstOrNull { '.' in it } ?: "?"} → camera $h" +
                        if (details?.hasInternet == false) " (no internet: expected)" else "",
                )

                // 3-6. PTP/IP handshake
                val identity = ClientIdentity(prefs.clientGuid(), "Shutterlink (${Build.MODEL})")
                note("Init Command Request will carry guid=${identity.guid} name=\"${identity.friendlyName}\" version=1.0")
                val c = PtpIpClient(
                    PtpIpConfig(host = h, identity = identity, initTimeoutMs = settings.initTimeoutSeconds * 1000),
                    sockets = sp,
                    logger = logger,
                )
                client = c
                val info = c.connect { stage, status, err -> onStage(stage, status, err) }
                note("Init Command Ack: connection#=${info.connectionNumber} camera guid=${info.cameraGuid} " +
                    "camera name=\"${info.cameraName}\" version=${info.protocolVersion ushr 16}.${info.protocolVersion and 0xFFFF}")

                // 7. Session
                step(ProbeStep.SESSION, StepStatus.RUNNING)
                c.openSession()
                step(ProbeStep.SESSION, StepStatus.OK)

                // 8. DeviceInfo
                step(ProbeStep.DEVICE_INFO, StepStatus.RUNNING)
                val di = c.getDeviceInfo()
                step(ProbeStep.DEVICE_INFO, StepStatus.OK, "${di.manufacturer} ${di.model} ${di.deviceVersion}")
                note("DeviceInfo:\n" + di.describe())
                _state.update {
                    it.copy(deviceInfo = di.describe(), succeeded = true, outcome = "Probe OK: ${di.model} (${di.deviceVersion})")
                }
                c.disconnect()
                client = null
            } catch (e: CancellationException) {
                val why = if (wifiLost) "Camera Wi-Fi lost" else "Cancelled"
                failRunning(why)
                _state.update {
                    it.copy(
                        succeeded = false, outcome = why,
                        hint = if (wifiLost) "The camera's Wi-Fi went away (camera asleep, Wi-Fi screen closed, or out of range)." else null,
                    )
                }
                if (!wifiLost) throw e
            } catch (e: Throwable) {
                failure = e
                note("FAILED: ${e.javaClass.simpleName}: ${e.message}", Direction.ERROR)
                failRunning(e.message ?: e.javaClass.simpleName)
                _state.update {
                    it.copy(
                        succeeded = false, outcome = outcomeFor(e, settings), hint = hintFor(e, settings),
                        failureAction = if (e is WifiJoinException || e is PtpException.PortClosed) {
                            FailureAction.EDIT_PROFILE
                        } else {
                            FailureAction.NONE
                        },
                    )
                }
            } finally {
                watcher?.cancel()
                client?.close()
                // 9. Diagnostics: whenever we got onto the network and the probe didn't fully succeed,
                // and also after a success (cheap, and shows what the camera advertises).
                val sp = sockets
                val h = host
                val finishedOnItsOwn = failure != null || _state.value.succeeded == true // not user-cancelled
                if (sp != null && h != null && !wifiLost && finishedOnItsOwn) {
                    withContext(NonCancellable) {
                        runCatching { runDiagnostics(sp, h, sweepPorts = failure is PtpException.PortClosed) }
                            .onFailure { note("Diagnostics failed: ${it.message}", Direction.ERROR) }
                    }
                }
                withContext(NonCancellable) {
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

    private suspend fun runDiagnostics(sockets: SocketProvider, host: String, sweepPorts: Boolean) {
        step(ProbeStep.DIAGNOSTICS, StepStatus.RUNNING, if (sweepPorts) "Port sweep + mDNS…" else "mDNS…")
        val summary = mutableListOf<String>()
        if (sweepPorts) {
            val ports = PortSweep.sweep(sockets, host)
            note("Port sweep on $host: ${ports.joinToString(" ")}")
            val open = ports.filter { it.state == PortState.OPEN }.map { it.port }
            summary += "open TCP ports: " + (open.joinToString().ifEmpty { "none" })
        }
        val responses = Mdns.query(sockets, directTo = host) { note(it) }
        summary += if (responses.isEmpty()) {
            "mDNS: no answers"
        } else {
            val services = responses.flatMap { r -> r.records.filter { it.type == Mdns.TYPE_PTR || it.type == Mdns.TYPE_SRV } }
                .map { it.data }.distinct()
            "mDNS: " + services.joinToString().ifEmpty { "${responses.size} response(s)" }
        }
        val text = summary.joinToString("\n")
        _state.update { it.copy(diagnostics = text) }
        step(ProbeStep.DIAGNOSTICS, StepStatus.OK, text)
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

    private fun outcomeFor(e: Throwable, s: ProbeSettings): String = when (e) {
        is PtpException.PortClosed -> "PortClosed: camera reachable but not accepting PTP/IP connections"
        is WifiJoinException -> "Wi-Fi join failed for \"${e.ssid}\""
        else -> "Probe failed: ${e.message}"
    }

    private fun hintFor(e: Throwable, s: ProbeSettings): String? = when (e) {
        is WifiJoinException -> buildString {
            append("Tried to join \"${e.ssid}\" (${s.security}). ")
            if (e.elapsedMs < 1_000) append("Android rejected the request instantly, even after a retry. Try again in a few seconds. ")
            append("If you switched the camera to \"Connect to computer\" mode, it broadcasts a different network name. ")
            append("Edit this camera profile with the SSID/password shown on the camera.")
        }
        is PtpException.PortClosed ->
            "Camera reachable but not accepting PTP/IP connections. On the Z8 use Network → Connect to computer " +
                "(Wi-Fi access point mode), not \"Connect to smart device\" (SnapBridge)." +
                if (s.profileType == CameraProfileType.SMART_DEVICE) " This profile is marked as a SnapBridge network." else ""
        is PtpException.HostUnreachable ->
            "The camera's address isn't reachable on this network. Check the camera IP (leave blank to auto-detect)."
        is PtpException.Timeout -> if (e.stage == ConnectionStage.INIT_COMMAND) {
            "The camera accepted TCP but never answered the handshake. Look for a prompt on the camera screen (note it " +
                "in the tester note), or try a longer handshake timeout."
        } else {
            "No answer from the camera. Check the camera IP (usually 192.168.1.1) and that the camera's Wi-Fi is still on."
        }
        is PtpException.ConnectFailed -> "Couldn't reach the camera's PTP/IP port: ${e.cause?.message}"
        is PtpException.InitRejected ->
            "The camera refused this phone (Init Fail). It may require pairing first. Please share the log."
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
        logger.captureHex = _state.value.settings.hexAllPackets
        // Packet-level entries are logged from the client's own threads; refresh the tail as they arrive.
        viewModelScope.launch {
            while (true) {
                delay(500)
                if (_state.value.running) refreshLog()
            }
        }
    }
}
