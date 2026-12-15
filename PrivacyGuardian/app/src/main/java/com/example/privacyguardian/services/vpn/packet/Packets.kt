package com.example.privacyguardian.services.vpn.packet

/*
 * Minimal IPv4 / TCP / UDP parsing and building for the local VPN relay. Pure Kotlin (no Android), so it is
 * unit-tested on the JVM. Only headers are inspected: payload bytes are passed through unchanged and never
 * interpreted, except DNS messages (see DnsMessage), whose names are needed for destination labels.
 */

object Proto {
    const val TCP = 6
    const val UDP = 17
}

object TcpFlags {
    const val FIN = 0x01
    const val SYN = 0x02
    const val RST = 0x04
    const val PSH = 0x08
    const val ACK = 0x10
}

internal object Bytes {
    fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    fun u16(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)
    fun u32(b: ByteArray, i: Int): Long = (u16(b, i).toLong() shl 16) or u16(b, i + 2).toLong()
    fun put16(b: ByteArray, i: Int, v: Int) {
        b[i] = (v ushr 8).toByte(); b[i + 1] = v.toByte()
    }
    fun put32(b: ByteArray, i: Int, v: Long) {
        put16(b, i, ((v ushr 16) and 0xFFFF).toInt()); put16(b, i + 2, (v and 0xFFFF).toInt())
    }

    /** 16-bit ones' complement sum over [len] bytes starting at [off], added to [initial]. */
    fun sum(b: ByteArray, off: Int, len: Int, initial: Long = 0): Long {
        var s = initial
        var i = off
        val end = off + len
        while (i + 1 < end) {
            s += u16(b, i); i += 2
        }
        if (i < end) s += (u8(b, i) shl 8).toLong()
        return s
    }

    fun fold(sum: Long): Int {
        var s = sum
        while (s ushr 16 != 0L) s = (s and 0xFFFF) + (s ushr 16)
        return (s.inv() and 0xFFFF).toInt()
    }

    fun ip(b: ByteArray, off: Int): String = "${u8(b, off)}.${u8(b, off + 1)}.${u8(b, off + 2)}.${u8(b, off + 3)}"
}

/** A parsed IPv4 TCP or UDP packet. [raw] is the packet buffer; offsets point into it. */
class IpPacket(
    val raw: ByteArray,
    val protocol: Int,
    val srcIp: ByteArray,
    val dstIp: ByteArray,
    val srcPort: Int,
    val dstPort: Int,
    /** TCP only (0 for UDP). */
    val seq: Long,
    val ack: Long,
    val flags: Int,
    val window: Int,
    val payloadOffset: Int,
    val payloadLength: Int
) {
    val srcAddress: String get() = Bytes.ip(srcIp, 0)
    val dstAddress: String get() = Bytes.ip(dstIp, 0)
    fun has(flag: Int): Boolean = flags and flag != 0
    fun payload(): ByteArray = raw.copyOfRange(payloadOffset, payloadOffset + payloadLength)
}

object PacketParser {
    /**
     * Parses an IPv4 TCP/UDP packet of [length] bytes. Returns null for anything else (IPv6, ICMP, fragments,
     * truncated or malformed packets); the relay drops those.
     */
    fun parse(buf: ByteArray, length: Int): IpPacket? {
        if (length < 20 || length > buf.size) return null
        val version = Bytes.u8(buf, 0) ushr 4
        val ihl = (Bytes.u8(buf, 0) and 0x0F) * 4
        if (version != 4 || ihl < 20 || ihl > length) return null
        val totalLength = Bytes.u16(buf, 2)
        if (totalLength < ihl || totalLength > length) return null
        val flagsFrag = Bytes.u16(buf, 6)
        val moreFragments = flagsFrag and 0x2000 != 0
        val fragmentOffset = flagsFrag and 0x1FFF
        if (moreFragments || fragmentOffset != 0) return null
        val protocol = Bytes.u8(buf, 9)
        val src = buf.copyOfRange(12, 16)
        val dst = buf.copyOfRange(16, 20)
        val t = ihl
        return when (protocol) {
            Proto.TCP -> {
                if (totalLength < t + 20) return null
                val dataOffset = (Bytes.u8(buf, t + 12) ushr 4) * 4
                if (dataOffset < 20 || t + dataOffset > totalLength) return null
                IpPacket(
                    raw = buf, protocol = protocol, srcIp = src, dstIp = dst,
                    srcPort = Bytes.u16(buf, t), dstPort = Bytes.u16(buf, t + 2),
                    seq = Bytes.u32(buf, t + 4), ack = Bytes.u32(buf, t + 8),
                    flags = Bytes.u8(buf, t + 13), window = Bytes.u16(buf, t + 14),
                    payloadOffset = t + dataOffset, payloadLength = totalLength - t - dataOffset
                )
            }
            Proto.UDP -> {
                if (totalLength < t + 8) return null
                val udpLength = Bytes.u16(buf, t + 4)
                if (udpLength < 8 || t + udpLength > totalLength) return null
                IpPacket(
                    raw = buf, protocol = protocol, srcIp = src, dstIp = dst,
                    srcPort = Bytes.u16(buf, t), dstPort = Bytes.u16(buf, t + 2),
                    seq = 0, ack = 0, flags = 0, window = 0,
                    payloadOffset = t + 8, payloadLength = udpLength - 8
                )
            }
            else -> null
        }
    }
}

