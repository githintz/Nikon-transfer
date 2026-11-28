package com.githin.nikontransfer.ptpip.codec

import java.io.ByteArrayOutputStream

/** Thrown when a packet or dataset is shorter than its declared contents or is otherwise malformed. */
class MalformedDataException(message: String) : RuntimeException(message)

/**
 * Little-endian writer for PTP and PTP/IP structures.
 *
 * PTP is little-endian everywhere (ISO 15740 section 5.3), and PTP/IP inherits that.
 */
class ByteWriter(initialCapacity: Int = 64) {
    private val out = ByteArrayOutputStream(initialCapacity)

    val size: Int get() = out.size()

    fun u8(v: Int) = apply { out.write(v and 0xFF) }

    fun u16(v: Int) = apply {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    fun u32(v: Long) = apply {
        for (i in 0 until 4) out.write(((v ushr (8 * i)) and 0xFF).toInt())
    }

    fun u32(v: Int) = u32(v.toLong() and 0xFFFF_FFFFL)

    fun u64(v: Long) = apply {
        for (i in 0 until 8) out.write(((v ushr (8 * i)) and 0xFF).toInt())
    }

    fun bytes(b: ByteArray) = apply { out.write(b) }

    /**
     * PTP string (ISO 15740 section 5.3.4): a u8 count of UCS-2 code units *including* the
     * terminating NUL, then the code units. The empty string is a single 0 byte.
     */
    fun ptpString(s: String) = apply {
        if (s.isEmpty()) {
            u8(0)
            return@apply
        }
        require(s.length < 255) { "PTP strings are limited to 254 characters" }
        u8(s.length + 1)
        for (c in s) u16(c.code)
        u16(0)
    }

    /**
     * PTP/IP friendly-name string: NUL-terminated UCS-2LE with no length prefix
     * (used in InitCommandRequest/Ack).
     */
    fun nulTerminatedUtf16(s: String) = apply {
        for (c in s) u16(c.code)
        u16(0)
    }

    fun u16Array(values: List<Int>) = apply {
        u32(values.size)
        values.forEach { u16(it) }
    }

    fun u32Array(values: List<Long>) = apply {
        u32(values.size)
        values.forEach { u32(it) }
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Little-endian reader over a byte array, with bounds checks that raise [MalformedDataException]. */
class ByteReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {

    val position: Int get() = pos
    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (n < 0 || pos + n > end) {
            throw MalformedDataException("Need $n byte(s) at offset $pos but only $remaining remain")
        }
    }

    fun u8(): Int {
        need(1)
        return data[pos++].toInt() and 0xFF
    }

    fun u16(): Int {
        need(2)
        val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }

    fun u32(): Long {
        need(4)
        var v = 0L
        for (i in 0 until 4) v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += 4
        return v
    }

    /** Reads a u32 that must fit into an Int (counts, lengths). */
    fun u32AsInt(): Int {
        val v = u32()
        if (v > Int.MAX_VALUE) throw MalformedDataException("Value $v too large at offset ${pos - 4}")
        return v.toInt()
    }

    fun u64(): Long {
        need(8)
        var v = 0L
        for (i in 0 until 8) v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += 8
        return v
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        val b = data.copyOfRange(pos, pos + n)
        pos += n
        return b
    }

    fun rest(): ByteArray = bytes(remaining)

    fun skip(n: Int) {
        need(n)
        pos += n
    }

    fun ptpString(): String {
        val count = u8()
        if (count == 0) return ""
        need(count * 2)
        val sb = StringBuilder(count)
        for (i in 0 until count) {
            val c = u16()
            if (c != 0) sb.append(c.toChar()) else {
                // A NUL before the declared end: consume the rest and stop.
                skip((count - i - 1) * 2)
                break
            }
        }
        return sb.toString()
    }

    /** NUL-terminated UCS-2LE; stops at NUL or at the end of the buffer. */
    fun nulTerminatedUtf16(): String {
        val sb = StringBuilder()
        while (remaining >= 2) {
            val c = u16()
            if (c == 0) break
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    fun u16Array(): List<Int> {
        val n = u32AsInt()
        need(n.toLong().times(2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return List(n) { u16() }
    }

    fun u32Array(): List<Long> {
        val n = u32AsInt()
        need(n.toLong().times(4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return List(n) { u32() }
    }
}

fun ByteArray.toHex(max: Int = Int.MAX_VALUE): String {
    val n = minOf(size, max)
    val sb = StringBuilder(n * 3)
    for (i in 0 until n) {
        if (i > 0) sb.append(' ')
        sb.append("%02x".format(this[i].toInt() and 0xFF))
    }
    if (n < size) sb.append(" … (+${size - n} bytes)")
    return sb.toString()
}
