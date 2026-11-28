package com.githin.nikontransfer.ptpip.ip

import com.githin.nikontransfer.ptpip.codec.ByteReader
import com.githin.nikontransfer.ptpip.codec.ByteWriter
import com.githin.nikontransfer.ptpip.codec.MalformedDataException
import com.githin.nikontransfer.ptpip.ptp.EventCode
import com.githin.nikontransfer.ptpip.ptp.OperationCode
import com.githin.nikontransfer.ptpip.ptp.ResponseCode
import java.util.UUID

/**
 * PTP/IP packet types (CIPA DC-005 "PTP-IP"). Numbering verified against libgphoto2
 * `ptpip-private.h`.
 *
 * Every packet starts with an 8-byte header: u32 total length (header included), then u32 type.
 */
enum class PacketType(val code: Int) {
    INIT_COMMAND_REQUEST(1),
    INIT_COMMAND_ACK(2),
    INIT_EVENT_REQUEST(3),
    INIT_EVENT_ACK(4),
    INIT_FAIL(5),
    OPERATION_REQUEST(6),
    OPERATION_RESPONSE(7),
    EVENT(8),
    START_DATA(9),
    DATA(10),
    CANCEL(11),
    END_DATA(12),
    PROBE_REQUEST(13),
    PROBE_RESPONSE(14);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: Int): PacketType? = byCode[code]
    }
}

const val PTPIP_HEADER_SIZE = 8
const val PTPIP_DEFAULT_PORT = 15740

/** PTP/IP protocol version 1.0, sent as u16 minor then u16 major (= u32 0x00010000). */
const val PTPIP_PROTOCOL_VERSION = 0x0001_0000L

/** Data phase field of an OperationRequest. */
object DataPhase {
    const val NO_DATA_OR_DATA_IN = 1
    const val DATA_OUT = 2
}

/** A 16-byte PTP/IP GUID. Persist it: Nikon cameras remember paired hosts by GUID. */
class Guid(bytes: ByteArray) {
    val bytes: ByteArray = bytes.copyOf()

    init {
        require(bytes.size == 16) { "GUID must be 16 bytes" }
    }

    override fun equals(other: Any?) = other is Guid && other.bytes.contentEquals(bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString(): String = bytes.joinToString(":") { "%02x".format(it.toInt() and 0xFF) }

    companion object {
        fun random(): Guid {
            val u = UUID.randomUUID()
            val w = ByteWriter(16).u64(u.mostSignificantBits).u64(u.leastSignificantBits)
            return Guid(w.toByteArray())
        }

        /** Parses `aa:bb:...` (16 bytes, colon-separated) or 32 hex digits. */
        fun parse(text: String): Guid {
            val hex = text.replace(":", "").replace("-", "").trim()
            require(hex.length == 32) { "GUID must be 16 bytes of hex" }
            return Guid(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() })
        }
    }
}

sealed class PtpIpPacket {
    abstract val type: PacketType

    /** Body bytes, i.e. everything after the 8-byte header. */
    abstract fun encodeBody(): ByteArray

    fun encode(): ByteArray {
        val body = encodeBody()
        return ByteWriter(PTPIP_HEADER_SIZE + body.size)
            .u32(PTPIP_HEADER_SIZE + body.size)
            .u32(type.code)
            .bytes(body)
            .toByteArray()
    }

    /** One-line summary for the protocol log. */
    abstract fun summary(): String

    data class InitCommandRequest(
        val guid: Guid,
        val friendlyName: String,
        val protocolVersion: Long = PTPIP_PROTOCOL_VERSION,
    ) : PtpIpPacket() {
        override val type get() = PacketType.INIT_COMMAND_REQUEST
        override fun encodeBody() = ByteWriter()
            .bytes(guid.bytes).nulTerminatedUtf16(friendlyName).u32(protocolVersion).toByteArray()
        override fun summary() = "InitCommandRequest(guid=$guid, name=\"$friendlyName\", ver=${versionString(protocolVersion)})"
    }