object PacketBuilder {
    private const val IP_HEADER = 20
    @Volatile private var nextId = 1

    private fun ipHeader(out: ByteArray, totalLength: Int, protocol: Int, src: ByteArray, dst: ByteArray) {
        out[0] = 0x45
        out[1] = 0
        Bytes.put16(out, 2, totalLength)
        Bytes.put16(out, 4, (nextId++) and 0xFFFF)
        Bytes.put16(out, 6, 0x4000) // don't fragment
        out[8] = 64 // TTL
        out[9] = protocol.toByte()
        System.arraycopy(src, 0, out, 12, 4)
        System.arraycopy(dst, 0, out, 16, 4)
        Bytes.put16(out, 10, Bytes.fold(Bytes.sum(out, 0, IP_HEADER)))
    }

    private fun pseudoHeaderSum(src: ByteArray, dst: ByteArray, protocol: Int, length: Int): Long =
        Bytes.sum(dst, 0, 4, Bytes.sum(src, 0, 4)) + protocol + length

    /**
     * A TCP segment from [src]:[srcPort] to [dst]:[dstPort]. [mss] adds the MSS option (used in SYN-ACK only;
     * no window scaling is offered, so the client's window field is unscaled).
     */
    fun tcp(
        src: ByteArray, srcPort: Int, dst: ByteArray, dstPort: Int,
        seq: Long, ack: Long, flags: Int, window: Int,
        payload: ByteArray? = null, payloadOffset: Int = 0, payloadLength: Int = 0,
        mss: Int? = null
    ): ByteArray {
        val tcpHeader = if (mss != null) 24 else 20
        val total = IP_HEADER + tcpHeader + payloadLength
        val out = ByteArray(total)
        ipHeader(out, total, Proto.TCP, src, dst)
        val t = IP_HEADER
        Bytes.put16(out, t, srcPort)
        Bytes.put16(out, t + 2, dstPort)
        Bytes.put32(out, t + 4, seq and 0xFFFFFFFFL)
        Bytes.put32(out, t + 8, ack and 0xFFFFFFFFL)
        out[t + 12] = ((tcpHeader / 4) shl 4).toByte()
        out[t + 13] = flags.toByte()
        Bytes.put16(out, t + 14, window.coerceIn(0, 0xFFFF))
        if (mss != null) {
            out[t + 20] = 2; out[t + 21] = 4; Bytes.put16(out, t + 22, mss)
        }
        if (payload != null && payloadLength > 0) System.arraycopy(payload, payloadOffset, out, t + tcpHeader, payloadLength)
        val segment = tcpHeader + payloadLength
        Bytes.put16(out, t + 16, Bytes.fold(Bytes.sum(out, t, segment, pseudoHeaderSum(src, dst, Proto.TCP, segment))))
        return out
    }

    fun udp(src: ByteArray, srcPort: Int, dst: ByteArray, dstPort: Int, payload: ByteArray, payloadOffset: Int, payloadLength: Int): ByteArray {
        val udpLength = 8 + payloadLength
        val total = IP_HEADER + udpLength
        val out = ByteArray(total)
        ipHeader(out, total, Proto.UDP, src, dst)
        val t = IP_HEADER
        Bytes.put16(out, t, srcPort)
        Bytes.put16(out, t + 2, dstPort)
        Bytes.put16(out, t + 4, udpLength)
        System.arraycopy(payload, payloadOffset, out, t + 8, payloadLength)
        var checksum = Bytes.fold(Bytes.sum(out, t, udpLength, pseudoHeaderSum(src, dst, Proto.UDP, udpLength)))
        if (checksum == 0) checksum = 0xFFFF // 0 means "no checksum" in UDP
        Bytes.put16(out, t + 6, checksum)
        return out
    }

    /** True when the IPv4 header checksum and the TCP/UDP checksum of [p] are valid (used by tests). */
    fun checksumsValid(p: ByteArray): Boolean {
        val ihl = (Bytes.u8(p, 0) and 0x0F) * 4
        if (Bytes.fold(Bytes.sum(p, 0, ihl)) != 0) return false
        val total = Bytes.u16(p, 2)
        val proto = Bytes.u8(p, 9)
        val len = total - ihl
        val pseudo = pseudoHeaderSum(p.copyOfRange(12, 16), p.copyOfRange(16, 20), proto, len)
        return Bytes.fold(Bytes.sum(p, ihl, len, pseudo)) == 0
    }
}

/** Relative 32-bit sequence arithmetic. */
object Seq {
    fun add(a: Long, n: Long): Long = (a + n) and 0xFFFFFFFFL
    /** a - b in sequence space, as a signed distance. */
    fun diff(a: Long, b: Long): Long {
        val d = (a - b) and 0xFFFFFFFFL
        return if (d >= 0x80000000L) d - 0x100000000L else d
    }
}
