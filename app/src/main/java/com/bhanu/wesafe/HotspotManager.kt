package com.bhanu.wesafe

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Starts the phone's private "local-only" WiFi hotspot that the board connects to. */
@SuppressLint("MissingPermission")
class HotspotManager(context: Context) {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    fun start(onReady: (ssid: String, password: String) -> Unit, onFail: (String) -> Unit) {
        if (reservation != null) {
            // already running: hand the same credentials out again
            creds(reservation!!)?.let { onReady(it.first, it.second); return }
        }
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    if (Build.VERSION.SDK_INT >= 30 &&
                        r.softApConfiguration.securityType == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE
                    ) {
                        AppState.event("Note: this phone made a WPA3-only hotspot; the band may not be able to join it")
                    }
                    val c = creds(r)
                    if (c == null || c.first.isEmpty()) onFail("hotspot started but no name/password was given")
                    else onReady(c.first, c.second)
                }

                override fun onFailed(reason: Int) {
                    val why = when (reason) {
                        ERROR_NO_CHANNEL -> "no free WiFi channel"
                        ERROR_INCOMPATIBLE_MODE -> "turn off your normal hotspot/tethering first"
                        ERROR_TETHERING_DISALLOWED -> "hotspot is blocked on this phone"
                        else -> "unknown error ($reason)"
                    }
                    onFail(why)
                }

                override fun onStopped() {
                    reservation = null
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) {
            onFail("permission missing (location / nearby devices)")
        } catch (e: Exception) {
            onFail(e.message ?: e.javaClass.simpleName)
        }
    }

    @Suppress("DEPRECATION")
    private fun creds(r: WifiManager.LocalOnlyHotspotReservation): Pair<String, String>? {
        return if (Build.VERSION.SDK_INT >= 30) {
            val c = r.softApConfiguration
            Pair(c.ssid ?: "", c.passphrase ?: "")
        } else {
            val c = r.wifiConfiguration ?: return null
            Pair(c.SSID?.trim('"') ?: "", c.preSharedKey?.trim('"') ?: "")
        }
    }

    fun stop() {
        try {
            reservation?.close()
        } catch (ignored: Exception) {
        }
        reservation = null
    }
}
