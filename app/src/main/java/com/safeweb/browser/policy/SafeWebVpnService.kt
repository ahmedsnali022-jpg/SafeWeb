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
import hev.htproxy.TProxyService
import java.io.File

/**
 * The phone-wide filter, route B: a full tunnel.
 *
 * Every packet on the phone comes in here. hev-socks5-tunnel turns the TCP and UDP flows into
 * SOCKS5 requests, [LocalSocks5] answers them, and that is where the decision is made: the
 * CONNECT request carries the name the app asked for, the same tables the browser uses are
 * asked about it, and a blocked name is refused with a SOCKS refusal so the connection fails at
 * once instead of hanging.
 *
 * Why the tunnel is worth this: an app that reaches a blocked site through its own WebView never
 * touches the browser's rules, and its DNS may not be ours either. Inside the tunnel the name
 * appears in the CONNECT request whatever the app's resolver did, so the filter holds without
 * reading DNS and without touching his Private DNS setting.
 *
 * DNS: the tunnel's resolver is our own address, queries arrive as UDP flows, and LocalSocks5
 * answers port 53 from the tables (NXDOMAIN for a blocked name) and forwards the rest upstream
 * through a protected socket. Port 853 is left alone, so NextDNS over DoT keeps working; the
 * filter does not need to read it.
 *
 * Fail fast, never hang: the native pump and the tunnel descriptor are closed together, a
 * one-second heartbeat asks the native side whether it is still running and tears the tunnel
 * down when it is not, and every wait in the SOCKS endpoint is bounded.
 */
class SafeWebVpnService : VpnService() {

    companion object {
        private const val TAG = "SafeWebVpn"
        const val ACTION_STOP = "com.safeweb.vpn.STOP"
        private const val TUN_ADDRESS = "10.111.222.1"
        private const val TUN_ADDRESS_V6 = "fd00:1:fd00:1:fd00:1:fd00:1"
        private const val CHANNEL = "safeweb_vpn"
        private const val NOTIFICATION_ID = 71
        /** The descriptor MTU, and the same number is written into the tunnel config. */
        private const val MTU = 1500
        /** The resolver the tunnel carries; the filter answers it from the tables. */
        private const val DNS_UPSTREAM = "1.1.1.1"
        private const val PREFS = "safeweb_vpn"
        private const val KEY_STATE = "state"

        const val STATE_OFF = "off"
        const val STATE_ON = "on"
        const val STATE_REPLACED = "replaced"
        const val STATE_FAILED = "failed"

        private const val KEY_FAILURE = "failure"

        /** What the status row reads. Written by the service, never guessed. */
        fun state(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_STATE, STATE_OFF) ?: STATE_OFF

        fun recordState(context: Context, state: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_STATE, state).apply()
        }

