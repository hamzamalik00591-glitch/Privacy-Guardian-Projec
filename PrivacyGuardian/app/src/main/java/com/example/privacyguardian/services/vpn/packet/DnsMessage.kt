package com.example.privacyguardian.services.vpn.packet

/**
 * Reads the question name and IPv4 answers of a DNS message (RFC 1035), used only to label destinations
 * with the name the app looked up. Nothing is changed or answered: the message is relayed unchanged.
 */
data class DnsInfo(
    val id: Int,
    val isResponse: Boolean,
    /** Lower-case question name without the trailing dot. */
    val questionName: String?,
    /** A-record addresses in the answer section ("a.b.c.d"). */
    val ipv4Answers: List<String>
)

object DnsMessage {
    private const val TYPE_A = 1
    private const val CLASS_IN = 1
    private const val MAX_POINTER_JUMPS = 16

    fun parse(b: ByteArray, off: Int, len: Int): DnsInfo? = runCatching {
        if (len < 12) return null
        val end = off + len
        val id = Bytes.u16(b, off)
        val flags = Bytes.u16(b, off + 2)
        val qd = Bytes.u16(b, off + 4)
        val an = Bytes.u16(b, off + 6)
        var p = off + 12
        var question: String? = null
        repeat(qd) {
            val (name, next) = readName(b, off, end, p) ?: return null
            if (question == null) question = name
            p = next + 4 // type + class
            if (p > end) return null
        }
        val answers = ArrayList<String>()
        repeat(an) {
            val (_, next) = readName(b, off, end, p) ?: return@runCatching DnsInfo(id, flags and 0x8000 != 0, question, answers)
            p = next
            if (p + 10 > end) return@runCatching DnsInfo(id, flags and 0x8000 != 0, question, answers)
            val type = Bytes.u16(b, p)
            val klass = Bytes.u16(b, p + 2)
            val rdLength = Bytes.u16(b, p + 8)
            p += 10
            if (p + rdLength > end) return@runCatching DnsInfo(id, flags and 0x8000 != 0, question, answers)
            if (type == TYPE_A && klass == CLASS_IN && rdLength == 4) answers += Bytes.ip(b, p)
            p += rdLength
        }
        DnsInfo(id, flags and 0x8000 != 0, question, answers)
    }.getOrNull()

    /** Reads a (possibly compressed) name at [start]; returns the name and the offset after it. */
    private fun readName(b: ByteArray, msgStart: Int, end: Int, start: Int): Pair<String, Int>? {
        val labels = ArrayList<String>()
        var p = start
        var next = -1
        var jumps = 0
        while (true) {
            if (p >= end) return null
            val l = Bytes.u8(b, p)
            when {
                l == 0 -> {
                    if (next < 0) next = p + 1
                    break
                }
                l and 0xC0 == 0xC0 -> {
                    if (p + 1 >= end || ++jumps > MAX_POINTER_JUMPS) return null
                    if (next < 0) next = p + 2
                    p = msgStart + (((l and 0x3F) shl 8) or Bytes.u8(b, p + 1))
                }
                l and 0xC0 != 0 -> return null
                else -> {
                    if (p + 1 + l > end) return null
                    labels += String(b, p + 1, l, Charsets.US_ASCII).lowercase()
                    p += 1 + l
                }
            }
        }
        return labels.joinToString(".") to next
    }
}
