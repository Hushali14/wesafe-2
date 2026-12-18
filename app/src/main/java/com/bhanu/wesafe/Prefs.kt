package com.bhanu.wesafe

import android.content.Context

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("wesafe", Context.MODE_PRIVATE)

    /** One saved contact. */
    class Contact(val name: String, val number: String)

    fun contactList(ctx: Context): List<Contact> {
        val raw = sp(ctx).getString("contacts2", "") ?: ""
        val result = ArrayList<Contact>()
        for (line in raw.split("\n")) {
            if (line.isBlank()) continue
            val parts = line.split("\t")
            val number = (if (parts.size > 1) parts[1] else parts[0]).trim()
            val name = if (parts.size > 1) parts[0].trim() else ""
            if (number.isNotEmpty()) result.add(Contact(name, number))
        }
        return result
    }

    /** Just the phone numbers (what the SMS sender needs). */
    fun contacts(ctx: Context): List<String> = contactList(ctx).map { it.number }

    fun saveContacts(ctx: Context, list: List<Contact>) {
        val raw = list.joinToString("\n") { it.name.replace("\t", " ").replace("\n", " ") + "\t" + it.number }
        sp(ctx).edit().putString("contacts2", raw).apply()
    }

    fun scriptUrl(ctx: Context): String = sp(ctx).getString("script_url", "") ?: ""

    fun setScriptUrl(ctx: Context, url: String) {
        sp(ctx).edit().putString("script_url", url.trim()).apply()
    }

    /** 0 = follow the phone, 1 = light, 2 = dark */
    fun themeMode(ctx: Context): Int = sp(ctx).getInt("theme_mode", 0)

    fun setThemeMode(ctx: Context, mode: Int) {
        sp(ctx).edit().putInt("theme_mode", mode).apply()
    }
}
