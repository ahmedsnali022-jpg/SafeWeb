package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * A real CONNECT through the endpoint, on loopback, with a real upstream server.
 *
 * Two things are asserted, and they are the two that matter: an allowed name reaches the
 * upstream and its bytes come back, and a blocked name is refused with the SOCKS code that
 * means "not allowed by ruleset" instead of being dialled at all.
 */
class LocalSocks5ConnectTest {

    private fun startUpstream(): Pair<ServerSocket, Thread> {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            try {
                val client = server.accept()
                client.getOutputStream().write("pong".toByteArray())
                client.getOutputStream().flush()
                Thread.sleep(200)
                client.close()
            } catch (e: Exception) {
            }
        }
        thread.isDaemon = true
        thread.start()
        return server to thread
    }

    private fun handshake(input: InputStream, output: OutputStream, host: String, port: Int): Int {
        output.write(byteArrayOf(0x05, 0x01, 0x00))
        output.flush()
        val greeting = ByteArray(2)
        input.read(greeting)
        val request = ArrayList<Byte>()
        request.addAll(listOf(0x05, 0x01, 0x00, 0x03))
        request.add(host.length.toByte())
        for (c in host) request.add(c.code.toByte())
        request.add(((port shr 8) and 0xFF).toByte())
        request.add((port and 0xFF).toByte())
        output.write(request.toByteArray())
        output.flush()
        val reply = ByteArray(10)
        var read = 0
        while (read < reply.size) {
            val n = input.read(reply, read, reply.size - read)
            if (n < 0) break
            read += n
        }
        return reply[1].toInt() and 0xFF
    }

    @Test
    fun anAllowedNameReachesTheUpstreamAndComesBack() {
        val (upstream, _) = startUpstream()
        val socks = LocalSocks5(blocked = { false }, protect = { true }, port = 0)
        assertTrue(socks.start())
        try {
            val client = Socket("127.0.0.1", socks.boundPort)
            client.soTimeout = 5_000
            val code = handshake(client.getInputStream(), client.getOutputStream(), "127.0.0.1", upstream.localPort)
            assertEquals("success reply", 0x00, code)
            val body = ByteArray(4)
            var read = 0
            while (read < 4) {
                val n = client.getInputStream().read(body, read, 4 - read)
                if (n < 0) break
                read += n
            }
            assertEquals("pong", String(body, Charsets.UTF_8))
            client.close()
        } finally {
            socks.stop()
            upstream.close()
        }
    }

    @Test
    fun aBlockedNameIsRefusedAndNeverDialled() {
        val socks = LocalSocks5(blocked = { it == "blocked.test" }, protect = { true }, port = 0)
        assertTrue(socks.start())
        try {
            val client = Socket("127.0.0.1", socks.boundPort)
            client.soTimeout = 5_000
            val code = handshake(client.getInputStream(), client.getOutputStream(), "blocked.test", 80)
            assertEquals("not allowed by ruleset", 0x02, code)
            client.close()
        } finally {
            socks.stop()
        }
    }
}
