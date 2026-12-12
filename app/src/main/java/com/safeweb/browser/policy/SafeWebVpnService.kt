package com.safeweb.browser.policy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.cookiegames.smartcookie.R
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * The phone-wide filter, route A: DNS.
 *
 * The tunnel carries DNS and nothing else. The builder points one route at the tunnel, the
 * address the system is told to use as its resolver, so the only packets that ever arrive here
 * are queries. Everything else on the phone keeps using the normal network, untouched, which
 * is why there is no packet forwarding in this class and no user-space TCP stack behind it.
 *
 * The value: every app on the phone, including one with its own WebView, gets its names
 * resolved through the tables this app already ships. A blocked name is answered NXDOMAIN, so
 * it fails at once the way a typo fails, and there is no block page because in another app
 * there is nowhere to put one.
 *
 * The limit, stated here so nobody thinks it is covered: an app that connects to a bare
 * address, or reaches a blocked site through a name this filter never saw resolved, gets
 * through. The TLS layer is route B, a separate build with a native forwarding stack.
 *
 * Fail closed: if the policy tables are not loaded, nothing resolves. If the service is not
 * running at all, the phone's DNS goes back to the system's own resolvers, which is the
 * ordinary, unprotected state, and the status row says so.
 */
class SafeWebVpnService : VpnService() {

    companion object {
        private const val TAG = "SafeWebVpn"
        private const val TUN_ADDRESS = "10.111.222.1"
        private const val UPSTREAM = "1.1.1.1"
        private const val UPSTREAM_ALT = "8.8.8.8"
        private const val CHANNEL = "safeweb_vpn"
        private const val NOTIFICATION_ID = 71
        private const val PREFS = "safeweb_vpn"
        private const val KEY_STATE = "state"

        const val STATE_OFF = "off"
        const val STATE_ON = "on"
        const val STATE_REPLACED = "replaced"
        const val STATE_FAILED = "failed"

        /** What the status row reads. Written by the service, never guessed. */
        fun state(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_STATE, STATE_OFF) ?: STATE_OFF

        fun recordState(context: Context, state: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_STATE, state).apply()
        }

