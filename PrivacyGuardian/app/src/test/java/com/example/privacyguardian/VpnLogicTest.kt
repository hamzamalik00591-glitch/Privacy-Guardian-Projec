package com.example.privacyguardian

import com.example.privacyguardian.ai.investigation.FindingRules
import com.example.privacyguardian.ai.investigation.NetworkEvidence
import com.example.privacyguardian.data.local.entities.NetworkAttribution
import com.example.privacyguardian.monitoring.network.NetworkRules
import com.example.privacyguardian.services.vpn.CoveragePeriod
import com.example.privacyguardian.services.vpn.DnsCache
import com.example.privacyguardian.services.vpn.FlowAttribution
import com.example.privacyguardian.services.vpn.FlowKey
import com.example.privacyguardian.services.vpn.FlowRecorder
import com.example.privacyguardian.services.vpn.VpnCoverage
import com.example.privacyguardian.services.vpn.packet.Bytes
import com.example.privacyguardian.services.vpn.packet.DnsMessage
import com.example.privacyguardian.services.vpn.packet.PacketBuilder
import com.example.privacyguardian.services.vpn.packet.PacketParser
import com.example.privacyguardian.services.vpn.packet.Proto
import com.example.privacyguardian.services.vpn.packet.Seq
import com.example.privacyguardian.services.vpn.packet.TcpFlags
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure logic of the network monitor: packets, DNS, flow ledger, attribution, coverage. All inputs are fixtures. */
class VpnLogicTest {

