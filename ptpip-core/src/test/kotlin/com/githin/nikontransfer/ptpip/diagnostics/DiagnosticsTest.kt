package com.githin.nikontransfer.ptpip.diagnostics

import com.githin.nikontransfer.fakecamera.FakeCamera
import com.githin.nikontransfer.ptpip.transport.SocketProvider
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PortSweepTest {
    @Test
    fun `distinguishes open and refused ports`() = runBlocking {
        FakeCamera().use { cam ->
            val closed = ServerSocket(0).use { it.localPort } // free port, now closed
            val results = PortSweep.sweep(SocketProvider.DEFAULT, "127.0.0.1", listOf(cam.port, closed), timeoutMs = 500)
            assertEquals(PortState.OPEN, results.single { it.port == cam.port }.state)
            assertEquals(PortState.REFUSED, results.single { it.port == closed }.state)
        }
    }
}

class MdnsTest {
    @Test
    fun `query has QU bit and PTR type`() {
        val q = Mdns.buildQuery(listOf("_ptp._tcp.local"))
        assertEquals(1, (q[4].toInt() shl 8) or q[5].toInt()) // QDCOUNT
        // header(12) + "\u0004_ptp\u0004_tcp\u0005local\u0000" (17) then type, class
        val type = ((q[29].toInt() and 0xFF) shl 8) or (q[30].toInt() and 0xFF)
        val cls = ((q[31].toInt() and 0xFF) shl 8) or (q[32].toInt() and 0xFF)
        assertEquals(Mdns.TYPE_PTR, type)
        assertEquals(0x8001, cls)
    }

    /** Builds a realistic DNS-SD response, using name compression like real responders do. */
    private fun sampleResponse(): ByteArray {
        val out = ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v)
        fun u16(v: Int) { u8((v ushr 8) and 0xFF); u8(v and 0xFF) }
        fun u32(v: Long) { u16(((v ushr 16) and 0xFFFF).toInt()); u16((v and 0xFFFF).toInt()) }
        fun labels(vararg l: String) { l.forEach { val b = it.toByteArray(); u8(b.size); out.write(b) } }
        u16(0); u16(0x8400); u16(0); u16(4); u16(0); u16(0)
        // PTR _ptp._tcp.local -> Z_8._ptp._tcp.local
        val svcOffset = out.size()
        labels("_ptp", "_tcp", "local"); u8(0)
        u16(Mdns.TYPE_PTR); u16(1); u32(120)
        val rdata = ByteArrayOutputStream().apply { write(3); write("Z_8".toByteArray()); write(0xC0); write(svcOffset) }.toByteArray()
        u16(rdata.size); out.write(rdata)
        // SRV Z_8._ptp._tcp.local -> z8.local:15740
        val instOffset = out.size() - rdata.size
        u8(0xC0); u8(instOffset)
        u16(Mdns.TYPE_SRV); u16(0x8001); u32(120)
        val target = byteArrayOf(2, 'z'.code.toByte(), '8'.code.toByte(), 5) + "local".toByteArray() + byteArrayOf(0)
        u16(6 + target.size); u16(0); u16(0); u16(15740); out.write(target)
        // TXT
        u8(0xC0); u8(instOffset)
        u16(Mdns.TYPE_TXT); u16(1); u32(120)
        val txt = "model=Z 8".toByteArray()
        u16(1 + txt.size); u8(txt.size); out.write(txt)
        // A z8.local
        labels("z8", "local"); u8(0)
        u16(Mdns.TYPE_A); u16(1); u32(120); u16(4); u8(192); u8(168); u8(1); u8(1)
        return out.toByteArray()
    }

    @Test
    fun `parses PTR SRV TXT and A with compression`() {
        val recs = Mdns.parse(sampleResponse())
        assertEquals(listOf("PTR", "SRV", "TXT", "A"), recs.map { it.typeName })
        assertEquals("Z_8._ptp._tcp.local", recs[0].data)
        assertEquals("Z_8._ptp._tcp.local", recs[1].name)
        assertTrue(recs[1].data.startsWith("z8.local:15740"), recs[1].data)
        assertEquals("[\"model=Z 8\"]", recs[2].data)
        assertEquals("192.168.1.1", recs[3].data)
    }

    @Test
    fun `truncated message does not loop or crash silently`() {
        val bytes = sampleResponse()
        val r = runCatching { Mdns.parse(bytes.copyOf(bytes.size - 3)) }
        assertTrue(r.isFailure)
    }
}