        /** Start it, from the app or from the system after a boot. */
        fun start(context: Context) {
            val intent = Intent(context, SafeWebVpnService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var loop: Thread? = null
    private var upstream: DatagramSocket? = null

    @Volatile
    private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        if (tun == null) establish()
        // Sticky: if the system kills the process, it brings the service back.
        return START_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            val channel = NotificationChannel(
                CHANNEL,
                getString(R.string.safeweb_vpn_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.safeweb_vpn_channel_detail)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent().setClassName(packageName, "com.cookiegames.smartcookie.MainActivity"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.safeweb_vpn_notification))
            .setContentText(getString(R.string.safeweb_vpn_notification_detail))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun establish() {
        val builder = Builder()
            .setSession(getString(R.string.safeweb_vpn_session))
            .addAddress(TUN_ADDRESS, 32)
            .addDnsServer(TUN_ADDRESS)
            // Only the resolver address is routed into the tunnel. Everything else on the
            // phone keeps the normal path, which is the whole point of route A.
            .addRoute(TUN_ADDRESS, 32)
            .setBlocking(true)
            .setMetered(false)
        val established = try {
            builder.establish()
        } catch (e: Exception) {
            Log.w(TAG, "cannot establish: ${e.javaClass.simpleName}")
            null
        }
        if (established == null) {
            recordState(this, STATE_FAILED)
            stopSelf()
            return
        }
        tun = established
        val socket = try {
            DatagramSocket().also { protect(it) }
        } catch (e: Exception) {
            Log.w(TAG, "cannot open upstream: ${e.javaClass.simpleName}")
            recordState(this, STATE_FAILED)
            stopSelf()
            return
        }
        upstream = socket
        stopping = false
        recordState(this, STATE_ON)
        loop = Thread({ pump(established, socket) }, "safeweb-dns").also {
            it.isDaemon = true
            it.start()
        }
    }

    /** Reads queries from the tunnel and writes answers back into it. */
    private fun pump(descriptor: ParcelFileDescriptor, socket: DatagramSocket) {
        val input = FileInputStream(descriptor.fileDescriptor)
        val output = FileOutputStream(descriptor.fileDescriptor)
        val buffer = ByteArray(4096)
        while (!stopping) {
            val length = try {
                input.read(buffer)
            } catch (e: Exception) {
                if (!stopping) Log.w(TAG, "tun read ended: ${e.javaClass.simpleName}")
                break
            }
            if (length <= 0) continue
            val reply = try {
                answer(buffer, length, socket)
            } catch (e: Exception) {
                Log.w(TAG, "cannot answer: ${e.javaClass.simpleName}")
                null
            } ?: continue
            try {
                output.write(reply)
            } catch (e: Exception) {
                if (!stopping) Log.w(TAG, "tun write failed: ${e.javaClass.simpleName}")
                break
            }
        }
    }

    /**
     * One packet in, one packet out, or null when there is nothing to say. Only IPv4 UDP to
     * port 53 ever reaches this, because it is the only route in the tunnel.
     */
    private fun answer(packet: ByteArray, length: Int, socket: DatagramSocket): ByteArray? {
        if (length < 28) return null
        val version = (packet[0].toInt() and 0xF0) shr 4
        if (version != 4) return null
        val headerLength = (packet[0].toInt() and 0x0F) * 4
        if (headerLength < 20 || length < headerLength + 8) return null
        val protocol = packet[9].toInt() and 0xFF
        if (protocol != 17) return null                       // UDP only
        val dstPort = ((packet[headerLength + 2].toInt() and 0xFF) shl 8) or
            (packet[headerLength + 3].toInt() and 0xFF)
        if (dstPort != 53) return null
        val udpLength = ((packet[headerLength + 4].toInt() and 0xFF) shl 8) or
            (packet[headerLength + 5].toInt() and 0xFF)
        val payloadLength = udpLength - 8
        if (payloadLength <= 0 || headerLength + 8 + payloadLength > length) return null
        val payload = packet.copyOfRange(headerLength + 8, headerLength + 8 + payloadLength)
        if (!DnsPacket.isQuery(payload, payload.size)) return null

        val name = DnsPacket.questionName(payload, payload.size) ?: return null
        val blocked = try {
            isBlocked(name)
        } catch (e: Exception) {
            true        // fail closed: a table we cannot read resolves nothing
        }
        val answerPayload = if (blocked) {
            DnsPacket.nxdomain(payload, payload.size) ?: return null
        } else {
            forward(payload, socket) ?: return null
        }
        return ipUdpReply(packet, headerLength, answerPayload)
    }

    /** The same decision the browser makes, asked about a bare host name. */
    private fun isBlocked(host: String): Boolean {
        val state = DomainPolicy.state(applicationContext)
        val policy = (state as? DomainPolicy.PolicyState.Ready)?.policy ?: return true
        val allowed = LockState.get(applicationContext).isAllowed(host)
        return policy.navigationDecision(host, allowed) != NavBlockReason.NONE
    }

    /** Ask the upstream resolver, through the protected socket, so it never re-enters the tun. */
    private fun forward(query: ByteArray, socket: DatagramSocket): ByteArray? {
        for (server in listOf(UPSTREAM, UPSTREAM_ALT)) {
            try {
                val target = InetSocketAddress(InetAddress.getByName(server), 53)
                socket.send(DatagramPacket(query, query.size, target))
                socket.soTimeout = 2500
                val response = ByteArray(4096)
                val packet = DatagramPacket(response, response.size)
                socket.receive(packet)
                if (packet.length > 0) return response.copyOf(packet.length)
            } catch (e: Exception) {
                Log.w(TAG, "upstream $server: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    /** Wrap the answer in the IP and UDP headers it came in with, with the ends swapped. */
    private fun ipUdpReply(request: ByteArray, headerLength: Int, payload: ByteArray): ByteArray {
        val total = 20 + 8 + payload.size
        val out = ByteArray(total)
        out[0] = 0x45
        out[1] = 0
        out[2] = ((total shr 8) and 0xFF).toByte()
        out[3] = (total and 0xFF).toByte()
        out[4] = 0; out[5] = 0                     // id
        out[6] = 0x40                              // don't fragment
        out[7] = 0
        out[8] = 64                                // ttl
        out[9] = 17                                // UDP
        out[10] = 0; out[11] = 0                   // checksum, filled below
        // Source is now the resolver, destination is whoever asked.
        System.arraycopy(request, 16, out, 12, 4)  // old dst -> new src
        System.arraycopy(request, 12, out, 16, 4)  // old src -> new dst
        var sum = 0
        for (i in 0 until 20 step 2) {
            sum += ((out[i].toInt() and 0xFF) shl 8) or (out[i + 1].toInt() and 0xFF)
        }
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        val checksum = sum.inv() and 0xFFFF
        out[10] = ((checksum shr 8) and 0xFF).toByte()
        out[11] = (checksum and 0xFF).toByte()
        // UDP header: source port 53, destination is the original source port.
        out[20] = 0; out[21] = 53
        out[22] = request[headerLength]
        out[23] = request[headerLength + 1]
        val udpLength = 8 + payload.size
        out[24] = ((udpLength shr 8) and 0xFF).toByte()
        out[25] = (udpLength and 0xFF).toByte()
        out[26] = 0; out[27] = 0                   // no UDP checksum: optional in IPv4
        System.arraycopy(payload, 0, out, 28, payload.size)
        return out
    }

    override fun onRevoke() {
        // Another VPN took the slot, or the user turned always-on off. This is the one signal
        // that arrives at the moment it happens, so the state is written here and the status
        // row can say why the filter is off rather than leaving him to guess.
        recordState(this, STATE_REPLACED)
        shutdown()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (SafeWebVpnService.state(this) != STATE_REPLACED) recordState(this, STATE_OFF)
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        stopping = true
        try { tun?.close() } catch (e: Exception) { }
        try { upstream?.close() } catch (e: Exception) { }
        tun = null
        upstream = null
        loop = null
    }
}
