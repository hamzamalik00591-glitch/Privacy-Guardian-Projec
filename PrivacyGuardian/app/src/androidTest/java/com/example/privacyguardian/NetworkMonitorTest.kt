package com.example.privacyguardian

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.privacyguardian.data.local.database.PrivacyGuardianDatabase
import com.example.privacyguardian.data.local.entities.AlertCategory
import com.example.privacyguardian.data.local.entities.AppUsageEntity
import com.example.privacyguardian.data.local.entities.DataProvenance
import com.example.privacyguardian.data.local.entities.MonitoringSettingsEntity
import com.example.privacyguardian.data.local.entities.NetworkAttribution
import com.example.privacyguardian.data.repository.AlertRepository
import com.example.privacyguardian.data.repository.NetworkMonitorRepository
import com.example.privacyguardian.monitoring.network.NetworkAnalyzer
import com.example.privacyguardian.monitoring.usage.UsageAggregator
import com.example.privacyguardian.security.audit.AuditLogger
import com.example.privacyguardian.security.encryption.KeystoreCipher
import com.example.privacyguardian.services.vpn.DnsCache
import com.example.privacyguardian.services.vpn.FlowKey
import com.example.privacyguardian.services.vpn.FlowRecord
import com.example.privacyguardian.services.vpn.FlowRecorder
import com.example.privacyguardian.services.vpn.NetworkMonitorController
import com.example.privacyguardian.services.vpn.PacketRelay
import com.example.privacyguardian.services.vpn.RelayEnvironment
import com.example.privacyguardian.services.vpn.packet.Bytes
import com.example.privacyguardian.services.vpn.packet.IpPacket
import com.example.privacyguardian.services.vpn.packet.PacketBuilder
import com.example.privacyguardian.services.vpn.packet.PacketParser
import com.example.privacyguardian.services.vpn.packet.Proto
import com.example.privacyguardian.services.vpn.packet.Seq
import com.example.privacyguardian.services.vpn.packet.TcpFlags
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.TimeZone
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Network monitor storage, analysis and the packet relay. Apps, flows and traffic are SIMULATED fixtures;
 * the relay test talks to local sockets on 127.0.0.1 through pipes instead of a real VPN interface.
 */
@RunWith(AndroidJUnit4::class)
class NetworkMonitorTest {

