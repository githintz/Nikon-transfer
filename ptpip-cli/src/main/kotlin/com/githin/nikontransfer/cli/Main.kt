package com.githin.nikontransfer.cli

import com.githin.nikontransfer.ptpip.ClientIdentity
import com.githin.nikontransfer.ptpip.ConnectionStage
import com.githin.nikontransfer.ptpip.PtpException
import com.githin.nikontransfer.ptpip.PtpIpClient
import com.githin.nikontransfer.ptpip.PtpIpConfig
import com.githin.nikontransfer.ptpip.StageStatus
import com.githin.nikontransfer.ptpip.ip.Guid
import com.githin.nikontransfer.ptpip.ip.PTPIP_DEFAULT_PORT
import com.githin.nikontransfer.ptpip.log.CompositeLogger
import com.githin.nikontransfer.ptpip.log.ProtocolLogger
import com.githin.nikontransfer.ptpip.log.WriterLogger
import com.githin.nikontransfer.ptpip.ptp.EventCode
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.PrintWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

private const val USAGE = """shutterlink-cli: talk PTP/IP to a camera from your laptop.

Usage: shutterlink-cli <command> <camera-ip> [options]

Commands:
  probe <ip>     Handshake, open a session, dump GetDeviceInfo, close.
  events <ip>    Connect and print events from the camera until Ctrl+C.
  ls <ip>        (Milestone 2) List storages and objects.
  get <ip> <h>   (Milestone 2) Download an object by handle.

Options:
  --port N          PTP/IP port (default $PTPIP_DEFAULT_PORT)
  --name NAME       Friendly name shown on the camera (default "Shutterlink CLI")
  --guid GUID       Override the client GUID (default: generated once, saved in
                    ~/.config/shutterlink/cli-guid)
  --log FILE        Protocol log path (default: ptpip-logs/<command>-<time>.log)
  --json            Write the log file as JSON lines instead of text
  --hex             Include the first 64 bytes of every packet in the log
  --verbose, -v     Also print the protocol log to the terminal
  --init-timeout S  Seconds to wait for the camera to accept us (default 60;
                    confirm the connection on the camera if it asks)
  --keepalive S     Send a PTP/IP probe every S seconds (default off)
"""

private class Options(
    val command: String,
    val host: String,
    val extra: List<String>,
    val port: Int,
    val name: String,
    val guid: Guid?,
    val logFile: File?,
    val json: Boolean,
    val hex: Boolean,
    val verbose: Boolean,
    val initTimeoutS: Int,
    val keepaliveS: Int,
)

private fun parse(args: Array<String>): Options {
    val positional = mutableListOf<String>()
    var port = PTPIP_DEFAULT_PORT
    var name = "Shutterlink CLI"
    var guid: Guid? = null
    var log: File? = null
    var json = false
    var hex = false
    var verbose = false
    var initTimeout = 60
    var keepalive = 0
    var i = 0
    fun value(): String = args.getOrNull(++i) ?: fail("Missing value for ${args[i - 1]}")
    while (i < args.size) {
        when (val a = args[i]) {
            "--port" -> port = value().toInt()
            "--name" -> name = value()
            "--guid" -> guid = Guid.parse(value())
            "--log" -> log = File(value())
            "--json" -> json = true
            "--hex" -> hex = true
            "--verbose", "-v" -> verbose = true
            "--init-timeout" -> initTimeout = value().toInt()
            "--keepalive" -> keepalive = value().toInt()
            "--help", "-h" -> { print(USAGE); exitProcess(0) }
            else -> if (a.startsWith("--")) fail("Unknown option $a") else positional += a
        }
        i++
    }
    if (positional.size < 2) fail("Need a command and a camera IP")
    return Options(
        positional[0], positional[1], positional.drop(2), port, name, guid, log, json, hex, verbose,
        initTimeout, keepalive,
    )
}

private fun fail(msg: String): Nothing {
    System.err.println("error: $msg\n")
    System.err.print(USAGE)
    exitProcess(2)
}

/** The GUID is generated once and reused, so the camera recognizes this laptop next time. */
private fun persistentGuid(): Guid {
    val base = System.getenv("XDG_CONFIG_HOME")?.let(::File) ?: File(System.getProperty("user.home"), ".config")
    val f = File(base, "shutterlink/cli-guid")
    runCatching { return Guid.parse(f.readText()) }
    val g = Guid.random()
    runCatching {
        f.parentFile.mkdirs()
        f.writeText(g.toString())
    }
    return g
}

fun main(args: Array<String>) {
    if (args.isEmpty()) { print(USAGE); exitProcess(2) }
    val o = parse(args)

    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    val logFile = o.logFile ?: File("ptpip-logs/${o.command}-$stamp.${if (o.json) "jsonl" else "log"}")
    logFile.absoluteFile.parentFile?.mkdirs()
    val fileLogger = WriterLogger(logFile.bufferedWriter(), json = o.json, captureHex = o.hex)
    val loggers = mutableListOf<ProtocolLogger>(fileLogger)
    if (o.verbose) loggers += WriterLogger(PrintWriter(System.err, true), captureHex = o.hex)
    val logger = CompositeLogger(loggers)

    val identity = ClientIdentity(o.guid ?: persistentGuid(), o.name)
    val config = PtpIpConfig(
        host = o.host, port = o.port, identity = identity,
        initTimeoutMs = o.initTimeoutS * 1000,
        keepaliveIntervalMs = o.keepaliveS * 1000L,
    )

    val code = runBlocking {
        when (o.command) {
            "probe" -> probe(config, logger)
            "events" -> events(config, logger)
            "ls", "get" -> {
                System.err.println("'${o.command}' arrives in Milestone 2. Try 'probe' for now.")
                2
            }
            else -> fail("Unknown command ${o.command}")
        }
    }
    println("\nProtocol log: ${logFile.absolutePath}")
    exitProcess(code)
}

