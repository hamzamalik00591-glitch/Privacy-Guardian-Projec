package com.example.privacyguardian.services.vpn

import android.util.Log
import com.example.privacyguardian.services.vpn.packet.DnsMessage
import com.example.privacyguardian.services.vpn.packet.IpPacket
import com.example.privacyguardian.services.vpn.packet.PacketBuilder
import com.example.privacyguardian.services.vpn.packet.PacketParser
import com.example.privacyguardian.services.vpn.packet.Proto
import com.example.privacyguardian.services.vpn.packet.Seq
import com.example.privacyguardian.services.vpn.packet.TcpFlags
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

/** What the relay needs from Android: socket protection (bypass the VPN) and connection ownership. */
interface RelayEnvironment {
    fun protect(socket: Socket): Boolean
    fun protect(socket: DatagramSocket): Boolean
    /** Owner UID of the app's connection, or null when Android cannot tell (API < 29, lookup failed). */
    fun ownerUid(protocol: Int, srcIp: String, srcPort: Int, dstIp: String, dstPort: Int): Int?
}

/**
 * User-space relay for the local VPN. Packets the apps send into the VPN interface are re-sent through
 * ordinary sockets that Privacy Guardian opens and protects (so they bypass the VPN), and replies are
 * written back as packets. This keeps every connection working while only metadata is recorded:
 * addresses, ports, protocol, byte counts, timing and DNS names. Payloads are copied byte-for-byte and never
 * inspected (TLS stays end-to-end encrypted; nothing is decrypted). DNS messages are parsed only for names.
 *
 * Coverage: IPv4 TCP and UDP. Other IPv4 protocols (e.g. ICMP ping) are dropped; IPv6 is not routed into
 * the VPN at all, so it is neither seen nor affected.
 *
 * TCP is terminated locally with a deliberately simple implementation: the link to the app is the local
 * VPN interface (no loss), so there is no retransmission; flow control uses the app's advertised window
 * (no window scaling is offered) and our pending-write buffer.
 */