    private lateinit var db: PrivacyGuardianDatabase
    private lateinit var repo: NetworkMonitorRepository
    private lateinit var scanner: com.example.privacyguardian.monitoring.apps.AppInventoryScanner
    private lateinit var notifier: FakeNotifier
    private lateinit var context: Context
    private val tz: TimeZone = TimeZone.getTimeZone("UTC")
    private val day = 86_400_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PrivacyGuardianDatabase::class.java).build()
        repo = NetworkMonitorRepository(db, KeystoreCipher())
        notifier = FakeNotifier()
        val source = FakeAppSource().apply { apps = listOf(testSnapshot("test.net"), testSnapshot("test.other")) }
        scanner = testScanner(db, source, notifier)
    }

    @After
    fun tearDown() = db.close()

    private fun flow(port: Int, uid: Int?, start: Long, out: Long, dns: String? = null, dst: String = "1.2.3.4") =
        FlowRecord(FlowKey(Proto.TCP, "10.111.0.1", port, dst, 443), uid, start, dns, out, 100, start + 1_000)

    @Test
    fun saveFlows_attributesEncryptsNames_andCountsOnlyExactFlows() = runTest {
        scanner.scan()
        val start = 50 * day
        val packages = mapOf(10_001 to listOf("test.net"), 1_000 to listOf("android", "com.android.shared"))
        val saved = repo.saveFlows(
            listOf(
                flow(1, 10_001, start, 4_000, "api.example.com"),
                flow(2, 10_001, start + 10, 6_000, "api.example.com"),
                flow(3, 10_001, start + 20, 1_000, "cdn.example.net", dst = "5.6.7.8"),
                flow(4, 1_000, start + 30, 9_999),
                flow(5, null, start + 40, 7),
                // The app's DNS lookup: stored, but not counted as a connection or destination.
                FlowRecord(FlowKey(Proto.UDP, "10.111.0.1", 9, "10.0.2.3", 53), 10_001, start + 50, "api.example.com", 40, 200, start + 60)
            )
        ) { uid -> packages[uid].orEmpty() }
        assertEquals(6, saved)

        val rows = db.networkObservationDao().observeRecent(10).first()
        assertEquals(4, rows.count { it.attribution == NetworkAttribution.EXACT_UID && it.packageName == "test.net" })
        assertEquals(1, rows.count { it.attribution == NetworkAttribution.PARTIAL && it.packageName == null })
        assertEquals(1, rows.count { it.attribution == NetworkAttribution.DEVICE_WIDE })
        assertTrue(rows.all { it.provenance == DataProvenance.OBSERVED })
        val named = rows.filter { it.dnsName != null }
        assertTrue(named.isNotEmpty())
        assertTrue("names are stored encrypted", named.none { it.dnsName!!.contains("example") })

        val stats = db.networkObservationDao().windowStats(start, start + day).single()
        assertEquals("test.net", stats.packageName)
        assertEquals(3, stats.connections)
        assertEquals(2, stats.destinations)
        assertEquals(11_000L, stats.bytesOut)

        val top = repo.topDestinations("test.net", start, start + day, 5)
        assertEquals("1.2.3.4", top.first().address)
        assertEquals("api.example.com", top.first().dnsName)
        assertEquals(2, top.first().connections)
    }

    @Test
    fun sessions_defineCoverage_andDanglingSessionsEndAtLastHeartbeat() = runTest {
        val start = 100 * day
        val id = repo.startSession(start - 1_000)
        repo.heartbeat(id, start + day / 2)
        assertFalse(repo.isCovered(start, start + day))
        assertEquals(0.5f, repo.coverageFraction(start, start + day), 0.01f)
        repo.heartbeat(id, start + day + 5)
        assertTrue(repo.isCovered(start, start + day))

        // A new start closes the earlier, never-ended session at its last heartbeat.
        repo.startSession(start + 2 * day)
        val sessions = db.vpnSessionDao().overlapping(0, Long.MAX_VALUE)
        assertEquals(start + day + 5, sessions.first().endedAt)
        assertEquals("PROCESS_ENDED", sessions.first().endReason)
    }

    @Test
    fun analyzer_alertsOnlyForMonitoredAppSendingDataWhileUnused_onCoveredDay() = runTest {
        scanner.scan()
        db.applicationDao().setMonitored("test.net", true)
        db.applicationDao().setMonitored("test.other", true)
        db.applicationDao().setLastUsed("test.net", 1)
        db.applicationDao().setLastUsed("test.other", 1)
        val now = 200 * day + 3_600_000 // 01:00 UTC
        val yesterday = 199 * day
        val mb = 1_048_576L
        repo.saveFlows(
            listOf(
                flow(1, 1, yesterday + 1_000, 6 * mb).copy(uid = 10_001),
                flow(2, 2, yesterday + 2_000, 6 * mb).copy(uid = 10_002)
            )
        ) { uid -> if (uid == 10_001) listOf("test.net") else listOf("test.other") }
        // test.other was on screen for an hour yesterday; test.net for one minute.
        db.usageDao().insert(listOf(
            AppUsageEntity(packageName = "test.net", periodStart = yesterday, periodEnd = yesterday + day, totalForegroundMs = 60_000,
                lastTimeUsed = yesterday, foregroundEventCount = 1, foregroundServiceMs = 0, provenance = DataProvenance.OBSERVED, collectedAt = now),
            AppUsageEntity(packageName = "test.other", periodStart = yesterday, periodEnd = yesterday + day, totalForegroundMs = 3_600_000,
                lastTimeUsed = yesterday, foregroundEventCount = 9, foregroundServiceMs = 0, provenance = DataProvenance.OBSERVED, collectedAt = now)
        ))
        val audit = AuditLogger(db.auditLogDao(), KeystoreCipher())
        val analyzer = NetworkAnalyzer(db, repo, NetworkMonitorController(context), AlertRepository(db.alertDao(), audit), notifier, audit)
        val settings = MonitoringSettingsEntity(dataRetentionDays = 365)

        // Not monitored yesterday: no claim at all.
        assertFalse(analyzer.run(settings, tz, now).yesterdayCovered)
        assertTrue(db.alertDao().observeActive().first().none { it.category == AlertCategory.NETWORK_PATTERN })

        val id = repo.startSession(yesterday - 60_000)
        repo.endSession(id, now, "USER_STOPPED")
        val report = analyzer.run(settings, tz, now)
        assertTrue(report.yesterdayCovered)
        assertEquals(1, report.alerts)
        val alert = db.alertDao().observeActive().first().single { it.category == AlertCategory.NETWORK_PATTERN }
        assertEquals("test.net", alert.packageName)
        assertTrue(alert.evidenceSummary.contains("6 MB"))
        assertEquals(1, notifier.alerts.size)
        assertEquals(0, analyzer.run(settings, tz, now).alerts) // deduplicated
    }

    /* --------------------------- relay over pipes (no VPN interface needed) --------------------------- */

    private class Pipes {
        val toRelay: Array<ParcelFileDescriptor> = ParcelFileDescriptor.createPipe()
        val fromRelay: Array<ParcelFileDescriptor> = ParcelFileDescriptor.createPipe()
        val appOut = FileOutputStream(toRelay[1].fileDescriptor)
        val appIn = FileInputStream(fromRelay[0].fileDescriptor)
        private val buffer = ByteArrayOutputStream()

        /**
         * A real VPN interface delivers exactly one packet per read; a pipe is a byte stream, so the test pauses
         * after each packet to let the relay's reader take it on its own.
         */
        fun send(packet: ByteArray) {
            appOut.write(packet); appOut.flush()
            Thread.sleep(150)
        }

        /** Next packet written by the relay (the pipe is a byte stream, so packets are split by IPv4 length). */
        fun receive(timeoutMs: Long = 5_000): IpPacket {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val bytes = buffer.toByteArray()
                if (bytes.size >= 4) {
                    val len = Bytes.u16(bytes, 2)
                    if (bytes.size >= len) {
                        val packet = bytes.copyOf(len)
                        buffer.reset(); buffer.write(bytes, len, bytes.size - len)
                        assertTrue("relay wrote valid checksums", PacketBuilder.checksumsValid(packet))
                        return PacketParser.parse(packet, packet.size)!!
                    }
                }
                check(System.currentTimeMillis() < deadline) { "no packet from relay" }
                val available = appIn.available()
                if (available > 0) {
                    val chunk = ByteArray(available)
                    val n = appIn.read(chunk)
                    buffer.write(chunk, 0, n)
                } else Thread.sleep(10)
            }
        }

        fun close() { (toRelay + fromRelay).forEach { runCatching { it.close() } } }
    }

    private val localEnv = object : RelayEnvironment {
        override fun protect(socket: Socket) = true
        override fun protect(socket: DatagramSocket) = true
        override fun ownerUid(protocol: Int, srcIp: String, srcPort: Int, dstIp: String, dstPort: Int): Int? = 4242
    }

    private val app = byteArrayOf(10, 111, 0, 1)
    private val loopback = byteArrayOf(127, 0, 0, 1)

    @Test
    fun relay_tcp_handshakeDataAndClose_areRelayed_andMetadataRecorded() {
        val pipes = Pipes()
        val recorder = FlowRecorder()
        val relay = PacketRelay(FileInputStream(pipes.toRelay[0].fileDescriptor), FileOutputStream(pipes.fromRelay[1].fileDescriptor), localEnv, recorder, DnsCache())
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val received = CompletableFuture<String>()
        Thread {
            server.accept().use { s ->
                val buf = ByteArray(5)
                var got = 0
                while (got < 5) got += s.getInputStream().read(buf, got, 5 - got)
                received.complete(String(buf))
                s.getOutputStream().write("world".toByteArray())
                s.getOutputStream().flush()
            }
        }.start()
        relay.start()
        try {
            val port = server.localPort
            pipes.send(PacketBuilder.tcp(app, 40001, loopback, port, 1000, 0, TcpFlags.SYN, 65535))
            val synAck = pipes.receive()
            assertTrue(synAck.has(TcpFlags.SYN) && synAck.has(TcpFlags.ACK))
            assertEquals(1001L, synAck.ack)
            val isn = synAck.seq
            val serverNext = Seq.add(isn, 1)
            pipes.send(PacketBuilder.tcp(app, 40001, loopback, port, 1001, serverNext, TcpFlags.ACK, 65535))
            val hello = "hello".toByteArray()
            pipes.send(PacketBuilder.tcp(app, 40001, loopback, port, 1001, serverNext, TcpFlags.PSH or TcpFlags.ACK, 65535, hello, 0, hello.size))
            assertEquals("hello", received.get(5, TimeUnit.SECONDS))

            // Expect: ACK of our data, the server's "world", and the server's FIN (order of the last two may vary).
            var data: IpPacket? = null
            var fin: IpPacket? = null
            var acked = false
            while (data == null || fin == null) {
                val p = pipes.receive()
                if (p.payloadLength > 0) data = p
                if (p.has(TcpFlags.FIN)) fin = p
                if (p.ack == 1006L) acked = true
            }
            assertTrue(acked)
            assertArrayEquals("world".toByteArray(), data.payload())
            assertEquals(serverNext, data.seq)
            assertEquals(Seq.add(serverNext, 5), fin.seq)

            // App acknowledges and closes its side.
            pipes.send(PacketBuilder.tcp(app, 40001, loopback, port, 1006, Seq.add(serverNext, 6), TcpFlags.FIN or TcpFlags.ACK, 65535))
            val lastAck = pipes.receive()
            assertEquals(1007L, lastAck.ack)

            val deadline = System.currentTimeMillis() + 5_000
            var records = recorder.drainFinished()
            while (records.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(20); records = recorder.drainFinished() }
            val r = records.single()
            assertEquals(5L, r.bytesOut)
            assertEquals(5L, r.bytesIn)
            assertEquals(4242, r.uid)
            assertEquals(port, r.key.dstPort)
        } finally {
            relay.stop(); server.close(); pipes.close()
        }
    }

    @Test
    fun relay_tcp_refusedConnection_isReset() {
        val pipes = Pipes()
        val relay = PacketRelay(FileInputStream(pipes.toRelay[0].fileDescriptor), FileOutputStream(pipes.fromRelay[1].fileDescriptor), localEnv, FlowRecorder(), DnsCache())
        val closedPort = ServerSocket(0).use { it.localPort }
        relay.start()
        try {
            pipes.send(PacketBuilder.tcp(app, 40002, loopback, closedPort, 7, 0, TcpFlags.SYN, 65535))
            val rst = pipes.receive()
            assertTrue(rst.has(TcpFlags.RST))
            assertEquals(8L, rst.ack)
        } finally {
            relay.stop(); pipes.close()
        }
    }

    @Test
    fun relay_udp_roundTrip() {
        val pipes = Pipes()
        val recorder = FlowRecorder()
        val relay = PacketRelay(FileInputStream(pipes.toRelay[0].fileDescriptor), FileOutputStream(pipes.fromRelay[1].fileDescriptor), localEnv, recorder, DnsCache())
        val echo = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        Thread {
            val buf = ByteArray(100)
            val packet = DatagramPacket(buf, buf.size)
            echo.receive(packet)
            echo.send(DatagramPacket(packet.data, packet.length, packet.socketAddress))
        }.start()
        relay.start()
        try {
            val ping = "ping".toByteArray()
            pipes.send(PacketBuilder.udp(app, 40003, loopback, echo.localPort, ping, 0, ping.size))
            val reply = pipes.receive()
            assertEquals(Proto.UDP, reply.protocol)
            assertEquals(echo.localPort, reply.srcPort)
            assertEquals(40003, reply.dstPort)
            assertEquals("10.111.0.1", reply.dstAddress)
            assertArrayEquals(ping, reply.payload())
            assertNull(recorder.drainFinished().firstOrNull()) // still open until idle
        } finally {
            relay.stop(); echo.close(); pipes.close()
        }
        assertNotEquals(0, recorder.drainFinished().size) // closed when the relay stopped
    }
}