private fun stagePrinter(): (ConnectionStage, StageStatus, Throwable?) -> Unit = { stage, status, err ->
    when (status) {
        StageStatus.STARTED -> {
            print("  [ .. ] ${stage.label}")
            if (stage == ConnectionStage.INIT_COMMAND) print("  (if the camera asks, confirm the connection on it)")
            println()
        }
        StageStatus.SUCCEEDED -> println("  [ OK ] ${stage.label}")
        StageStatus.FAILED -> println("  [FAIL] ${stage.label}: ${err?.message}")
    }
}

private suspend fun connectAndOpen(client: PtpIpClient) {
    val info = client.connect(stagePrinter())
    println("  Camera: \"${info.cameraName}\" guid=${info.cameraGuid} connection#${info.connectionNumber}")
    println("  [ .. ] ${ConnectionStage.OPEN_SESSION.label}")
    try {
        client.openSession()
    } catch (e: PtpException) {
        println("  [FAIL] ${ConnectionStage.OPEN_SESSION.label}: ${e.message}")
        throw e
    }
    println("  [ OK ] ${ConnectionStage.OPEN_SESSION.label}")
}

private suspend fun probe(config: PtpIpConfig, logger: ProtocolLogger): Int {
    println("Probing ${config.host}:${config.port} as \"${config.identity.friendlyName}\" (guid ${config.identity.guid})")
    val client = PtpIpClient(config, logger = logger)
    return try {
        connectAndOpen(client)
        val di = client.getDeviceInfo()
        println("\n=== DeviceInfo ===")
        print(di.describe())
        client.disconnect()
        println("\nProbe OK.")
        0
    } catch (e: PtpException) {
        client.close()
        println("\nProbe FAILED: ${e.message}")
        hint(e)?.let { println("Hint: $it") }
        if (e is PtpException.PortClosed) diagnose(config.host, logger)
        1
    }
}

/** After a refusal: which ports does the camera answer, and what does it advertise over mDNS? */
private suspend fun diagnose(host: String, logger: ProtocolLogger) {
    fun note(m: String) {
        println("  $m")
        if (logger.enabled) {
            logger.log(com.githin.nikontransfer.ptpip.log.LogEntry(java.time.Instant.now(), 0, "cli",
                com.githin.nikontransfer.ptpip.log.Direction.INFO, null, null, m))
        }
    }
    println("\nDiagnostics:")
    val ports = com.githin.nikontransfer.ptpip.diagnostics.PortSweep.sweep(
        com.githin.nikontransfer.ptpip.transport.SocketProvider.DEFAULT, host)
    note("Port sweep on $host: ${ports.joinToString(" ")}")
    com.githin.nikontransfer.ptpip.diagnostics.Mdns.query(
        com.githin.nikontransfer.ptpip.transport.SocketProvider.DEFAULT, directTo = host) { note(it) }
}

private suspend fun events(config: PtpIpConfig, logger: ProtocolLogger): Int {
    val client = PtpIpClient(config, logger = logger)
    return try {
        connectAndOpen(client)
        println("\nListening for events (Ctrl+C to stop). Take a picture on the camera.")
        Runtime.getRuntime().addShutdownHook(Thread { client.close() })
        client.events.collect { ev ->
            val t = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS"))
            println("$t  ${EventCode.name(ev.code)}  params=${ev.params.joinToString { "0x%X".format(it) }}  (${ev.source})")
        }
        0
    } catch (e: PtpException) {
        client.close()
        println("\nFAILED: ${e.message}")
        hint(e)?.let { println("Hint: $it") }
        1
    }
}

private fun hint(e: PtpException): String? = when (e) {
    is PtpException.PortClosed ->
        "Camera reachable but not accepting PTP/IP connections. On the Z8 use Network -> Connect to computer " +
            "(Wi-Fi access point mode), not 'Connect to smart device' (SnapBridge)."
    is PtpException.ConnectFailed, is PtpException.Timeout ->
        if ((e as? PtpException.Timeout)?.stage == ConnectionStage.INIT_COMMAND) {
            "The camera accepted TCP but never answered the handshake. Check the camera screen for a " +
                "confirmation prompt, or try again with a longer --init-timeout."
        } else {
            "Is the laptop connected to the camera's Wi-Fi? On the Z8 the camera is usually 192.168.1.1. " +
                "Check with: ping <ip>  and  nc -vz <ip> 15740"
        }
    is PtpException.InitRejected ->
        "The camera refused this client. It may need pairing first, or it only accepts clients it already knows."
    is PtpException.ConnectionLost ->
        "The camera closed the connection. Please send the protocol log: it shows exactly which step it rejected."
    else -> null
}
