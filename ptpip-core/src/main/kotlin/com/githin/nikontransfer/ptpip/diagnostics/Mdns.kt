package com.githin.nikontransfer.ptpip.diagnostics

import com.githin.nikontransfer.ptpip.codec.MalformedDataException
import com.githin.nikontransfer.ptpip.transport.SocketProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/** One resource record from an mDNS answer. */
data class DnsRecord(val name: String, val type: Int, val ttl: Long, val data: String) {
    val typeName: String get() = Mdns.typeName(type)
    override fun toString() = "$name $typeName $data (ttl $ttl)"
}

data class MdnsResponse(val from: String, val records: List<DnsRecord>)

/**
 * A minimal mDNS (RFC 6762) / DNS-SD client for diagnostics and, later, camera discovery.
 *
 * It sends one-shot queries with the "unicast response" bit set, both to the multicast group
 * and directly to the camera, from an ephemeral port. Responders then answer us by unicast,
 * so we don't need to bind 5353 or join the multicast group (no Android multicast lock).
 */
object Mdns {
    const val TYPE_A = 1
    const val TYPE_PTR = 12
    const val TYPE_TXT = 16
    const val TYPE_AAAA = 28
    const val TYPE_SRV = 33
    const val TYPE_NSEC = 47
    const val TYPE_ANY = 255

    val DEFAULT_QUERIES = listOf("_ptp._tcp.local", "_ptpip._tcp.local", "_services._dns-sd._udp.local")

    private val MULTICAST: InetAddress = InetAddress.getByName("224.0.0.251")

    fun typeName(t: Int) = when (t) {
        TYPE_A -> "A"; TYPE_PTR -> "PTR"; TYPE_TXT -> "TXT"; TYPE_AAAA -> "AAAA"
        TYPE_SRV -> "SRV"; TYPE_NSEC -> "NSEC"; TYPE_ANY -> "ANY"; else -> "TYPE$t"
    }