    private val app = byteArrayOf(10, 111, 0, 1)
    private val server = byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)

    private fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun ipChecksum_matchesKnownHeader() {
        // Textbook IPv4 header (RFC 1071 style example); its checksum field is 0xB861.
        val header = hex("4500 0073 0000 4000 4011 0000 c0a8 0001 c0a8 00c7")
        assertEquals(0xB861, Bytes.fold(Bytes.sum(header, 0, 20)))
    }

    @Test
    fun tcp_buildParseRoundTrip_withValidChecksums() {
        val payload = "hello".toByteArray()
        val pkt = PacketBuilder.tcp(app, 40000, server, 443, 0xFFFFFFF0L, 77, TcpFlags.PSH or TcpFlags.ACK, 1234, payload, 0, payload.size)
        assertTrue(PacketBuilder.checksumsValid(pkt))
        val p = PacketParser.parse(pkt, pkt.size)!!
        assertEquals(Proto.TCP, p.protocol)
        assertEquals("10.111.0.1", p.srcAddress)
        assertEquals("93.184.216.34", p.dstAddress)
        assertEquals(40000, p.srcPort)
        assertEquals(443, p.dstPort)
        assertEquals(0xFFFFFFF0L, p.seq)
        assertEquals(77L, p.ack)
        assertTrue(p.has(TcpFlags.PSH) && p.has(TcpFlags.ACK) && !p.has(TcpFlags.SYN))
        assertEquals(1234, p.window)
        assertArrayEquals(payload, p.payload())
    }

    @Test
    fun synAck_carriesMssOption() {
        val pkt = PacketBuilder.tcp(server, 443, app, 40000, 5, 1001, TcpFlags.SYN or TcpFlags.ACK, 65535, mss = 1400)
        assertTrue(PacketBuilder.checksumsValid(pkt))
        val p = PacketParser.parse(pkt, pkt.size)!!
        assertEquals(0, p.payloadLength)
        assertEquals(44, p.payloadOffset) // 20 IP + 24 TCP (with option)
        assertEquals(1400, Bytes.u16(pkt, 42))
    }

    @Test
    fun udp_buildParseRoundTrip() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val pkt = PacketBuilder.udp(app, 5353, server, 53, payload, 0, payload.size)
        assertTrue(PacketBuilder.checksumsValid(pkt))
        val p = PacketParser.parse(pkt, pkt.size)!!
        assertEquals(Proto.UDP, p.protocol)
        assertEquals(53, p.dstPort)
        assertArrayEquals(payload, p.payload())
    }

    @Test
    fun parser_rejectsIpv6_fragments_otherProtocols_andTruncated() {
        val pkt = PacketBuilder.udp(app, 1, server, 2, byteArrayOf(9), 0, 1)
        assertNull(PacketParser.parse(pkt, 10))
        val v6 = pkt.copyOf().also { it[0] = 0x60 }
        assertNull(PacketParser.parse(v6, v6.size))
        val frag = pkt.copyOf().also { Bytes.put16(it, 6, 0x2000) }
        assertNull(PacketParser.parse(frag, frag.size))
        val icmp = pkt.copyOf().also { it[9] = 1 }
        assertNull(PacketParser.parse(icmp, icmp.size))
    }

    @Test
    fun sequenceArithmetic_wraps() {
        assertEquals(4L, Seq.add(0xFFFFFFFEL, 6))
        assertEquals(6L, Seq.diff(4, 0xFFFFFFFEL))
        assertEquals(-6L, Seq.diff(0xFFFFFFFEL, 4))
        assertEquals(0xFFFFFFFFL, Seq.add(0, -1))
    }

    private fun dnsResponse(): ByteArray = hex(
        "1234 8180 0001 0002 0000 0000" +
            "07 6578616d706c65 03 636f6d 00 0001 0001" + // example.com A IN
            "c00c 0005 0001 0000 0e10 0002 c00c" + // CNAME pointing back (ignored)
            "c00c 0001 0001 0000 0e10 0004 5db8d822" // A 93.184.216.34
    )

    @Test
    fun dns_readsQuestionAndARecords_withCompression() {
        val msg = dnsResponse()
        val info = DnsMessage.parse(msg, 0, msg.size)!!
        assertEquals(0x1234, info.id)
        assertTrue(info.isResponse)
        assertEquals("example.com", info.questionName)
        assertEquals(listOf("93.184.216.34"), info.ipv4Answers)

        val query = hex("abcd 0100 0001 0000 0000 0000 03 777777 07 4558414d504c45 03 636f6d 00 0001 0001")
        val q = DnsMessage.parse(query, 0, query.size)!!
        assertFalse(q.isResponse)
        assertEquals("www.example.com", q.questionName) // lower-cased
    }

    @Test
    fun dns_malformedOrLoopingPointers_doNotCrash() {
        assertNull(DnsMessage.parse(byteArrayOf(1, 2, 3), 0, 3))
        val loop = hex("0001 8180 0001 0000 0000 0000 c00c 0001 0001")
        assertNull(DnsMessage.parse(loop, 0, loop.size))
        val truncated = dnsResponse().copyOf(40)
        assertEquals("example.com", DnsMessage.parse(truncated, 0, truncated.size)?.questionName)
    }

    @Test
    fun flowRecorder_countsBytes_andReleasesOnlyFinishedFlows() {
        val r = FlowRecorder(maxFinished = 2)
        val a = FlowKey(Proto.TCP, "10.111.0.1", 1, "1.1.1.1", 443)
        val b = FlowKey(Proto.UDP, "10.111.0.1", 2, "8.8.8.8", 53)
        r.open(a, 10123, "one.example", 100)
        r.open(b, null, null, 100)
        r.addOut(a, 10); r.addOut(a, 5); r.addIn(a, 700)
        r.close(a, 200)
        assertEquals(1, r.openCount())
        val done = r.drainFinished().single()
        assertEquals(15L, done.bytesOut)
        assertEquals(700L, done.bytesIn)
        assertEquals(200L, done.endedAt)
        assertEquals("one.example", done.dnsName)
        assertTrue(r.drainFinished().isEmpty())
        r.closeAll(300)
        assertEquals(0, r.openCount())
        assertEquals(1, r.drainFinished().size)
        // Over the cap: dropped and counted, never silently lost.
        repeat(3) { i -> val k = a.copy(srcPort = 10 + i); r.open(k, 1, null, 1); r.close(k, 2) }
        assertEquals(1L, r.dropped)
    }

    @Test
    fun dnsCache_isBoundedLru() {
        val c = DnsCache(capacity = 2)
        c.put("1.1.1.1", "a"); c.put("2.2.2.2", "b")
        c.nameFor("1.1.1.1")
        c.put("3.3.3.3", "c")
        assertEquals("a", c.nameFor("1.1.1.1"))
        assertNull(c.nameFor("2.2.2.2"))
    }

    @Test
    fun attribution_exactOnlyForOneKnownPackage() {
        val known = setOf("com.app")
        assertEquals(NetworkAttribution.DEVICE_WIDE, FlowAttribution.resolve(null, emptyList(), known).level)
        assertEquals(NetworkAttribution.DEVICE_WIDE, FlowAttribution.resolve(-1, emptyList(), known).level)
        val exact = FlowAttribution.resolve(10100, listOf("com.app"), known)
        assertEquals(NetworkAttribution.EXACT_UID, exact.level)
        assertEquals("com.app", exact.packageName)
        assertEquals(NetworkAttribution.PARTIAL, FlowAttribution.resolve(1000, listOf("com.app", "android"), known).level)
        assertNull(FlowAttribution.resolve(1051, listOf("com.other"), known).packageName)
    }

    @Test
    fun coverage_requiresWholeWindow_withSmallTolerance() {
        val day = 86_400_000L
        val from = 10 * day
        val to = 11 * day
        assertTrue(VpnCoverage.covers(listOf(CoveragePeriod(from - 5, to + 5)), from, to))
        assertTrue(VpnCoverage.covers(listOf(CoveragePeriod(from, from + day / 2), CoveragePeriod(from + day / 2 + 60_000, to)), from, to))
        assertFalse(VpnCoverage.covers(listOf(CoveragePeriod(from, from + day / 2), CoveragePeriod(from + day / 2 + 3_600_000, to)), from, to))
        assertFalse(VpnCoverage.covers(listOf(CoveragePeriod(from + 3_600_000, to)), from, to))
        assertFalse(VpnCoverage.covers(emptyList(), from, to))
        assertEquals(0.5f, VpnCoverage.fraction(listOf(CoveragePeriod(from, from + day / 2)), from, to), 0.001f)
    }

    @Test
    fun networkAlertRule_needsDataAndKnownLowUse() {
        val mb = 1_048_576L
        assertTrue(NetworkRules.sentWithoutUse(6 * mb, 2f))
        assertFalse(NetworkRules.sentWithoutUse(6 * mb, 30f))
        assertFalse(NetworkRules.sentWithoutUse(mb, 0f))
        assertFalse(NetworkRules.sentWithoutUse(6 * mb, null))
    }

    @Test
    fun networkFinding_namesDestinations_andFlagsPartialCoverage() {
        val r = FindingRules.network(NetworkEvidence(true, 12, 3, 20_480, coverage = 0.4f, topDestinations = listOf("api.example.com", "1.2.3.4")))
        val f = r.findings.single()
        assertEquals("NETWORK_ACTIVITY", f.id)
        assertTrue(f.detail.contains("api.example.com") && f.detail.contains("20 KB") && f.detail.contains("40%"))
        assertEquals("Network activity outside monitored periods", r.unavailable.single().item)
        assertTrue(FindingRules.network(NetworkEvidence(true, 0, 0, 0, coverage = 1f)).unavailable.isEmpty())
    }
}