    data class InitCommandAck(
        val connectionNumber: Long,
        val guid: Guid,
        val friendlyName: String,
        val protocolVersion: Long = PTPIP_PROTOCOL_VERSION,
    ) : PtpIpPacket() {
        override val type get() = PacketType.INIT_COMMAND_ACK
        override fun encodeBody() = ByteWriter()
            .u32(connectionNumber).bytes(guid.bytes).nulTerminatedUtf16(friendlyName).u32(protocolVersion)
            .toByteArray()
        override fun summary() =
            "InitCommandAck(conn=$connectionNumber, guid=$guid, name=\"$friendlyName\", ver=${versionString(protocolVersion)})"
    }

    data class InitEventRequest(val connectionNumber: Long) : PtpIpPacket() {
        override val type get() = PacketType.INIT_EVENT_REQUEST
        override fun encodeBody() = ByteWriter().u32(connectionNumber).toByteArray()
        override fun summary() = "InitEventRequest(conn=$connectionNumber)"
    }

    data object InitEventAck : PtpIpPacket() {
        override val type get() = PacketType.INIT_EVENT_ACK
        override fun encodeBody() = ByteArray(0)
        override fun summary() = "InitEventAck"
    }

    data class InitFail(val reason: Long) : PtpIpPacket() {
        override val type get() = PacketType.INIT_FAIL
        override fun encodeBody() = ByteWriter().u32(reason).toByteArray()
        override fun summary() = "InitFail(reason=${InitFailReason.name(reason)})"
    }

    data class OperationRequest(
        val dataPhase: Int,
        val code: Int,
        val transactionId: Long,
        val params: List<Long> = emptyList(),
    ) : PtpIpPacket() {
        init {
            require(params.size <= 5) { "At most 5 operation parameters" }
        }
        override val type get() = PacketType.OPERATION_REQUEST
        override fun encodeBody() = ByteWriter()
            .u32(dataPhase).u16(code).u32(transactionId)
            .also { w -> params.forEach { w.u32(it) } }
            .toByteArray()
        override fun summary() = "OperationRequest(${OperationCode.name(code)}, tid=$transactionId${paramString(params)}, phase=$dataPhase)"
    }

    data class OperationResponse(
        val code: Int,
        val transactionId: Long,
        val params: List<Long> = emptyList(),
    ) : PtpIpPacket() {
        override val type get() = PacketType.OPERATION_RESPONSE
        override fun encodeBody() = ByteWriter()
            .u16(code).u32(transactionId).also { w -> params.forEach { w.u32(it) } }.toByteArray()
        override fun summary() = "OperationResponse(${ResponseCode.name(code)}, tid=$transactionId${paramString(params)})"
    }

    data class Event(
        val code: Int,
        val transactionId: Long,
        val params: List<Long> = emptyList(),
    ) : PtpIpPacket() {
        override val type get() = PacketType.EVENT
        override fun encodeBody() = ByteWriter()
            .u16(code).u32(transactionId).also { w -> params.forEach { w.u32(it) } }.toByteArray()
        override fun summary() = "Event(${EventCode.name(code)}, tid=$transactionId${paramString(params)})"
    }

    data class StartData(val transactionId: Long, val totalLength: Long) : PtpIpPacket() {
        override val type get() = PacketType.START_DATA
        override fun encodeBody() = ByteWriter().u32(transactionId).u64(totalLength).toByteArray()
        override fun summary() = "StartData(tid=$transactionId, total=$totalLength)"

        /** Some devices send 0xFFFFFFFF_FFFFFFFF when they don't know the length up front. */
        val isLengthUnknown: Boolean get() = totalLength == -1L
    }

    class Data(val transactionId: Long, val payload: ByteArray) : PtpIpPacket() {
        override val type get() = PacketType.DATA
        override fun encodeBody() = ByteWriter(4 + payload.size).u32(transactionId).bytes(payload).toByteArray()
        override fun summary() = "Data(tid=$transactionId, ${payload.size} bytes)"
    }

    class EndData(val transactionId: Long, val payload: ByteArray) : PtpIpPacket() {
        override val type get() = PacketType.END_DATA
        override fun encodeBody() = ByteWriter(4 + payload.size).u32(transactionId).bytes(payload).toByteArray()
        override fun summary() = "EndData(tid=$transactionId, ${payload.size} bytes)"
    }

