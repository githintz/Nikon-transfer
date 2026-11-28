package com.githin.nikontransfer.fakecamera

import com.githin.nikontransfer.ptpip.ip.PTPIP_DEFAULT_PORT
import com.githin.nikontransfer.ptpip.log.WriterLogger
import java.io.PrintWriter
import java.net.InetAddress

/**
 * Runs the fake camera standalone, e.g. to try the CLI without a real camera:
 *
 *     ./gradlew :fake-camera:run --args="--port 15740 --verbose"
 *     ./gradlew :ptpip-cli:run --args="probe 127.0.0.1"
 */
fun main(args: Array<String>) {
    var port = PTPIP_DEFAULT_PORT
    var bind = "127.0.0.1"
    var verbose = false
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--port" -> port = args[++i].toInt()
            "--bind" -> bind = args[++i]
            "--verbose", "-v" -> verbose = true
            "--help", "-h" -> {
                println("Usage: fake-camera [--port N] [--bind ADDR] [--verbose]")
                return
            }
            else -> error("Unknown argument ${args[i]}")
        }
        i++
    }
    val logger = if (verbose) WriterLogger(PrintWriter(System.out, true)) else com.githin.nikontransfer.ptpip.log.ProtocolLogger.NONE
    val cam = FakeCamera(FakeCameraConfig(port = port, bindAddress = InetAddress.getByName(bind), logger = logger))
    println("Fake camera \"${cam.config.friendlyName}\" listening on $bind:${cam.port}. Ctrl+C to stop.")
    Runtime.getRuntime().addShutdownHook(Thread { cam.close() })
    Thread.currentThread().join()
}
