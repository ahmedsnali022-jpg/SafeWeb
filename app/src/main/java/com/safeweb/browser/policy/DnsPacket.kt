package com.safeweb.browser.policy

/**
 * The DNS bytes the phone's own filter has to read and write.
 *
 * A DNS query is a header, then the question: a name written as length-prefixed labels, a type
 * and a class. This file reads that name and writes the two answers we need, and nothing else.
 * It is pure bytes on purpose, so it can be tested without a socket or a phone.
 *
 * The answer for a blocked name is NXDOMAIN, not 0.0.0.0. Reason: NXDOMAIN is the protocol's
 * own "this name does not exist", so every app handles it the way it handles a typo, and it
 * fails at once. 0.0.0.0 is a valid-looking address that some apps cache and retry, and it
 * leaks a fake answer into their resolver state. In another app there is no block page, only a
 * failed connection, so the failure has to be the one the app already knows how to show.
 */
object DnsPacket {

    private const val HEADER = 12
    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28
    private const val RCODE_NXDOMAIN = 3
    private const val RCODE_SERVFAIL = 2

    /** True when the packet is a query (QR bit clear) and long enough to hold a header. */
    fun isQuery(packet: ByteArray, length: Int): Boolean {
        if (length < HEADER) return false
        return packet[2].toInt() and 0x80 == 0
    }

    /** The queried name, lowercased and without the trailing dot, or null when malformed. */
    fun questionName(packet: ByteArray, length: Int): String? {
        if (length < HEADER + 1) return null
        val out = StringBuilder()
        var i = HEADER
        var guard = 0
        while (i < length && guard++ < 128) {
            val labelLength = packet[i].toInt() and 0xFF
            if (labelLength == 0) return out.toString().lowercase().ifEmpty { null }
            // A compression pointer cannot appear in a question this app receives.
            if (labelLength and 0xC0 != 0) return null
            if (i + 1 + labelLength > length) return null
            if (out.isNotEmpty()) out.append('.')
            for (k in 0 until labelLength) {
                val c = packet[i + 1 + k].toInt() and 0xFF
                // Anything that is not a hostname character means this is not a name query.
                if (c == 0x2E || c <= 0x20 || c >= 0x7F) return null
                out.append(c.toChar())
            }
            i += 1 + labelLength
        }
        return null
    }

    /** The query type (1 for A, 28 for AAAA), or 0 when malformed. */
    fun questionType(packet: ByteArray, length: Int): Int {
        val end = questionEnd(packet, length) ?: return 0
        if (end + 4 > length) return 0
        return ((packet[end].toInt() and 0xFF) shl 8) or (packet[end + 1].toInt() and 0xFF)
    }

    /** Offset just past the question's name, or null when malformed. */
    fun questionEnd(packet: ByteArray, length: Int): Int? {
        var i = HEADER
        var guard = 0
        while (i < length && guard++ < 128) {
            val labelLength = packet[i].toInt() and 0xFF
            if (labelLength == 0) return i + 1
            if (labelLength and 0xC0 != 0) return null
            i += 1 + labelLength
        }
        return null
    }

    /**
     * The same query, answered with NXDOMAIN: the header's QR bit set, the same id, the same
     * question, no answers. The question is copied rather than re-encoded, so a name we did not
     * understand is never mis-answered.
     */
    fun nxdomain(query: ByteArray, length: Int): ByteArray? {
        val end = questionEnd(query, length) ?: return null
        val out = ByteArray(end + 4)
        System.arraycopy(query, 0, out, 0, end)
        out[2] = ((query[2].toInt() or 0x80) and 0xFF).toByte()   // QR = 1, opcode kept
        out[3] = ((query[3].toInt() and 0xF0) or RCODE_NXDOMAIN).toByte()
        out[4] = 0; out[5] = 0    // ANCOUNT
        out[6] = 0; out[7] = 0    // NSCOUNT
        out[8] = 0; out[9] = 0    // ARCOUNT
        // The question follows the copied bytes; type and class are copied with it.
        System.arraycopy(query, end, out, end, 4)
        return out
    }

    fun servfail(query: ByteArray, length: Int): ByteArray? {
        // A failure the resolver can act on. Dropping the packet instead leaves every app on the
        // phone waiting on a lookup that never answers.
        val end = questionEnd(query, length) ?: return null
        val out = ByteArray(end + 4)
        System.arraycopy(query, 0, out, 0, end)
        out[2] = ((query[2].toInt() or 0x80) and 0xFF).toByte()   // QR = 1, opcode kept
        out[3] = ((query[3].toInt() and 0xF0) or RCODE_SERVFAIL).toByte()
        out[4] = 0; out[5] = 0    // ANCOUNT
        out[6] = 0; out[7] = 0    // NSCOUNT
        out[8] = 0; out[9] = 0    // ARCOUNT
        // The question follows the copied bytes; type and class are copied with it.
        System.arraycopy(query, end, out, end, 4)
        return out
    }

    /** True for the two address types this filter answers about. */
    fun isAddressQuery(packet: ByteArray, length: Int): Boolean {
        val type = questionType(packet, length)
        return type == TYPE_A || type == TYPE_AAAA
    }
}