    /** Builds a query packet asking PTR for each name, with the QU (unicast-response) bit. */
    fun buildQuery(names: List<String>, id: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write((v ushr 8) and 0xFF); out.write(v and 0xFF) }
        u16(id); u16(0); u16(names.size); u16(0); u16(0); u16(0)
        for (n in names) {
            for (label in n.trimEnd('.').split('.')) {
                val b = label.toByteArray(Charsets.UTF_8)
                require(b.size in 1..63) { "Bad DNS label '$label'" }
                out.write(b.size); out.write(b)
            }
            out.write(0)
            u16(TYPE_PTR)
            u16(0x8001) // QU bit + class IN
        }
        return out.toByteArray()
    }

    /** Parses all answer/authority/additional records of a DNS message. */
    fun parse(msg: ByteArray): List<DnsRecord> {
        val r = Reader(msg)
        r.u16() // id
        r.u16() // flags
        val qd = r.u16(); val an = r.u16(); val ns = r.u16(); val ar = r.u16()
        repeat(qd) { r.name(); r.u16(); r.u16() }
        val records = mutableListOf<DnsRecord>()
        repeat(an + ns + ar) {
            val name = r.name()
            val type = r.u16()
            r.u16() // class (+ cache-flush bit)
            val ttl = r.u32()
            val len = r.u16()
            val start = r.pos
            val data = when (type) {
                TYPE_A -> if (len == 4) InetAddress.getByAddress(r.bytes(4)).hostAddress else r.skipHex(len)
                TYPE_AAAA -> if (len == 16) InetAddress.getByAddress(r.bytes(16)).hostAddress else r.skipHex(len)
                TYPE_PTR -> r.name()
                TYPE_SRV -> {
                    val prio = r.u16(); val weight = r.u16(); val port = r.u16()
                    "${r.name()}:$port (prio $prio, weight $weight)"
                }
                TYPE_TXT -> {
                    val parts = mutableListOf<String>()
                    while (r.pos < start + len) {
                        val l = r.u8()
                        parts += String(r.bytes(l), Charsets.UTF_8)
                    }
                    parts.joinToString(", ", "[", "]") { "\"$it\"" }
                }
                else -> r.skipHex(len)
            }
            r.pos = start + len
            records += DnsRecord(name, type, ttl, data)
        }
        return records
    }

    /**
     * Sends the queries (multicast, and unicast to [directTo] if given) and collects every
     * response for [listenMs]. Never throws for network problems: returns what it got and
     * reports errors through [log].
     */
    suspend fun query(
        sockets: SocketProvider,
        names: List<String> = DEFAULT_QUERIES,
        directTo: String? = null,
        listenMs: Int = 2_500,
        log: (String) -> Unit = {},
    ): List<MdnsResponse> = withContext(Dispatchers.IO) {
        val responses = mutableListOf<MdnsResponse>()
        val socket = try {
            sockets.createDatagramSocket()
        } catch (e: Exception) {
            log("mDNS: could not create UDP socket: ${e.message}")
            return@withContext responses
        }
        socket.use { s ->
            val q = buildQuery(names)
            val targets = buildList {
                add(InetSocketAddress(MULTICAST, 5353))
                directTo?.let { runCatching { add(InetSocketAddress(sockets.resolve(it), 5353)) } }
            }
            for (t in targets) {
                runCatching { s.send(DatagramPacket(q, q.size, t)) }
                    .onSuccess { log("mDNS: sent query for $names to $t") }
                    .onFailure { log("mDNS: send to $t failed: ${it.message}") }
            }
            val deadline = System.currentTimeMillis() + listenMs
            val buf = ByteArray(9000)
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                s.soTimeout = left.toInt().coerceAtLeast(1)
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (e: SocketTimeoutException) {
                    break
                } catch (e: Exception) {
                    log("mDNS: receive failed: ${e.message}")
                    break
                }
                val from = "${p.address.hostAddress}:${p.port}"
                try {
                    val recs = parse(p.data.copyOf(p.length))
                    responses += MdnsResponse(from, recs)
                    log("mDNS: response from $from with ${recs.size} record(s)")
                    recs.forEach { log("mDNS:   $it") }
                } catch (e: Exception) {
                    log("mDNS: unparseable ${p.length}-byte packet from $from: ${e.message}")
                }
            }
        }
        if (responses.isEmpty()) log("mDNS: no responses within ${listenMs}ms")
        responses
    }

    private class Reader(val b: ByteArray) {
        var pos = 0
        private fun need(n: Int) { if (pos + n > b.size) throw MalformedDataException("DNS message truncated at $pos") }
        fun u8(): Int { need(1); return b[pos++].toInt() and 0xFF }
        fun u16(): Int = (u8() shl 8) or u8()
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
        fun bytes(n: Int): ByteArray { need(n); return b.copyOfRange(pos, pos + n).also { pos += n } }
        fun skipHex(n: Int): String = bytes(n).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        /** Reads a possibly compressed domain name. */
        fun name(): String {
            val labels = mutableListOf<String>()
            var p = pos
            var jumped = false
            var hops = 0
            while (true) {
                if (p >= b.size) throw MalformedDataException("DNS name runs past end")
                val len = b[p].toInt() and 0xFF
                when {
                    len == 0 -> { p++; break }
                    len and 0xC0 == 0xC0 -> {
                        if (p + 1 >= b.size) throw MalformedDataException("DNS pointer truncated")
                        val target = ((len and 0x3F) shl 8) or (b[p + 1].toInt() and 0xFF)
                        if (!jumped) pos = p + 2
                        jumped = true
                        if (++hops > 32) throw MalformedDataException("DNS compression loop")
                        p = target
                    }
                    else -> {
                        if (p + 1 + len > b.size) throw MalformedDataException("DNS label truncated")
                        labels += String(b, p + 1, len, Charsets.UTF_8)
                        p += 1 + len
                    }
                }
            }
            if (!jumped) pos = p
            return labels.joinToString(".")
        }
    }
}
