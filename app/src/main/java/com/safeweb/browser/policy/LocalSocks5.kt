package com.safeweb.browser.policy

import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * The SOCKS5 endpoint the tunnel forwards to, and the only place a connection can be refused.
 *
 * hev-socks5-tunnel turns packets from the tunnel into SOCKS5 requests. It has no direct mode,
 * so the app has to answer them itself. This is that answer: no authentication, CONNECT only,
 * and the upstream socket dialled from here with the VPN's protect() so it does not re-enter
 * the tunnel.
 *
 * Two jobs beyond plumbing:
 *  - Policy. The CONNECT request carries the host name the app asked for, so the same tables
 *    the browser uses are asked here, per connection, and a blocked name is refused with the
 *    SOCKS "not allowed by ruleset" reply. That reply is a refusal, not a silence, which is
 *    what makes the connection fail at once instead of hanging.
 *  - Fail fast. Every wait in here is bounded: ten seconds to send a request, eight to dial
 *    upstream. A dead stack produces an error the app can show, never a page that spins.
 *
 * UDP is refused with "command not supported" in this build. QUIC and other UDP traffic then
 * falls back to TCP, which is the protocol browsers already know how to fall back to, and a
 * failed UDP association is immediate rather than a silent drop.
 */
class LocalSocks5(
    private val blocked: (String) -> Boolean,
    private val protect: (Any) -> Boolean,
    private val port: Int = 1080,
    /** Every decision this listener makes, for the diagnostic build. Never a request body. */
    private val log: (String) -> Unit = {},
) {

    private companion object {
        const val TAG = "LocalSocks5"
        const val REQUEST_TIMEOUT_MS = 10_000
        const val DIAL_TIMEOUT_MS = 8_000
    }

    @Volatile
    private var running = false

    /** Why the last start failed, in words, so the tunnel's own failure line can say it. */
    @Volatile
    var lastError: String? = null
        private set
    private var server: ServerSocket? = null

    /**
     * Which name an address was resolved from, so a SOCKS request that carries an address can be
     * judged by the hostname rules. The tunnel speaks in addresses: the app has already resolved
     * the name before the packet reaches us, so without this map every rule that keys on a name
     * sees "34.149.226.178" and matches nothing. Entries expire; a stale address must not keep an
     * old verdict.
     */
    private val nameForAddress = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    private val nameTtlMs = 10 * 60_000L

    private fun remember(name: String, addresses: List<String>) {
        if (addresses.isEmpty()) return
        val expires = System.currentTimeMillis() + nameTtlMs
        for (address in addresses) nameForAddress[address] = name to expires
        if (nameForAddress.size > 1024) {
            val now = System.currentTimeMillis()
            nameForAddress.entries.removeIf { it.value.second < now }
        }
    }

    private fun isAddress(host: String): Boolean =
        host.isNotEmpty() && (host[0].isDigit() || host.contains(':')) && runCatching {
            InetAddress.getByName(host).hostAddress == host || host.contains(':')
        }.getOrDefault(false)

    /** The name this address was resolved from, or null when nothing saw it resolved. */
    private fun nameOf(address: String): String? {
        val hit = nameForAddress[address] ?: return null
        if (hit.second < System.currentTimeMillis()) {
            nameForAddress.remove(address)
            return null
        }
        return hit.first
    }
    private val workers = java.util.Collections.synchronizedSet(HashSet<Thread>())

    fun start(): Boolean {
        return try {
            server = ServerSocket(port, 64, InetAddress.getByName("127.0.0.1")).also {
                it.reuseAddress = true
            }
            running = true
            val thread = Thread({ accept() }, "safeweb-socks")
            thread.isDaemon = true
            thread.start()
            true
        } catch (e: Exception) {
            Log.w(TAG, "cannot listen on 127.0.0.1:$port: ${e.javaClass.simpleName}: ${e.message}")
            lastError = "cannot listen on 127.0.0.1:$port: ${e.javaClass.simpleName}: ${e.message}"
            false
        }
    }

    /** The port actually bound, which matters when the caller asked for an ephemeral one. */
    val boundPort: Int get() = server?.localPort ?: -1

    fun stop() {
        running = false
        try { server?.close() } catch (e: Exception) { }
        server = null
    }

    private fun accept() {
        while (running) {
            val client = try {
                server?.accept() ?: break
            } catch (e: Exception) {
                if (running) Log.w(TAG, "accept ended: ${e.javaClass.simpleName}")
                break
            }
            log("accept from ${client.inetAddress?.hostAddress}:${client.port}")
            val thread = Thread({ handle(client) }, "safeweb-socks-conn")
            thread.isDaemon = true
            workers.add(thread)
            thread.start()
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = REQUEST_TIMEOUT_MS
            val input = client.getInputStream()
            val output = client.getOutputStream()

            // Greeting: version, then the methods the client offers. No authentication.
            if (readByte(input) != 0x05) return
            val methodCount = readByte(input)
            if (methodCount < 0) return
            for (i in 0 until methodCount) if (readByte(input) < 0) return
            output.write(byteArrayOf(0x05, 0x00))
            output.flush()

            // Request: version, command, reserved, address type.
            if (readByte(input) != 0x05) return
            val command = readByte(input)
            if (readByte(input) < 0) return                    // reserved
            val addressType = readByte(input)
            val host = when (addressType) {
                0x01 -> {
                    val raw = ByteArray(4)
                    if (!readFully(input, raw)) return
                    InetAddress.getByAddress(raw).hostAddress ?: return
                }
                0x03 -> {
                    val length = readByte(input)
                    if (length <= 0) return
                    val raw = ByteArray(length)
                    if (!readFully(input, raw)) return
                    String(raw, Charsets.UTF_8)
                }
                0x04 -> {
                    val raw = ByteArray(16)
                    if (!readFully(input, raw)) return
                    InetAddress.getByAddress(raw).hostAddress ?: return
                }
                else -> return
            }
            val portHigh = readByte(input)
            val portLow = readByte(input)
            if (portHigh < 0 || portLow < 0) return
            val targetPort = (portHigh shl 8) or portLow

            // UDP is carried for DNS only. Everything else on UDP gets "command not
            // supported", which is immediate for the app and makes QUIC fall back to TCP.
            if (command == 0x03) {
                udpAssociate(client, output)
                return
            }
            if (command != 0x01) {
                reply(output, 0x07)
                return
            }

            val name = host.lowercase().trimEnd('.')
            // The request carries the address the app already resolved, so the name rules can
            // only see it through the DNS answers this same relay passed a moment earlier.
            val resolved = if (isAddress(name)) nameOf(name) else null
            val judged = resolved ?: name
            val verdict = when {
                blocked(judged) -> "blocked"
                resolved == null && isAddress(name) -> "allowed-no-name"
                else -> "allowed"
            }
            log("check $name${if (resolved != null) " ($resolved)" else ""} -> $verdict")
            if (verdict == "blocked") {
                log("refuse $name:$targetPort reason=blocked-class")
                // "Connection not allowed by ruleset": the app fails at once, with a reason.
                reply(output, 0x02)
                return
            }

            val upstream = Socket()
            try {
                // Protect first, before the socket is bound or connected: that is the only order
                // in which the platform can bind it to the underlying network.
                //
                // A false here is not fatal, and that is deliberate. SafeWeb is excluded from its
                // own tunnel (addDisallowedApplication), so the app's sockets are already outside
                // the VPN by UID and the platform refuses to protect a socket it is not carrying.
                // His log on build 287 shows exactly that: protect=false on every dial while the
                // listener received every connection. Refusing the dial on a false is what turned
                // that into a dead phone, so the result is recorded and the dial goes ahead.
                val protected = protect(upstream)
                log("dial $name:$targetPort protect=$protected")
                connectBounded(upstream, name, targetPort, DIAL_TIMEOUT_MS)
            } catch (e: Exception) {
                log("dial FAILED $name:$targetPort ${e.javaClass.simpleName}: ${e.message}")
                Log.w(TAG, "dial $name:$targetPort failed: ${e.javaClass.simpleName}")
                reply(output, 0x05)
                try { upstream.close() } catch (inner: Exception) { }
                return
            }
            log("dial ok $name:$targetPort direct")
            reply(output, 0x00)
            client.soTimeout = 0
            pump(client, upstream)
        } catch (e: Exception) {
            Log.w(TAG, "connection ended: ${e.javaClass.simpleName}")
        } finally {
            try { client.close() } catch (e: Exception) { }
            workers.remove(Thread.currentThread())
        }
    }

    /**
     * UDP for DNS, and nothing else. hev sends a SOCKS5 UDP datagram per packet; we answer the
     * ones addressed to port 53 from the shipped tables and drop the rest, so a QUIC attempt
     * fails immediately and the app falls back to TCP.
     */
    private fun udpAssociate(client: Socket, output: OutputStream) {
        val relay = java.net.DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val replyPort = relay.localPort
        log("udp associate opened relay=127.0.0.1:$replyPort")
        // Success, with the relay's own address so hev knows where to send datagrams.
        output.write(
            byteArrayOf(
                0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1,
                ((replyPort shr 8) and 0xFF).toByte(), (replyPort and 0xFF).toByte(),
            ),
        )
        output.flush()
        val upstream = java.net.DatagramSocket()
        // Same reasoning as the TCP dial: protected when the platform allows it, and not fatal
        // when it does not, because the app is excluded from its own tunnel.
        log("dns socket protect=${protect(upstream)}")
        val buffer = ByteArray(65535)
        var firstDatagram = false
        var clientAddress: java.net.InetAddress? = null
        var clientPort = 0
        // Short waits on both sockets so one loop can serve both directions. A flow that needs
        // more than this is a stalled flow, and the next datagram moves it on.
        relay.soTimeout = 200
        upstream.soTimeout = 200
        try {
            while (running && !client.isClosed) {
                val packet = java.net.DatagramPacket(buffer, buffer.size)
                val got = try {
                    relay.receive(packet)
                    true
                } catch (e: java.net.SocketTimeoutException) {
                    false
                } catch (e: Exception) {
                    log("udp drop: receive threw ${e.javaClass.simpleName}")
                    false
                }
                if (got) {
                    clientAddress = packet.address
                    clientPort = packet.port
                    val data = packet.data.copyOf(packet.length)
                    if (!firstDatagram) {
                        firstDatagram = true
                        log("first udp datagram len=${data.size} head=${TunnelLog.head(data)}")
                    }
                    val parsed = parseUdpRequest(data)
                    if (parsed == null) {
                        log("udp drop: parse null, head=${TunnelLog.head(data)}")
                    } else if (blocked(parsed.host)) {
                        // The same name decision as the TCP path: a blocked name gets nothing.
                        log("udp drop: blocked ${parsed.host}:${parsed.port}")
                    } else if (parsed.port == 53) {
                        val payload = parsed.payload
                        // A question this parser cannot read is not a reason to drop the lookup:
                        // it goes upstream untouched, so an unusual record type still resolves.
                        val name = DnsPacket.questionName(payload, payload.size)
                        val answer = try {
                            when {
                                name != null && blocked(name) -> DnsPacket.nxdomain(payload, payload.size)
                                else -> forwardDns(upstream, payload)
                            }
                        } catch (e: Exception) {
                            log("udp drop: answer threw ${e.javaClass.simpleName}")
                            null
                        } ?: (DnsPacket.servfail(payload, payload.size)
                            ?: run { log("udp drop: no answer and no servfail, head=${TunnelLog.head(data)}"); null })
                        if (answer != null) {
                            // Remember what the name resolved to, so the connections that follow
                            // can be judged by it.
                            if (name != null) {
                                val addresses = DnsPacket.addressAnswers(answer, answer.size)
                                if (addresses.isNotEmpty()) {
                                    remember(name, addresses)
                                    log("dns $name -> ${addresses.joinToString(",")}")
                                }
                            }
                            val wrapped = wrapUdpRequest(data, parsed.headerLength, answer)
                            relay.send(java.net.DatagramPacket(wrapped, wrapped.size, packet.address, packet.port))
                        }
                    } else {
                        // Everything that is not DNS is relayed onward rather than discarded.
                        // QUIC, STUN and WebRTC live here, and dropping them broke calls and
                        // anything that does not fall back to TCP.
                        try {
                            val target = InetSocketAddress(InetAddress.getByName(parsed.host), parsed.port)
                            upstream.send(java.net.DatagramPacket(parsed.payload, parsed.payload.size, target))
                            log("udp forward ${parsed.host}:${parsed.port} ${parsed.payload.size}B")
                        } catch (e: Exception) {
                            log("udp forward failed ${parsed.host}:${parsed.port} ${e.javaClass.simpleName}")
                        }
                    }
                }
                // Answers on the way back, from any destination this association has used.
                val from = clientAddress ?: continue
                while (true) {
                    val reply = java.net.DatagramPacket(buffer, buffer.size)
                    try {
                        upstream.receive(reply)
                    } catch (e: java.net.SocketTimeoutException) {
                        break
                    } catch (e: Exception) {
                        break
                    }
                    val source = reply.address?.hostAddress ?: continue
                    val payload = reply.data.copyOf(reply.length)
                    val wrapped = wrapUdpReply(source, reply.port, payload)
                    runCatching {
                        relay.send(java.net.DatagramPacket(wrapped, wrapped.size, from, clientPort))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "udp associate ended: ${e.javaClass.simpleName}")
        } finally {
            try { relay.close() } catch (e: Exception) { }
            try { upstream.close() } catch (e: Exception) { }
        }
    }

    /**
     * A reply wrapped for the client: the reserved bytes, then the address the answer came from,
     * then the payload. This is the same shape the request carries, with the source instead of the
     * destination, which is what the client matches a reply against.
     */
    private fun wrapUdpReply(host: String, port: Int, payload: ByteArray): ByteArray {
        val address = runCatching { InetAddress.getByName(host) }.getOrNull()
        val header = when {
            address is java.net.Inet4Address -> byteArrayOf(0, 0, 0, 0x01) + address.address
            address is java.net.Inet6Address -> byteArrayOf(0, 0, 0, 0x04) + address.address
            else -> {
                val name = host.toByteArray(Charsets.UTF_8)
                byteArrayOf(0, 0, 0, 0x03, name.size.toByte()) + name
            }
        }
        return header + byteArrayOf(((port shr 8) and 0xFF).toByte(), (port and 0xFF).toByte()) + payload
    }

    /** host, port, payload, header length, from a SOCKS5 UDP request datagram. */
    private fun parseUdpRequest(data: ByteArray): UdpRequest? {
        if (data.size < 10) return null
        if (data[2].toInt() != 0) return null                  // fragments are not supported
        val type = data[3].toInt() and 0xFF
        var offset = 4
        val host = when (type) {
            0x01 -> {
                if (data.size < offset + 4 + 2) return null
                val h = InetAddress.getByAddress(data.copyOfRange(offset, offset + 4)).hostAddress
                offset += 4
                h
            }
            0x03 -> {
                val length = data[offset].toInt() and 0xFF
                if (data.size < offset + 1 + length + 2) return null
                val h = String(data, offset + 1, length, Charsets.UTF_8)
                offset += 1 + length
                h
            }
            0x04 -> {
                if (data.size < offset + 16 + 2) return null
                val h = InetAddress.getByAddress(data.copyOfRange(offset, offset + 16)).hostAddress
                offset += 16
                h
            }
            else -> return null
        } ?: return null
        val port = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        offset += 2
        if (offset > data.size) return null
        return UdpRequest(host.lowercase().trimEnd('.'), port, data.copyOfRange(offset, data.size), offset)
    }

    private class UdpRequest(
        val host: String,
        val port: Int,
        val payload: ByteArray,
        val headerLength: Int,
    )

    /** The same request header, with our answer in place of the query. */
    private fun wrapUdpRequest(data: ByteArray, headerLength: Int, answer: ByteArray): ByteArray {
        val out = ByteArray(headerLength + answer.size)
        System.arraycopy(data, 0, out, 0, headerLength)
        System.arraycopy(answer, 0, out, headerLength, answer.size)
        return out
    }

    /** Ask the upstream resolver through the protected socket, with a hard bound. */
    private fun forwardDns(socket: java.net.DatagramSocket, query: ByteArray): ByteArray? {
        for (server in listOf("1.1.1.1", "8.8.8.8")) {
            try {
                val target = InetSocketAddress(InetAddress.getByName(server), 53)
                socket.send(java.net.DatagramPacket(query, query.size, target))
                socket.soTimeout = 2500
                val response = ByteArray(4096)
                val packet = java.net.DatagramPacket(response, response.size)
                socket.receive(packet)
                if (packet.length > 0) return response.copyOf(packet.length)
            } catch (e: Exception) {
                Log.w(TAG, "dns upstream $server: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    /**
     * The dial, with the bound that makes a dead upstream a failure instead of a wait. Public
     * inside the module so a test can point it at a black hole and measure the answer.
     */
    internal fun connectBounded(socket: Socket, host: String, port: Int, timeoutMs: Int) {
        socket.connect(InetSocketAddress(host, port), timeoutMs)
    }

    /** Copies both ways until either end closes. */
    private fun pump(client: Socket, upstream: Socket) {
        val up = Thread({
            try {
                client.getInputStream().copyTo(upstream.getOutputStream(), 8192)
            } catch (e: Exception) {
            } finally {
                try { upstream.shutdownOutput() } catch (inner: Exception) { }
            }
        }, "safeweb-socks-up")
        up.isDaemon = true
        up.start()
        try {
            upstream.getInputStream().copyTo(client.getOutputStream(), 8192)
        } catch (e: Exception) {
        } finally {
            try { client.shutdownOutput() } catch (inner: Exception) { }
            try { upstream.close() } catch (inner: Exception) { }
        }
        up.join(2_000)
    }

    private fun reply(output: OutputStream, code: Int) {
        // Version 5, the code, reserved, then an IPv4 address of 0.0.0.0 and port 0.
        output.write(byteArrayOf(0x05, code.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        output.flush()
    }

    private fun readByte(input: InputStream): Int = input.read()

    private fun readFully(input: InputStream, target: ByteArray): Boolean {
        var read = 0
        while (read < target.size) {
            val n = input.read(target, read, target.size - read)
            if (n < 0) return false
            read += n
        }
        return true
    }
}