        /**
         * Why the tunnel refused to start, in words the readout can show.
         *
         * A boolean "failed" is not a diagnosis: he sees "could not start" and nobody can say
         * which step refused. Every failure path leaves the step, and the exception's own class
         * and message where there is one.
         */
        fun recordFailure(context: Context, reason: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_FAILURE, reason).putString(KEY_STATE, STATE_FAILED).apply()
            // Also into the file the Protection screen shows and he can copy out. The preference
            // above is the state; this is the evidence, and it outlives a reinstall.
            CrashLog.record(context, "phone filter: $reason")
        }

        fun failureReason(context: Context): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_FAILURE, null)

        /**
         * Starts the tunnel, and never throws.
         *
         * On Android 12 and later a foreground service started while the app is in the
         * background throws ForegroundServiceStartNotAllowedException, and a missing
         * exact-alarm grant throws SecurityException out of anything that schedules work. Either
         * one used to take the whole process down while he was turning the filter on. A failure
         * now records "failed" and the status row says so; the app stays up.
         */
        /**
         * Turns the filter off. Reached only through the password prompt on Protection: the
         * switch that closes every app's route must not be the one control on that screen that
         * opens without the password.
         */
        fun stop(context: Context) {
            runCatching {
                val intent = Intent(context, SafeWebVpnService::class.java).apply { action = ACTION_STOP }
                context.startService(intent)
            }.onFailure { t ->
                recordFailure(context, "stop refused: ${t.javaClass.simpleName}: ${t.message}")
            }
        }

        fun start(context: Context): Boolean {
            val intent = Intent(context, SafeWebVpnService::class.java)
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (t: Throwable) {
                android.util.Log.w(TAG, "tunnel start refused: ${t.javaClass.simpleName}: ${t.message}")
                recordFailure(context, "start refused: ${t.javaClass.simpleName}: ${t.message}")
                false
            }
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var socks: LocalSocks5? = null
    private var watchdog: Thread? = null

    @Volatile
    private var stopping = false

    @Volatile
    private var starting = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Nothing in this path may throw out of the service: an exception here kills the process
        // while he is trying to protect the phone, which reads to him as the app being broken.
        if (intent?.action == ACTION_STOP) {
            closeTunnel()
            recordState(this, STATE_OFF)
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }
        return try {
            startForeground(NOTIFICATION_ID, notification())
            // establish() talks to the platform and can block while the interface comes up. On
            // the service's main thread that is a start that appears to hang; here the service
            // returns at once and the work happens beside it.
            if (tun == null && !starting) {
                starting = true
                Thread({
                    try {
                        establish()
                    } catch (t: Throwable) {
                        runCatching { recordFailure(this, "establish: ${t.javaClass.simpleName}: ${t.message}") }
                        runCatching { stopSelf() }
                    } finally {
                        starting = false
                    }
                }, "safeweb-tunnel").apply { isDaemon = true }.start()
            }
            START_STICKY
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "tunnel did not start: ${t.javaClass.simpleName}: ${t.message}")
            runCatching { recordFailure(this, "service start: ${t.javaClass.simpleName}: ${t.message}") }
            runCatching { stopSelf() }
            START_NOT_STICKY
        }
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
        // The endpoint the tunnel forwards to has to be listening before the tunnel starts.
        // Port 0: the OS picks a free loopback port. A fixed 1080 fails with "address already in
        // use" whenever a previous instance still holds it, which on a phone he restarts
        // repeatedly is exactly what happens, and it looks identical to every other refusal.
        val endpoint = LocalSocks5(
            port = 0,
            blocked = { host -> isBlocked(host) },
            log = { line -> TunnelLog.line(this, line) },
            protect = { socket ->
                try {
                    val ok = when (socket) {
                        is java.net.Socket -> protect(socket)
                        is java.net.DatagramSocket -> protect(socket)
                        else -> false
                    }
                    // Java exposes no errno for this call, so the boolean is the whole answer and
                    // the log says which kind of socket it was.
                    if (!ok) {
                        TunnelLog.line(this, "protect=false for ${socket.javaClass.simpleName}")
                    }
                    ok
                } catch (e: Exception) {
                    TunnelLog.line(this, "protect threw ${e.javaClass.simpleName}: ${e.message}")
                    false
                }
            },
        )
        if (!endpoint.start()) {
            recordFailure(this, endpoint.lastError ?: "the local DNS endpoint did not start")
            stopSelf()
            return
        }
        socks = endpoint

        val builder = Builder()
            .setSession(getString(R.string.safeweb_vpn_session))
            .addAddress(TUN_ADDRESS, 32)
            .addAddress(TUN_ADDRESS_V6, 128)
            // A real resolver, not our own tunnel address. A packet addressed to the interface's
            // own address is delivered locally by the kernel and never enters the tunnel, so
            // pointing DNS at TUN_ADDRESS meant no query ever reached the filter: every app on the
            // phone failed to resolve anything, which is what "connected and the internet is dead"
            // looked like in builds 284 and 285. This is how the upstream reference app does it.
            .addDnsServer(DNS_UPSTREAM)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            // Non-blocking, matching the reference: the tunnel polls the descriptor.
            .setBlocking(false)
            // The descriptor's MTU has to be the one the native side is told, or every packet
            // larger than the default is dropped on the way back to the app.
            .setMtu(MTU)
            .setMetered(false)
        // SafeWeb's own sockets stay out of the tunnel: the browser filters itself with the same
        // tables, and keeping its traffic out removes any chance of a loop between the app and its
        // own listener.
        runCatching { builder.addDisallowedApplication(packageName) }
        TunnelLog.line(this, "establish: mtu=$MTU dns=$DNS_UPSTREAM v4=$TUN_ADDRESS v6=$TUN_ADDRESS_V6")
        val established = try {
            builder.establish()
        } catch (e: Exception) {
            Log.w(TAG, "cannot establish: ${e.javaClass.simpleName}: ${e.message}")
            recordFailure(this, "establish threw ${e.javaClass.simpleName}: ${e.message}")
            null
        }
        if (established == null) {
            if (failureReason(this) == null) {
                recordFailure(this, "the platform refused the tunnel (establish returned null); VPN consent may be missing")
            }
            endpoint.stop()
            stopSelf()
            return
        }
        tun = established
        TunnelLog.line(this, "descriptor established fd=${established.fd}, socks on ${endpoint.boundPort}")

        val config = writeConfig(endpoint.boundPort)
        val started = try {
            TProxyService.TProxyStartService(config.absolutePath, established.fd)
        } catch (e: Throwable) {
            Log.w(TAG, "native start failed: ${e.javaClass.simpleName}: ${e.message}")
            recordFailure(this, "the tunnel library threw ${e.javaClass.simpleName}: ${e.message}")
            false
        }
        TunnelLog.line(this, "TProxyStartService -> $started")
        if (!started) {
            if (failureReason(this) == null) {
                recordFailure(this, "the tunnel library refused to start (it returned false)")
            }
            closeTunnel()
            endpoint.stop()
            stopSelf()
            return
        }
        stopping = false
        recordState(this, STATE_ON)
        startWatchdog()
    }

    /** The native side reads this file. Loopback only, and it is written fresh every start. */
    private fun writeConfig(socksPort: Int): File {
        val file = File(filesDir, "hev-socks5-tunnel.yml")
        file.writeText(
            """
            tunnel:
              mtu: $MTU
              ipv4: $TUN_ADDRESS
              ipv6: '$TUN_ADDRESS_V6'
              icmp: 'off'
            socks5:
              port: $socksPort
              address: 127.0.0.1
              udp: 'udp'
            misc:
              log-level: debug
            """.trimIndent(),
        )
        return file
    }

    /**
     * One second heartbeat. The native pump cannot watch itself, so the service asks it whether
     * it is still running; when it is not, the tunnel is closed in the same breath, which makes
     * every open connection fail at once rather than wait. Then it tries once to come back.
     */
    private fun startWatchdog() {
        val thread = Thread({
            var restarts = 0
            while (!stopping) {
                try {
                    Thread.sleep(1_000)
                } catch (e: InterruptedException) {
                    break
                }
                if (stopping) break
                val alive = try {
                    TProxyService.TProxyIsRunning()
                } catch (e: Throwable) {
                    false
                }
                when (VpnWatchdog.next(alive, restarts)) {
                    VpnWatchdog.Action.CONTINUE -> continue
                    VpnWatchdog.Action.RESTART -> {
                        Log.w(TAG, "the tunnel stopped answering; restarting once")
                        closeTunnel()
                        restarts++
                        stopping = false
                        if (tun == null) establish()
                        if (tun == null) break
                    }
                    VpnWatchdog.Action.GIVE_UP -> {
                        Log.w(TAG, "the tunnel stopped answering twice; giving up")
                        closeTunnel()
                        recordState(this, STATE_FAILED)
                        socks?.stop()
                        stopSelf()
                        break
                    }
                }
            }
        }, "safeweb-vpn-watchdog")
        thread.isDaemon = true
        thread.start()
        watchdog = thread
    }

    /** The same decision the browser makes, asked about a bare host name. */
    /**
     * What the tunnel refuses.
     *
     * The block classes only: adult, proxy, shared hosting, the name rules and the proxy
     * platforms. A host the allowlist does not carry is NOT refused here. The browser can show a
     * password gate for an unknown site; a tunnel cannot, and asking the browser's navigation
     * question refused every host on the phone, so build 284 left him with no internet at all the
     * moment the filter came on. This layer exists to close the routes, not to hold every app to
     * the allowlist.
     *
     * If the policy is not loaded yet the answer is "not blocked", deliberately: a filter that
     * cannot judge must not take the phone's connectivity with it.
     */
    private fun isBlocked(host: String): Boolean {
        if (host.isEmpty()) return true
        val state = DomainPolicy.state(applicationContext)
        val policy = (state as? DomainPolicy.PolicyState.Ready)?.policy ?: run {
            // A filter that is on and judging nothing is worse than one that is off, because he
            // believes he is protected. This says so in the log and on the row, once per state
            // change rather than once per connection.
            if (!policyMissingLogged) {
                policyMissingLogged = true
                TunnelLog.line(this, "POLICY NOT LOADED: the filter is passing every host")
                recordFailure(this, "policy not loaded: the filter is passing every host")
            }
            return false
        }
        if (!policyReadyLogged) {
            policyReadyLogged = true
            TunnelLog.line(
                this,
                "policy loaded: allow=${policy.allowCount} hard=${policy.hardBlockCount} " +
                    "shared=${policy.sharedHostingCount}",
            )
        }
        if (policy.classBlocked(host)) return true
        return ProxyPlatformRule.hit(host) != null
    }

    @Volatile
    private var policyMissingLogged = false

    @Volatile
    private var policyReadyLogged = false

    private fun closeTunnel() {
        try { TProxyService.TProxyStopService() } catch (e: Throwable) { }
        try { tun?.close() } catch (e: Exception) { }
        tun = null
    }

    override fun onRevoke() {
        // Another VPN took the slot, or always-on was turned off. This is the signal that
        // arrives at the moment it happens, so the reason is written here.
        recordState(this, STATE_REPLACED)
        shutdown()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (state(this) != STATE_REPLACED) recordState(this, STATE_OFF)
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        stopping = true
        closeTunnel()
        socks?.stop()
        socks = null
        watchdog = null
    }
}
