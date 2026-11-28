package com.githin.nikontransfer.ptpip.ip

import com.githin.nikontransfer.ptpip.codec.ByteReader
import com.githin.nikontransfer.ptpip.codec.MalformedDataException
import com.githin.nikontransfer.ptpip.ptp.OperationCode
import com.githin.nikontransfer.ptpip.ptp.ResponseCode
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PtpIpPacketTest {
    private val guid = Guid(ByteArray(16) { (it + 1).toByte() })

    private fun hex(s: String) = s.split(" ").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun roundTrip(p: PtpIpPacket): PtpIpPacket {
        val bytes = p.encode()
        val r = ByteReader(bytes)
        val len = r.u32()
        val type = r.u32().toInt()
        assertEquals(bytes.size.toLong(), len, "length field covers the whole packet")
        assertEquals(p.type.code, type)
        return PtpIpPacket.decode(type, r.rest())
    }

    @Test
    fun `InitCommandRequest golden bytes`() {
        val p = PtpIpPacket.InitCommandRequest(guid, "A")
        val expected = hex(
            "20 00 00 00  01 00 00 00" + // len 32, type 1
                " 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 10" + // GUID
                " 41 00 00 00" + // "A" + NUL in UCS-2LE
                " 00 00 01 00", // version: minor 0, major 1
        )
        assertContentEquals(expected, p.encode())
        assertEquals(p, roundTrip(p))
    }

    @Test
    fun `InitCommandAck round trip`() {
        val p = PtpIpPacket.InitCommandAck(7, guid, "Z_8_1234567")
        assertEquals(p, roundTrip(p))
    }

    @Test
    fun `OperationRequest golden bytes`() {
        val p = PtpIpPacket.OperationRequest(DataPhase.NO_DATA_OR_DATA_IN, OperationCode.OPEN_SESSION, 0, listOf(1))
        val expected = hex(
            "16 00 00 00  06 00 00 00" + // len 22, type 6
                " 01 00 00 00" + // data phase
                " 02 10" + // 0x1002 OpenSession
                " 00 00 00 00" + // tid 0
                " 01 00 00 00", // session id 1
        )
        assertContentEquals(expected, p.encode())
        assertEquals(p, roundTrip(p))
    }

    @Test
    fun `Nikon GetPartialObjectEx carries five params`() {
        val p = PtpIpPacket.OperationRequest(
            1, OperationCode.NIKON_GET_PARTIAL_OBJECT_EX, 9,
            listOf(0x1234, 0x0000_0000, 0x0000_0001, 0x0040_0000, 0),
        )
        assertEquals(p, roundTrip(p))
    }

    @Test
    fun `OperationResponse with and without params`() {
        assertEquals(PtpIpPacket.OperationResponse(ResponseCode.OK, 3), roundTrip(PtpIpPacket.OperationResponse(ResponseCode.OK, 3)))
        val withParams = PtpIpPacket.OperationResponse(ResponseCode.OK, 4, listOf(0xFFFFFFFFL, 2))
        assertEquals(withParams, roundTrip(withParams))
    }

    @Test
    fun `StartData uses a 64-bit length`() {
        val p = PtpIpPacket.StartData(5, 6_000_000_000L)
        val bytes = p.encode()
        assertEquals(8 + 4 + 8, bytes.size)
        assertEquals(p, roundTrip(p))
    }

    @Test
    fun `Data and EndData payloads round trip`() {
        val payload = ByteArray(1000) { it.toByte() }
        val d = roundTrip(PtpIpPacket.Data(5, payload))
        assertIs<PtpIpPacket.Data>(d)
        assertContentEquals(payload, d.payload)
        val e = roundTrip(PtpIpPacket.EndData(5, ByteArray(0)))
        assertIs<PtpIpPacket.EndData>(e)
        assertEquals(0, e.payload.size)
    }

    @Test
    fun `simple packets round trip`() {
        listOf(
            PtpIpPacket.InitEventRequest(1), PtpIpPacket.InitEventAck, PtpIpPacket.InitFail(1),
            PtpIpPacket.Event(0x4002, 0xFFFFFFFFL, listOf(0x10)), PtpIpPacket.Cancel(9),
            PtpIpPacket.ProbeRequest, PtpIpPacket.ProbeResponse,
        ).forEach { assertEquals(it, roundTrip(it)) }
    }

    @Test
    fun `unknown packet type is rejected`() {
        assertFailsWith<MalformedDataException> { PtpIpPacket.decode(99, ByteArray(0)) }
    }

    @Test
    fun `truncated InitCommandAck is rejected`() {
        assertFailsWith<MalformedDataException> { PtpIpPacket.decode(PacketType.INIT_COMMAND_ACK.code, ByteArray(10)) }
    }

    @Test
    fun `GUID text round trip`() {
        val g = Guid.random()
        assertEquals(g, Guid.parse(g.toString()))
        assertTrue(g.toString().matches(Regex("([0-9a-f]{2}:){15}[0-9a-f]{2}")))
    }
}
