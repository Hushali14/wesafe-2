package com.bhanu.wesafe

import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue

object Ui {
    /** True when the screen should be dark, taking the user's choice (or the phone's setting) into account. */
    fun isDark(ctx: Context): Boolean {
        return when (Prefs.themeMode(ctx)) {
            1 -> false
            2 -> true
            else -> {
                val night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                night == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    /** Looks up a colour from the current theme (for example R.attr.wsText). */
    fun color(ctx: Context, attr: Int): Int {
        val value = TypedValue()
        ctx.theme.resolveAttribute(attr, value, true)
        return value.data
    }
}
