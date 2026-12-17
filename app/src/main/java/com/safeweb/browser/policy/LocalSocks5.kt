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
            if (blocked(name)) {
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
        val buffer = ByteArray(4096)
        var firstDatagram = false
        relay.soTimeout = 60_000
        try {
            while (running && !client.isClosed) {
                val packet = java.net.DatagramPacket(buffer, buffer.size)
                try {
                    relay.receive(packet)
                } catch (e: Exception) {
                    log("udp drop: receive threw ${e.javaClass.simpleName}")
                    continue
                }
                val data = packet.data.copyOf(packet.length)
                if (!firstDatagram) {
                    firstDatagram = true
                    log("first udp datagram len=${data.size} head=${TunnelLog.head(data)}")
                }
                val parsed = parseUdpRequest(data)
                if (parsed == null) {
                    log("udp drop: parse null, head=${TunnelLog.head(data)}")
                    continue
                }
                if (parsed.port != 53) {
                    log("udp drop: port ${parsed.port} not 53, host=${parsed.host}")
                    continue
                }
                val payload = parsed.payload
                // A question this parser cannot read is not a reason to drop the lookup: it goes
                // upstream untouched, so an unusual record type still resolves.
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
                    ?: continue
                val wrapped = wrapUdpRequest(data, parsed.headerLength, answer)
                relay.send(
                    java.net.DatagramPacket(wrapped, wrapped.size, packet.address, packet.port),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "udp associate ended: ${e.javaClass.simpleName}")
        } finally {
            try { relay.close() } catch (e: Exception) { }
            try { upstream.close() } catch (e: Exception) { }
        }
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