class PacketRelay(
    private val tunIn: FileInputStream,
    private val tunOut: FileOutputStream,
    private val env: RelayEnvironment,
    private val recorder: FlowRecorder,
    private val dns: DnsCache,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val selector: Selector = Selector.open()
    private val inbound = ConcurrentLinkedQueue<ByteArray>()
    private val tcp = HashMap<FlowKey, TcpConn>()
    private val udp = HashMap<FlowKey, UdpConn>()
    private val tcpRead = ByteBuffer.allocate(MAX_SEGMENT)
    private val udpRead = ByteBuffer.allocate(MAX_UDP)
    private val random = SecureRandom()

    @Volatile private var running = false
    private var readerThread: Thread? = null
    private var relayThread: Thread? = null

    /** Packets dropped because they were not IPv4 TCP/UDP (or malformed). */
    @Volatile var unsupportedPackets: Long = 0
        private set
    @Volatile var activeConnections: Int = 0
        private set

    /** Called on the relay thread if the VPN interface fails, so the service can stop. */
    var onFailure: ((Throwable) -> Unit)? = null

    fun start() {
        running = true
        readerThread = thread(name = "pg-vpn-tun", isDaemon = true) { readLoop() }
        relayThread = thread(name = "pg-vpn-relay", isDaemon = true) { relayLoop() }
    }

    /** Stops the relay. The caller closes the VPN file descriptor afterwards, which ends the reader thread. */
    fun stop() {
        running = false
        selector.wakeup()
        relayThread?.join(STOP_TIMEOUT_MS)
    }

    private fun readLoop() {
        val buf = ByteArray(MAX_PACKET)
        while (running) {
            val n = try {
                tunIn.read(buf)
            } catch (e: IOException) {
                if (running) onFailure?.invoke(e)
                break
            }
            if (n < 0) break
            if (n == 0) continue
            inbound.add(buf.copyOf(n))
            selector.wakeup()
        }
    }

    private fun relayLoop() {
        var lastSweep = 0L
        try {
            while (running) {
                selector.select(SELECT_TIMEOUT_MS)
                while (true) {
                    val packet = inbound.poll() ?: break
                    handleFromApp(packet)
                }
                val keys = selector.selectedKeys().iterator()
                while (keys.hasNext()) {
                    val key = keys.next()
                    keys.remove()
                    if (!key.isValid) continue
                    when (val c = key.attachment()) {
                        is TcpConn -> onTcpReady(c, key)
                        is UdpConn -> onUdpReady(c)
                    }
                }
                val now = clock()
                if (now - lastSweep >= SWEEP_INTERVAL_MS) {
                    sweep(now); lastSweep = now
                }
                activeConnections = tcp.size + udp.size
            }
        } catch (e: Exception) {
            Log.w(TAG, "Relay loop stopped", e)
            if (running) onFailure?.invoke(e)
        } finally {
            closeEverything()
        }
    }

    private fun handleFromApp(bytes: ByteArray) {
        val p = PacketParser.parse(bytes, bytes.size)
        if (p == null) {
            unsupportedPackets++; return
        }
        try {
            if (p.protocol == Proto.TCP) onTcpFromApp(p) else onUdpFromApp(p)
        } catch (e: IOException) {
            Log.d(TAG, "Packet handling failed: ${e.message}")
        }
    }

    /* ------------------------------------------------ UDP ------------------------------------------------ */

    private class UdpConn(
        val key: FlowKey, val channel: DatagramChannel,
        val clientIp: ByteArray, val clientPort: Int, val serverIp: ByteArray, val serverPort: Int,
        var lastActivity: Long
    )

    private fun onUdpFromApp(p: IpPacket) {
        val now = clock()
        val key = FlowKey(Proto.UDP, p.srcAddress, p.srcPort, p.dstAddress, p.dstPort)
        var c = udp[key]
        if (c == null) {
            val ch = DatagramChannel.open()
            if (!env.protect(ch.socket())) {
                ch.close(); return
            }
            ch.configureBlocking(false)
            ch.connect(InetSocketAddress(InetAddress.getByAddress(p.dstIp), p.dstPort))
            c = UdpConn(key, ch, p.srcIp, p.srcPort, p.dstIp, p.dstPort, now)
            ch.register(selector, SelectionKey.OP_READ, c)
            udp[key] = c
            val name = if (p.dstPort == DNS_PORT) DnsMessage.parse(p.raw, p.payloadOffset, p.payloadLength)?.questionName
            else dns.nameFor(p.dstAddress)
            recorder.open(key, env.ownerUid(Proto.UDP, p.srcAddress, p.srcPort, p.dstAddress, p.dstPort), name, now)
        }
        c.lastActivity = now
        try {
            c.channel.write(ByteBuffer.wrap(p.raw, p.payloadOffset, p.payloadLength))
            recorder.addOut(key, p.payloadLength)
        } catch (e: IOException) {
            closeUdp(c)
        }
    }

    private fun onUdpReady(c: UdpConn) {
        udpRead.clear()
        val n = try {
            c.channel.read(udpRead)
        } catch (e: IOException) {
            closeUdp(c); return
        }
        if (n <= 0) return
        c.lastActivity = clock()
        if (c.serverPort == DNS_PORT) {
            DnsMessage.parse(udpRead.array(), 0, n)?.let { info ->
                val q = info.questionName
                if (info.isResponse && q != null) info.ipv4Answers.forEach { dns.put(it, q) }
            }
        }
        writeToApp(PacketBuilder.udp(c.serverIp, c.serverPort, c.clientIp, c.clientPort, udpRead.array(), 0, n))
        recorder.addIn(c.key, n)
    }

    private fun closeUdp(c: UdpConn) {
        runCatching { c.channel.close() }
        udp.remove(c.key)
        recorder.close(c.key, clock())
    }

    /* ------------------------------------------------ TCP ------------------------------------------------ */

    private enum class TcpState { CONNECTING, SYN_RECEIVED, ESTABLISHED }

    private class TcpConn(
        val key: FlowKey, val channel: SocketChannel,
        val clientIp: ByteArray, val clientPort: Int, val serverIp: ByteArray, val serverPort: Int
    ) {
        var state = TcpState.CONNECTING
        /** Next sequence number we send to the app. */
        var mySeq = 0L
        /** Highest of our sequence numbers the app acknowledged. */
        var appAcked = 0L
        /** Next sequence number expected from the app (our ACK value). */
        var appNext = 0L
        var appWindow = 0
        val pending = ArrayDeque<ByteBuffer>()
        var pendingBytes = 0
        var appFin = false
        var serverEof = false
        var outputShut = false
        var lastAdvertisedWindow = MAX_WINDOW
        var lastActivity = 0L
        var selKey: SelectionKey? = null
    }

    private fun onTcpFromApp(p: IpPacket) {
        val key = FlowKey(Proto.TCP, p.srcAddress, p.srcPort, p.dstAddress, p.dstPort)
        val c = tcp[key]
        if (p.has(TcpFlags.RST)) {
            c?.let { closeTcp(it) }; return
        }
        if (c == null) {
            if (p.has(TcpFlags.SYN) && !p.has(TcpFlags.ACK)) openTcp(p, key) else resetUnknown(p)
            return
        }
        c.lastActivity = clock()
        if (p.has(TcpFlags.SYN)) {
            // Retransmitted SYN: repeat our SYN-ACK if we already sent it.
            if (c.state == TcpState.SYN_RECEIVED) sendSynAck(c, retransmit = true)
            return
        }
        if (p.has(TcpFlags.ACK)) {
            if (Seq.diff(p.ack, c.appAcked) > 0 && Seq.diff(p.ack, c.mySeq) <= 0) c.appAcked = p.ack
            c.appWindow = p.window
            if (c.state == TcpState.SYN_RECEIVED && p.ack == c.mySeq) c.state = TcpState.ESTABLISHED
        }
        var needAck = false
        if (p.payloadLength > 0) {
            if (p.seq == c.appNext && !c.appFin && c.state == TcpState.ESTABLISHED) {
                c.pending.add(ByteBuffer.wrap(p.payload()))
                c.pendingBytes += p.payloadLength
                c.appNext = Seq.add(c.appNext, p.payloadLength.toLong())
                recorder.addOut(key, p.payloadLength)
            }
            needAck = true // also re-acknowledges duplicates and out-of-order segments
        }
        if (p.has(TcpFlags.FIN)) {
            val finSeq = Seq.add(p.seq, p.payloadLength.toLong())
            if (finSeq == c.appNext && !c.appFin) {
                c.appFin = true
                c.appNext = Seq.add(c.appNext, 1)
            }
            needAck = true
        }
        flushToServer(c)
        if (needAck) sendAck(c)
        updateInterest(c)
        maybeFinish(c)
    }

    private fun openTcp(p: IpPacket, key: FlowKey) {
        val ch = SocketChannel.open()
        if (!env.protect(ch.socket())) {
            ch.close(); resetUnknown(p); return
        }
        ch.configureBlocking(false)
        val c = TcpConn(key, ch, p.srcIp, p.srcPort, p.dstIp, p.dstPort)
        c.mySeq = (random.nextInt().toLong() and 0x3FFFFFFFL)
        c.appAcked = c.mySeq
        c.appNext = Seq.add(p.seq, 1)
        c.appWindow = p.window
        c.lastActivity = clock()
        tcp[key] = c
        recorder.open(key, env.ownerUid(Proto.TCP, p.srcAddress, p.srcPort, p.dstAddress, p.dstPort), dns.nameFor(p.dstAddress), c.lastActivity)
        val connected = try {
            ch.connect(InetSocketAddress(InetAddress.getByAddress(p.dstIp), p.dstPort))
        } catch (e: IOException) {
            resetConn(c); return
        }
        c.selKey = ch.register(selector, if (connected) 0 else SelectionKey.OP_CONNECT, c)
        if (connected) onConnected(c)
    }

    private fun onConnected(c: TcpConn) {
        sendSynAck(c, retransmit = false)
        c.state = TcpState.SYN_RECEIVED
        updateInterest(c)
    }

    private fun onTcpReady(c: TcpConn, key: SelectionKey) {
        try {
            if (key.isConnectable) {
                if (c.channel.finishConnect()) onConnected(c)
            }
            if (key.isValid && key.isReadable) readFromServer(c)
            if (key.isValid && key.isWritable) flushToServer(c)
        } catch (e: IOException) {
            resetConn(c); return
        }
        if (tcp[c.key] === c) {
            updateInterest(c)
            maybeFinish(c)
        }
    }

    private fun readFromServer(c: TcpConn) {
        val inFlight = Seq.diff(c.mySeq, c.appAcked).toInt()
        val room = minOf(MAX_SEGMENT, c.appWindow - inFlight)
        if (room <= 0) return
        tcpRead.clear()
        tcpRead.limit(room)
        val n = c.channel.read(tcpRead)
        c.lastActivity = clock()
        if (n > 0) {
            writeToApp(
                PacketBuilder.tcp(
                    c.serverIp, c.serverPort, c.clientIp, c.clientPort, c.mySeq, c.appNext,
                    TcpFlags.PSH or TcpFlags.ACK, ourWindow(c), tcpRead.array(), 0, n
                )
            )
            c.mySeq = Seq.add(c.mySeq, n.toLong())
            recorder.addIn(c.key, n)
        } else if (n < 0 && !c.serverEof) {
            c.serverEof = true
            writeToApp(
                PacketBuilder.tcp(
                    c.serverIp, c.serverPort, c.clientIp, c.clientPort, c.mySeq, c.appNext,
                    TcpFlags.FIN or TcpFlags.ACK, ourWindow(c)
                )
            )
            c.mySeq = Seq.add(c.mySeq, 1)
        }
    }

    private fun flushToServer(c: TcpConn) {
        if (c.state == TcpState.CONNECTING) return
        val before = c.pendingBytes
        while (c.pending.isNotEmpty()) {
            val head = c.pending.peekFirst()!!
            val written = c.channel.write(head)
            c.pendingBytes -= written
            if (head.hasRemaining()) break
            c.pending.removeFirst()
        }
        if (c.pending.isEmpty() && c.appFin && !c.outputShut) {
            runCatching { c.channel.shutdownOutput() }
            c.outputShut = true
        }
        // Window update once a nearly full buffer has drained.
        if (before > c.pendingBytes && c.lastAdvertisedWindow < MAX_WINDOW / 4 && ourWindow(c) >= MAX_WINDOW / 2) sendAck(c)
    }

    private fun updateInterest(c: TcpConn) {
        val key = c.selKey ?: return
        if (!key.isValid) return
        var ops = 0
        if (c.state == TcpState.CONNECTING) {
            ops = SelectionKey.OP_CONNECT
        } else {
            if (c.state == TcpState.ESTABLISHED && !c.serverEof && Seq.diff(c.mySeq, c.appAcked) < c.appWindow) ops = ops or SelectionKey.OP_READ
            if (c.pending.isNotEmpty()) ops = ops or SelectionKey.OP_WRITE
        }
        key.interestOps(ops)
    }

    private fun maybeFinish(c: TcpConn) {
        if (c.appFin && c.serverEof && c.pending.isEmpty() && c.appAcked == c.mySeq) closeTcp(c)
    }

    private fun ourWindow(c: TcpConn): Int = (MAX_WINDOW - c.pendingBytes).coerceAtLeast(0)

    private fun sendSynAck(c: TcpConn, retransmit: Boolean) {
        val seq = if (retransmit) Seq.add(c.mySeq, -1) else c.mySeq
        writeToApp(
            PacketBuilder.tcp(
                c.serverIp, c.serverPort, c.clientIp, c.clientPort, seq, c.appNext,
                TcpFlags.SYN or TcpFlags.ACK, ourWindow(c), mss = MAX_SEGMENT
            )
        )
        if (!retransmit) c.mySeq = Seq.add(c.mySeq, 1)
    }

    private fun sendAck(c: TcpConn) {
        val window = ourWindow(c)
        c.lastAdvertisedWindow = window
        writeToApp(PacketBuilder.tcp(c.serverIp, c.serverPort, c.clientIp, c.clientPort, c.mySeq, c.appNext, TcpFlags.ACK, window))
    }

    /** Tells the app the connection failed (e.g. the server refused it) and forgets it. */
    private fun resetConn(c: TcpConn) {
        writeToApp(
            PacketBuilder.tcp(c.serverIp, c.serverPort, c.clientIp, c.clientPort, c.mySeq, c.appNext, TcpFlags.RST or TcpFlags.ACK, 0)
        )
        closeTcp(c)
    }

    /** RST for a segment that belongs to no known connection (RFC 793 reset generation). */
    private fun resetUnknown(p: IpPacket) {
        val packet = if (p.has(TcpFlags.ACK)) {
            PacketBuilder.tcp(p.dstIp, p.dstPort, p.srcIp, p.srcPort, p.ack, 0, TcpFlags.RST, 0)
        } else {
            var len = p.payloadLength.toLong()
            if (p.has(TcpFlags.SYN)) len++
            if (p.has(TcpFlags.FIN)) len++
            PacketBuilder.tcp(p.dstIp, p.dstPort, p.srcIp, p.srcPort, 0, Seq.add(p.seq, len), TcpFlags.RST or TcpFlags.ACK, 0)
        }
        writeToApp(packet)
    }

    private fun closeTcp(c: TcpConn) {
        runCatching { c.channel.close() }
        c.selKey?.cancel()
        if (tcp[c.key] === c) tcp.remove(c.key)
        recorder.close(c.key, clock())
    }

    /* ---------------------------------------------- shared ----------------------------------------------- */

    private fun sweep(now: Long) {
        udp.values.toList().forEach { c ->
            val idle = if (c.serverPort == DNS_PORT) DNS_IDLE_MS else UDP_IDLE_MS
            if (now - c.lastActivity > idle) closeUdp(c)
        }
        tcp.values.toList().forEach { c ->
            val idle = now - c.lastActivity
            val limit = when {
                c.state != TcpState.ESTABLISHED -> HANDSHAKE_TIMEOUT_MS
                c.appFin || c.serverEof -> HALF_CLOSED_TIMEOUT_MS
                else -> TCP_IDLE_MS
            }
            if (idle > limit) resetConn(c)
        }
    }

    private fun writeToApp(packet: ByteArray) {
        try {
            tunOut.write(packet)
        } catch (e: IOException) {
            if (running) {
                running = false
                onFailure?.invoke(e)
            }
        }
    }

    private fun closeEverything() {
        tcp.values.toList().forEach { runCatching { it.channel.close() } }
        udp.values.toList().forEach { runCatching { it.channel.close() } }
        tcp.clear(); udp.clear()
        recorder.closeAll(clock())
        runCatching { selector.close() }
        activeConnections = 0
    }

    companion object {
        private const val TAG = "PacketRelay"
        const val MAX_SEGMENT = 1400
        const val MAX_WINDOW = 65_535
        const val MTU = 1500
        private const val MAX_PACKET = 32_767
        private const val MAX_UDP = 65_535
        private const val DNS_PORT = 53
        private const val SELECT_TIMEOUT_MS = 500L
        private const val SWEEP_INTERVAL_MS = 1_000L
        private const val DNS_IDLE_MS = 15_000L
        private const val UDP_IDLE_MS = 60_000L
        private const val HANDSHAKE_TIMEOUT_MS = 30_000L
        private const val HALF_CLOSED_TIMEOUT_MS = 60_000L
        private const val TCP_IDLE_MS = 2 * 60 * 60_000L
        private const val STOP_TIMEOUT_MS = 2_000L
    }
}
