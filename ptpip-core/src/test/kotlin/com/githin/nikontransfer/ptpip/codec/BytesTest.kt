package com.githin.nikontransfer.ptpip.codec

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BytesTest {
    @Test
    fun `integers are little endian`() {
        val b = ByteWriter().u16(0x1234).u32(0xAABBCCDDL).u64(0x0102030405060708L).toByteArray()
        assertContentEquals(
            byteArrayOf(0x34, 0x12, 0xDD.toByte(), 0xCC.toByte(), 0xBB.toByte(), 0xAA.toByte(), 8, 7, 6, 5, 4, 3, 2, 1),
            b,
        )
        val r = ByteReader(b)
        assertEquals(0x1234, r.u16())
        assertEquals(0xAABBCCDDL, r.u32())
        assertEquals(0x0102030405060708L, r.u64())
        assertEquals(0, r.remaining)
    }

    @Test
    fun `u32 above 2^31 survives a round trip`() {
        val r = ByteReader(ByteWriter().u32(0xFFFFFFFFL).toByteArray())
        assertEquals(0xFFFFFFFFL, r.u32())
    }

    @Test
    fun `PTP string has count including NUL`() {
        val b = ByteWriter().ptpString("Z8").toByteArray()
        assertContentEquals(byteArrayOf(3, 'Z'.code.toByte(), 0, '8'.code.toByte(), 0, 0, 0), b)
        assertEquals("Z8", ByteReader(b).ptpString())
    }

    @Test
    fun `empty PTP string is a single zero byte`() {
        assertContentEquals(byteArrayOf(0), ByteWriter().ptpString("").toByteArray())
        assertEquals("", ByteReader(byteArrayOf(0)).ptpString())
    }

    @Test
    fun `non-ASCII PTP strings round trip`() {
        val s = "Nikon Zf – 日本"
        assertEquals(s, ByteReader(ByteWriter().ptpString(s).toByteArray()).ptpString())
    }

    @Test
    fun `arrays carry a u32 count`() {
        val b = ByteWriter().u16Array(listOf(0x1001, 0x9431)).toByteArray()
        assertEquals(4 + 4, b.size)
        assertEquals(listOf(0x1001, 0x9431), ByteReader(b).u16Array())
    }

    @Test
    fun `truncated data raises MalformedDataException`() {
        assertFailsWith<MalformedDataException> { ByteReader(byteArrayOf(1, 2, 3)).u32() }
        // array claims 1000 elements but has none
        assertFailsWith<MalformedDataException> { ByteReader(ByteWriter().u32(1000).toByteArray()).u16Array() }
        // string claims 5 chars but is cut short
        assertFailsWith<MalformedDataException> { ByteReader(byteArrayOf(5, 'a'.code.toByte(), 0)).ptpString() }
    }
}

class LogEntryTest {
    @Test
    fun `text and json include the packet length`() {
        val e = com.githin.nikontransfer.ptpip.log.LogEntry(
            java.time.Instant.EPOCH, 5, "cmd", com.githin.nikontransfer.ptpip.log.Direction.TX,
            "OPERATION_REQUEST", 22, "OperationRequest(\"quoted\")",
        )
        kotlin.test.assertTrue("[len=22]" in e.toText(), e.toText())
        kotlin.test.assertTrue("\"len\":22" in e.toJson(), e.toJson())
        kotlin.test.assertTrue("\\\"quoted\\\"" in e.toJson())
    }
}
