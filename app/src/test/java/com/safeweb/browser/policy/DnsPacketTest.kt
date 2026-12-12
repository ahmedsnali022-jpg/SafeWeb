package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real query bytes, read and answered the way the phone's filter has to. */
class DnsPacketTest {

    private fun query(name: String, type: Int = 1): ByteArray {
        val out = ArrayList<Byte>()
        // id 0x1234, flags 0x0100 (recursion desired), one question
        listOf(0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
            .forEach { out.add(it.toByte()) }
        for (label in name.split('.')) {
            out.add(label.length.toByte())
            for (c in label) out.add(c.code.toByte())
        }
        out.add(0)
        out.add(((type shr 8) and 0xFF).toByte())
        out.add((type and 0xFF).toByte())
        out.add(0x00); out.add(0x01)
        return out.toByteArray()
    }

    @Test
    fun aQueryIsRead() {
        val q = query("www.example.com")
        assertTrue(DnsPacket.isQuery(q, q.size))
        assertEquals("www.example.com", DnsPacket.questionName(q, q.size))
        assertEquals(1, DnsPacket.questionType(q, q.size))
        assertTrue(DnsPacket.isAddressQuery(q, q.size))
    }

    @Test
    fun theNameIsLowercased() {
        val q = query("WWW.Example.COM")
        assertEquals("www.example.com", DnsPacket.questionName(q, q.size))
    }

    @Test
    fun aBlockedNameIsAnsweredWithNxdomain() {
        val q = query("blocked.example")
        val answer = DnsPacket.nxdomain(q, q.size)
        assertNotNull(answer)
        answer!!
        assertFalse("an answer is not a query", DnsPacket.isQuery(answer, answer.size))
        assertEquals("the id is kept", 0x12, answer[0].toInt() and 0xFF)
        assertEquals("the name is kept", "blocked.example", DnsPacket.questionName(answer, answer.size))
        val flags = ((answer[2].toInt() and 0xFF) shl 8) or (answer[3].toInt() and 0xFF)
        assertEquals("QR set", 0x8000, flags and 0x8000)
        assertEquals("NXDOMAIN", 3, flags and 0x000F)
        assertEquals("no answers", 0, answer[6].toInt())
    }

    @Test
    fun aMalformedNameIsRefused() {
        val junk = ByteArray(20) { 0xFF.toByte() }
        assertNull(DnsPacket.questionName(junk, junk.size))
        assertNull(DnsPacket.nxdomain(junk, junk.size))
    }

    @Test
    fun aCompressionPointerIsRefused() {
        val q = query("example.com")
        q[12] = 0xC0.toByte()
        assertNull(DnsPacket.questionName(q, q.size))
    }
}
