package com.githin.nikontransfer.ptpip.ip

import com.githin.nikontransfer.ptpip.codec.ByteReader
import com.githin.nikontransfer.ptpip.codec.MalformedDataException
import com.githin.nikontransfer.ptpip.codec.toHex
import com.githin.nikontransfer.ptpip.log.Direction
import com.githin.nikontransfer.ptpip.log.LogEntry
import com.githin.nikontransfer.ptpip.log.ProtocolLogger
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.net.Socket
import java.time.Instant

/** Header of a PTP/IP packet: total length (header included) and type code. */
data class PacketHeader(val length: Long, val typeCode: Int) {
    val bodyLength: Long get() = length - PTPIP_HEADER_SIZE
    val type: PacketType? get() = PacketType.of(typeCode)
}

/**
 * One TCP connection that carries PTP/IP packets. Used by both the client and the fake camera.
 *
 * Reads are not thread-safe (one reader per channel). Writes are serialized.
 *
 * Data and EndData packets can be very large (a camera may send a whole multi-GB video as one
 * Data packet), so they can be streamed with [readHeader] + [streamDataPayload] instead of
 * being buffered by [readPacket].
 */
class PtpIpChannel(
    val name: String,
    val socket: Socket,
    private val logger: ProtocolLogger,
    private val startNanos: Long = System.nanoTime(),
) : Closeable {
    private val input: InputStream = BufferedInputStream(socket.getInputStream(), 256 * 1024)
    private val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
    private val writeLock = Any()
    private val headerBuf = ByteArray(PTPIP_HEADER_SIZE)

    @Volatile
    var closed = false
        private set

    fun send(packet: PtpIpPacket) {
        val bytes = packet.encode()
        synchronized(writeLock) {
            output.write(bytes)
            output.flush()
        }
        log(Direction.TX, packet.type.name, bytes.size.toLong(), packet.summary(), bytes)
    }

    /** Writes a Data/EndData packet without building the payload into a separate array first. */
    fun sendData(end: Boolean, transactionId: Long, payload: ByteArray, offset: Int, length: Int) {
        val type = if (end) PacketType.END_DATA else PacketType.DATA
        val total = PTPIP_HEADER_SIZE + 4 + length
        val head = com.githin.nikontransfer.ptpip.codec.ByteWriter(12)
            .u32(total).u32(type.code).u32(transactionId).toByteArray()
        synchronized(writeLock) {
            output.write(head)
            output.write(payload, offset, length)
            output.flush()
        }
        if (logger.enabled) {
            log(Direction.TX, type.name, total.toLong(), "${if (end) "EndData" else "Data"}(tid=$transactionId, $length bytes)", head)
        }
    }

    /** Blocks until a full header arrives. Throws [EOFException] on a clean close. */
    fun readHeader(): PacketHeader {
        readFully(headerBuf, 0, PTPIP_HEADER_SIZE)
        val r = ByteReader(headerBuf)
        val len = r.u32()
        val type = r.u32().toInt()
        if (len < PTPIP_HEADER_SIZE) throw MalformedDataException("PTP/IP packet length $len is shorter than its header")
        return PacketHeader(len, type)
    }

    fun readBody(header: PacketHeader, maxBody: Int = MAX_CONTROL_BODY): ByteArray {
        if (header.bodyLength > maxBody) {
            throw MalformedDataException("Packet type ${header.typeCode} body ${header.bodyLength} exceeds limit $maxBody")
        }
        val body = ByteArray(header.bodyLength.toInt())
        readFully(body, 0, body.size)
        return body
    }

    /** Reads one whole packet into memory and decodes it. */
    fun readPacket(maxBody: Int = MAX_CONTROL_BODY): PtpIpPacket {
        val h = readHeader()
        val body = readBody(h, maxBody)
        val p = PtpIpPacket.decode(h.typeCode, body)
        logRx(h, p.summary(), body)
        return p
    }

    /**
     * After [readHeader] returned a Data/EndData header: reads the transaction ID, then
     * streams the payload to [sink] in pieces of at most [bufferSize] bytes.
     * @return the transaction ID.
     */
    fun streamDataPayload(
        header: PacketHeader,
        bufferSize: Int = 256 * 1024,
        sink: (buf: ByteArray, len: Int) -> Unit,
    ): Long {
        if (header.bodyLength < 4) throw MalformedDataException("Data packet too short")
        val tidBuf = ByteArray(4)
        readFully(tidBuf, 0, 4)
        val tid = ByteReader(tidBuf).u32()
        var remaining = header.bodyLength - 4
        if (logger.enabled) {
            logRx(header, "${header.type?.name ?: header.typeCode}(tid=$tid, $remaining bytes)", null)
        }
        val buf = ByteArray(minOf(bufferSize.toLong(), maxOf(remaining, 1L)).toInt())
        while (remaining > 0) {
            val n = minOf(buf.size.toLong(), remaining).toInt()
            readFully(buf, 0, n)
            sink(buf, n)
            remaining -= n
        }
        return tid
    }

    /** Logs a received packet whose body the caller decoded itself. */
    fun logRx(header: PacketHeader, summary: String, body: ByteArray?) {
        log(Direction.RX, header.type?.name ?: "TYPE_${header.typeCode}", header.length, summary, body)
    }

    fun note(message: String, direction: Direction = Direction.INFO) {
        if (logger.enabled) log(direction, null, null, message, null)
    }

    private fun readFully(buf: ByteArray, off: Int, len: Int) {
        var read = 0
        while (read < len) {
            val n = input.read(buf, off + read, len - read)
            if (n < 0) throw EOFException("$name channel closed by peer after $read of $len bytes")
            read += n
        }
    }

    private fun log(dir: Direction, type: String?, length: Long?, message: String, bytes: ByteArray?) {
        if (!logger.enabled) return
        logger.log(
            LogEntry(
                timestamp = Instant.now(),
                elapsedMs = (System.nanoTime() - startNanos) / 1_000_000,
                channel = name,
                direction = dir,
                packetType = type,
                length = length,
                message = message,
                hex = if (bytes != null && (logger.captureHex || type in ALWAYS_HEX)) bytes.toHex(64) else null,
            ),
        )
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }

    companion object {
        /** Control packets are tiny; anything bigger than this is not a control packet. */
        const val MAX_CONTROL_BODY = 16 * 1024 * 1024

        /** Handshake packets are rare and the most useful to see byte-for-byte. */
        private val ALWAYS_HEX = setOf(
            "INIT_COMMAND_REQUEST", "INIT_COMMAND_ACK", "INIT_EVENT_REQUEST", "INIT_EVENT_ACK", "INIT_FAIL",
        )
    }
}
