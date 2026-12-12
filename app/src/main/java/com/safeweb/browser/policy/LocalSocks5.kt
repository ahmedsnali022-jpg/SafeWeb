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
    private val protect: (Socket) -> Boolean,
    private val port: Int = 1080,
) {

    private companion object {
        const val TAG = "LocalSocks5"
        const val REQUEST_TIMEOUT_MS = 10_000
        const val DIAL_TIMEOUT_MS = 8_000
    }

    @Volatile
    private var running = false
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
            Log.w(TAG, "cannot listen: ${e.javaClass.simpleName}")
            false
        }
    }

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

            // UDP is not carried in this build, and saying so is immediate for the app.
            if (command != 0x01) {
                reply(output, 0x07)
                return
            }

            val name = host.lowercase().trimEnd('.')
            if (blocked(name)) {
                // "Connection not allowed by ruleset": the app fails at once, with a reason.
                reply(output, 0x02)
                return
            }

            val upstream = Socket()
            try {
                protect(upstream)
                upstream.connect(InetSocketAddress(name, targetPort), DIAL_TIMEOUT_MS)
            } catch (e: Exception) {
                Log.w(TAG, "dial $name:$targetPort failed: ${e.javaClass.simpleName}")
                reply(output, 0x05)
                try { upstream.close() } catch (inner: Exception) { }
                return
            }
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
