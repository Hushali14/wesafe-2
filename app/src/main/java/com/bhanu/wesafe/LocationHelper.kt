package com.bhanu.wesafe

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("MissingPermission")
object LocationHelper {
    private val main = Handler(Looper.getMainLooper())

    private fun allowed(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun mapsLink(l: Location): String =
        String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", l.latitude, l.longitude)

    /** Newest location the phone already knows (instant, may be old). */
    fun lastKnown(ctx: Context): Location? {
        if (!allowed(ctx)) return null
        val lm = ctx.getSystemService(LocationManager::class.java)
        var best: Location? = null
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            val l = try { lm.getLastKnownLocation(p) } catch (e: Exception) { null } ?: continue
            if (best == null || l.time > best.time) best = l
        }
        return best
    }

    /** Asks for a fresh fix: GPS first (12 s), then network (6 s). Calls back on the main thread. */
    fun requestFresh(ctx: Context, callback: (Location?) -> Unit) {
        if (!allowed(ctx)) {
            callback(null)
            return
        }
        val lm = ctx.getSystemService(LocationManager::class.java)
        val steps = listOf(
            LocationManager.GPS_PROVIDER to 12_000L,
            LocationManager.NETWORK_PROVIDER to 6_000L
        ).filter { (p, _) -> try { lm.isProviderEnabled(p) } catch (e: Exception) { false } }
        tryNext(ctx, lm, steps, 0, callback)
    }

    private fun tryNext(
        ctx: Context,
        lm: LocationManager,
        steps: List<Pair<String, Long>>,
        index: Int,
        callback: (Location?) -> Unit
    ) {
        if (index >= steps.size) {
            callback(null)
            return
        }
        val (provider, timeout) = steps[index]
        val done = AtomicBoolean(false)
        fun finish(l: Location?) {
            if (!done.compareAndSet(false, true)) return
            if (l != null) callback(l) else tryNext(ctx, lm, steps, index + 1, callback)
        }

        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val cancel = CancellationSignal()
                lm.getCurrentLocation(provider, cancel, ctx.mainExecutor) { finish(it) }
                main.postDelayed({ cancel.cancel(); finish(null) }, timeout)
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) = finish(location)
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                main.postDelayed({ lm.removeUpdates(listener); finish(null) }, timeout)
            }
        } catch (e: Exception) {
            finish(null)
        }
    }
}
