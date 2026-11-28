package com.githin.nikontransfer.ptpip.log

import java.io.Writer
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque

enum class Direction { TX, RX, INFO, ERROR }

/**
 * One line of the raw protocol log.
 *
 * @param channel "cmd", "evt" or "-" for connection-level notes.
 * @param elapsedMs time since the connection attempt started.
 * @param durationMs for responses, how long the transaction took.
 * @param hex optional leading bytes of the packet, when hex capture is on.
 */
data class LogEntry(
    val timestamp: Instant,
    val elapsedMs: Long,
    val channel: String,
    val direction: Direction,
    val packetType: String?,
    val length: Long?,
    val message: String,
    val durationMs: Long? = null,
    val hex: String? = null,
) {
    fun toText(): String = buildString {
        append(TIME.format(timestamp))
        append(" +%7dms ".format(elapsedMs))
        append("%-3s %-5s ".format(channel, direction.name))
        append(message)
        if (this@LogEntry.length != null) append(" [len=${this@LogEntry.length}]")
        if (durationMs != null) append(" (${durationMs}ms)")
        if (hex != null) append("\n        ").append(hex)
    }

    fun toJson(): String = buildString {
        append('{')
        append("\"ts\":\"").append(timestamp).append('"')
        append(",\"elapsedMs\":").append(elapsedMs)
        append(",\"ch\":\"").append(channel).append('"')
        append(",\"dir\":\"").append(direction.name).append('"')
        if (packetType != null) append(",\"type\":\"").append(packetType).append('"')
        if (this@LogEntry.length != null) append(",\"len\":").append(this@LogEntry.length)
        if (durationMs != null) append(",\"durMs\":").append(durationMs)
        append(",\"msg\":\"").append(escape(message)).append('"')
        if (hex != null) append(",\"hex\":\"").append(hex).append('"')
        append('}')
    }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC)
        fun escape(s: String) = buildString {
            for (c in s) when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
    }
}

/** Sink for protocol log entries. Implementations must be thread-safe. */
interface ProtocolLogger {
    /** Whether logging is on. Callers skip building entries when this is false. */
    val enabled: Boolean

    /** Include the first bytes of each packet as hex. Off by default: it is verbose. */
    val captureHex: Boolean get() = false

    fun log(entry: LogEntry)

    companion object {
        val NONE: ProtocolLogger = object : ProtocolLogger {
            override val enabled = false
            override fun log(entry: LogEntry) {}
        }
    }
}

/** Fans out to several loggers. */
class CompositeLogger(private val loggers: List<ProtocolLogger>) : ProtocolLogger {
    override val enabled get() = loggers.any { it.enabled }
    override val captureHex get() = loggers.any { it.captureHex }
    override fun log(entry: LogEntry) = loggers.forEach { if (it.enabled) it.log(entry) }
}

/** Writes each entry as text or JSON lines; flushes after every entry so a crash loses nothing. */
class WriterLogger(
    private val writer: Writer,
    private val json: Boolean = false,
    override val captureHex: Boolean = false,
) : ProtocolLogger {
    override val enabled = true

    @Synchronized
    override fun log(entry: LogEntry) {
        writer.write(if (json) entry.toJson() else entry.toText())
        writer.write("\n")
        writer.flush()
    }
}

/**
 * Bounded in-memory log, for the app's Diagnostics screen. Turn it on and off at runtime
 * with [enabled].
 */
class RingBufferLogger(
    private val capacity: Int = 5_000,
    @Volatile override var enabled: Boolean = true,
    @Volatile override var captureHex: Boolean = false,
) : ProtocolLogger {
    private val buffer = ArrayDeque<LogEntry>(capacity)

    @Synchronized
    override fun log(entry: LogEntry) {
        if (buffer.size == capacity) buffer.removeFirst()
        buffer.addLast(entry)
    }

    @Synchronized
    fun snapshot(): List<LogEntry> = buffer.toList()

    @Synchronized
    fun clear() = buffer.clear()

    fun exportText(): String = snapshot().joinToString("\n") { it.toText() }
    fun exportJsonLines(): String = snapshot().joinToString("\n") { it.toJson() }
}