    data class Cancel(val transactionId: Long) : PtpIpPacket() {
        override val type get() = PacketType.CANCEL
        override fun encodeBody() = ByteWriter().u32(transactionId).toByteArray()
        override fun summary() = "Cancel(tid=$transactionId)"
    }

    data object ProbeRequest : PtpIpPacket() {
        override val type get() = PacketType.PROBE_REQUEST
        override fun encodeBody() = ByteArray(0)
        override fun summary() = "ProbeRequest"
    }

    data object ProbeResponse : PtpIpPacket() {
        override val type get() = PacketType.PROBE_RESPONSE
        override fun encodeBody() = ByteArray(0)
        override fun summary() = "ProbeResponse"
    }

    companion object {
        /** Decodes a packet body whose header has already been read. */
        fun decode(typeCode: Int, body: ByteArray): PtpIpPacket {
            val type = PacketType.of(typeCode)
                ?: throw MalformedDataException("Unknown PTP/IP packet type $typeCode")
            val r = ByteReader(body)
            return when (type) {
                PacketType.INIT_COMMAND_REQUEST -> {
                    val guid = Guid(r.bytes(16))
                    val name = r.nulTerminatedUtf16()
                    val ver = if (r.remaining >= 4) r.u32() else 0L
                    InitCommandRequest(guid, name, ver)
                }
                PacketType.INIT_COMMAND_ACK -> {
                    val conn = r.u32()
                    val guid = Guid(r.bytes(16))
                    val name = r.nulTerminatedUtf16()
                    val ver = if (r.remaining >= 4) r.u32() else 0L
                    InitCommandAck(conn, guid, name, ver)
                }
                PacketType.INIT_EVENT_REQUEST -> InitEventRequest(r.u32())
                PacketType.INIT_EVENT_ACK -> InitEventAck
                PacketType.INIT_FAIL -> InitFail(if (r.remaining >= 4) r.u32() else 0L)
                PacketType.OPERATION_REQUEST -> {
                    val phase = r.u32AsInt()
                    val code = r.u16()
                    val tid = r.u32()
                    OperationRequest(phase, code, tid, readParams(r, 5))
                }
                PacketType.OPERATION_RESPONSE -> {
                    val code = r.u16()
                    val tid = r.u32()
                    OperationResponse(code, tid, readParams(r, 5))
                }
                PacketType.EVENT -> {
                    val code = r.u16()
                    val tid = r.u32()
                    Event(code, tid, readParams(r, 3))
                }
                PacketType.START_DATA -> {
                    val tid = r.u32()
                    // The spec says u64; tolerate devices that only send 32 bits.
                    val total = if (r.remaining >= 8) r.u64() else r.u32()
                    StartData(tid, total)
                }
                PacketType.DATA -> Data(r.u32(), r.rest())
                PacketType.END_DATA -> EndData(r.u32(), r.rest())
                PacketType.CANCEL -> Cancel(r.u32())
                PacketType.PROBE_REQUEST -> ProbeRequest
                PacketType.PROBE_RESPONSE -> ProbeResponse
            }
        }

        private fun readParams(r: ByteReader, max: Int): List<Long> {
            val n = minOf(r.remaining / 4, max)
            return List(n) { r.u32() }
        }

        private fun paramString(p: List<Long>) =
            if (p.isEmpty()) "" else p.joinToString(", ", prefix = ", params=[", postfix = "]") { "0x%X".format(it) }

        private fun versionString(v: Long) = "${(v ushr 16) and 0xFFFF}.${v and 0xFFFF}"
    }
}

/**
 * InitFail reason codes as commonly documented for PTP/IP. libgphoto2 does not decode these
 * (it maps any InitFail to AccessDenied), so treat the names as a best guess: the raw value
 * is always logged too.
 */
object InitFailReason {
    const val REJECTED_INITIATOR = 0x00000001L
    const val BUSY = 0x00000002L
    const val UNSPECIFIED = 0x00000003L

    fun name(code: Long) = when (code) {
        REJECTED_INITIATOR -> "RejectedInitiator"
        BUSY -> "Busy"
        UNSPECIFIED -> "Unspecified"
        else -> "0x%08X".format(code)
    }
}
