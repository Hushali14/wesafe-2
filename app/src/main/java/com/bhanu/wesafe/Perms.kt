package com.bhanu.wesafe

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Everything the app needs to ask the user for, grouped the way people understand it. */
object Perms {
    class Group(val label: String, val permissions: List<String>, val critical: Boolean)

    fun groups(): List<Group> {
        val list = ArrayList<Group>()
        if (Build.VERSION.SDK_INT >= 31) {
            list.add(
                Group(
                    "Bluetooth (talk to the band)",
                    listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT),
                    true
                )
            )
        }
        list.add(
            Group(
                "Location (Precise required for SMS & hotspot)",
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                true
            )
        )
        list.add(Group("Send SMS (alert your contacts)", listOf(Manifest.permission.SEND_SMS), true))
        if (Build.VERSION.SDK_INT >= 33) {
            list.add(
                Group(
                    "Nearby WiFi (photo link to the band)",
                    listOf(Manifest.permission.NEARBY_WIFI_DEVICES),
                    true
                )
            )
            list.add(Group("Notifications", listOf(Manifest.permission.POST_NOTIFICATIONS), false))
        }
        return list
    }

    private fun granted(ctx: Context, p: String) =
        ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun hasApproximateOnlyLocation(ctx: Context): Boolean =
        granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) &&
            !granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)

    fun groupGranted(ctx: Context, g: Group): Boolean = g.permissions.all { granted(ctx, it) }

    /** Every permission that still has to be requested. */
    fun missing(ctx: Context): List<String> =
        groups().flatMap { it.permissions }.filter { !granted(ctx, it) }

    /** True when everything the app cannot work without is granted. */
    fun criticalOk(ctx: Context): Boolean =
        groups().filter { it.critical }.all { groupGranted(ctx, it) }
}
