package com.safeweb.browser.speed

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/** Reads the connection as [SpeedPolicy] needs it: metered or not, Wi-Fi or not. */
object NetworkState {

    @Suppress("DEPRECATION")
    fun kind(context: Context): NetworkKind = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return NetworkKind.UNKNOWN
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            val info = manager.activeNetworkInfo ?: return NetworkKind.OFFLINE
            if (!info.isConnected) return NetworkKind.OFFLINE
            return when (info.type) {
                ConnectivityManager.TYPE_WIFI -> NetworkKind.WIFI
                ConnectivityManager.TYPE_MOBILE -> NetworkKind.MOBILE
                else -> if (manager.isActiveNetworkMetered) {
                    NetworkKind.OTHER_METERED
                } else {
                    NetworkKind.OTHER_UNMETERED
                }
            }
        }
        val network = manager.activeNetwork ?: return NetworkKind.OFFLINE
        val caps = manager.getNetworkCapabilities(network) ?: return NetworkKind.UNKNOWN
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return NetworkKind.OFFLINE
        }
        val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                // A metered hotspot still calls itself Wi-Fi; the capability decides.
                if (unmetered) NetworkKind.WIFI else NetworkKind.OTHER_METERED
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkKind.MOBILE
            unmetered -> NetworkKind.OTHER_UNMETERED
            else -> NetworkKind.OTHER_METERED
        }
    }.getOrDefault(NetworkKind.UNKNOWN)

    /** True when Android's own Data Saver is restricting this app's background data. */
    fun systemRestricted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return false
            manager.restrictBackgroundStatus ==
                ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrDefault(false)
    }
}
