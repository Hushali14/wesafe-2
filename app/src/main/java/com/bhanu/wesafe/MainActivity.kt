package com.bhanu.wesafe

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast

/** The single screen of the app: Home / Contacts / Settings tabs. */
class MainActivity : Activity() {

    private companion object {
        const val REQ_PERMS = 100
    }

    private var page = 0
    private var pendingStart = false
    private var pendingTest = false

    private lateinit var pageTitle: TextView
    private lateinit var pageSub: TextView
    private lateinit var pageHome: View
    private lateinit var pageContacts: View
    private lateinit var pageSettings: View

    private lateinit var heroCard: View
    private lateinit var heroTitle: TextView
    private lateinit var heroSub: TextView
    private lateinit var heroEndEmergency: Button
    private lateinit var heroButton: Button
    private lateinit var setupContacts: TextView
    private lateinit var setupPermissions: TextView
    private lateinit var setupDrive: TextView
    private lateinit var statReceived: TextView
    private lateinit var statUploaded: TextView
    private lateinit var statPendingText: TextView
    private lateinit var btnRetryUploads: Button
    private lateinit var activityText: TextView

    private lateinit var name1: EditText
    private lateinit var name2: EditText
    private lateinit var name3: EditText
    private lateinit var phone1: EditText
    private lateinit var phone2: EditText
    private lateinit var phone3: EditText
    private lateinit var driveUrl: EditText
    private lateinit var btnTestDrive: Button

    private lateinit var segSystem: TextView
    private lateinit var segLight: TextView
    private lateinit var segDark: TextView
    private lateinit var permList: TextView
    private lateinit var btnTestTransfer: Button
    private lateinit var aboutText: TextView

    private lateinit var navHomeIcon: ImageView
    private lateinit var navHomeText: TextView
    private lateinit var navContactsIcon: ImageView
    private lateinit var navContactsText: TextView
    private lateinit var navSettingsIcon: ImageView
    private lateinit var navSettingsText: TextView
    private lateinit var btnQuickTheme: ImageView

    private fun <T : View> v(id: Int): T = findViewById(id)

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        // the theme has to be chosen before the screen is built
        setTheme(if (Ui.isDark(this)) R.style.WeSafeDark else R.style.WeSafeLight)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Notifications.ensureChannels(this)

        bindViews()
        if (savedInstanceState == null) loadFields()
        wireClicks()
        page = savedInstanceState?.getInt("page", 0) ?: 0
        showPage(page)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("page", page)
    }

    override fun onResume() {
        super.onResume()
        AppState.listener = { refresh() }
        refresh()
    }

    override fun onPause() {
        AppState.listener = null
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page != 0) showPage(0) else super.onBackPressed()
    }

    // ------------------------------------------------------------------ setup

    private fun bindViews() {
        pageTitle = v(R.id.pageTitle)
        pageSub = v(R.id.pageSub)
        pageHome = v(R.id.pageHome)
        pageContacts = v(R.id.pageContacts)
        pageSettings = v(R.id.pageSettings)

        heroCard = v(R.id.heroCard)
        heroTitle = v(R.id.heroTitle)
        heroSub = v(R.id.heroSub)
        heroEndEmergency = v(R.id.heroEndEmergency)
        heroButton = v(R.id.heroButton)
        setupContacts = v(R.id.setupContacts)
        setupPermissions = v(R.id.setupPermissions)
        setupDrive = v(R.id.setupDrive)
        statReceived = v(R.id.statReceived)
        statUploaded = v(R.id.statUploaded)
        statPendingText = v(R.id.statPendingText)
        btnRetryUploads = v(R.id.btnRetryUploads)
        activityText = v(R.id.activityText)

        name1 = v(R.id.name1)
        name2 = v(R.id.name2)
        name3 = v(R.id.name3)
        phone1 = v(R.id.phone1)
        phone2 = v(R.id.phone2)
        phone3 = v(R.id.phone3)
        driveUrl = v(R.id.driveUrl)
        btnTestDrive = v(R.id.btnTestDrive)

        segSystem = v(R.id.segSystem)
        segLight = v(R.id.segLight)
        segDark = v(R.id.segDark)
        permList = v(R.id.permList)
        btnTestTransfer = v(R.id.btnTestTransfer)
        aboutText = v(R.id.aboutText)

        navHomeIcon = v(R.id.navHomeIcon)
        navHomeText = v(R.id.navHomeText)
        navContactsIcon = v(R.id.navContactsIcon)
        navContactsText = v(R.id.navContactsText)
        navSettingsIcon = v(R.id.navSettingsIcon)
        navSettingsText = v(R.id.navSettingsText)
        btnQuickTheme = v(R.id.btnQuickTheme)
    }

    private fun loadFields() {
        val saved = Prefs.contactList(this)
        val names = listOf(name1, name2, name3)
        val phones = listOf(phone1, phone2, phone3)
        for (i in 0 until 3) {
            if (i < saved.size) {
                names[i].setText(saved[i].name)
                phones[i].setText(saved[i].number)
            }
        }
        driveUrl.setText(Prefs.scriptUrl(this))
    }

    private fun wireClicks() {
        v<View>(R.id.navHome).setOnClickListener { showPage(0) }
        v<View>(R.id.navContacts).setOnClickListener { showPage(1) }
        v<View>(R.id.navSettings).setOnClickListener { showPage(2) }

        btnQuickTheme.setOnClickListener {
            Prefs.setThemeMode(this, if (Ui.isDark(this)) 1 else 2)
            recreate()
        }

        heroEndEmergency.setOnClickListener {
            BleService.endEmergency(this)
        }
        heroButton.setOnClickListener {
            if (BleService.isRunning) {
                BleService.stop(this)
            } else {
                startProtection()
            }
        }
        setupContacts.setOnClickListener { showPage(1) }
        setupPermissions.setOnClickListener { showPage(2) }
        setupDrive.setOnClickListener { showPage(1) }
        btnRetryUploads.setOnClickListener {
            BleService.retryUploads(this)
            toast("Retrying pending uploads...")
        }

        v<Button>(R.id.btnSaveContacts).setOnClickListener { saveContacts() }
        v<Button>(R.id.btnTestSms).setOnClickListener { sendTestSms() }
        v<Button>(R.id.btnSaveDrive).setOnClickListener { saveDrive() }
        btnTestDrive.setOnClickListener { testDrive() }

        segSystem.setOnClickListener { applyThemeMode(0) }
        segLight.setOnClickListener { applyThemeMode(1) }
        segDark.setOnClickListener { applyThemeMode(2) }

        v<Button>(R.id.btnGrant).setOnClickListener { requestMissing() }
        v<Button>(R.id.btnAppInfo).setOnClickListener { openAppInfo() }
        v<Button>(R.id.btnBattery).setOnClickListener { openBatterySettings() }
        btnTestTransfer.setOnClickListener { toggleTestTransfer() }
    }

    // ------------------------------------------------------------------ pages

    private fun showPage(index: Int) {
        page = index
        pageHome.visibility = if (index == 0) View.VISIBLE else View.GONE
        pageContacts.visibility = if (index == 1) View.VISIBLE else View.GONE
        pageSettings.visibility = if (index == 2) View.VISIBLE else View.GONE

        when (index) {
            0 -> {
                pageTitle.text = "WeSafe"
                pageSub.text = "Your safety companion"
            }
            1 -> {
                pageTitle.text = "Contacts"
                pageSub.text = "Who gets alerted"
            }
            else -> {
                pageTitle.text = "Settings"
                pageSub.text = "Appearance, permissions, testing"
            }
        }
        tintNav(navHomeIcon, navHomeText, index == 0)
        tintNav(navContactsIcon, navContactsText, index == 1)
        tintNav(navSettingsIcon, navSettingsText, index == 2)
        refresh()
    }

    private fun tintNav(icon: ImageView, label: TextView, selected: Boolean) {
        val c = Ui.color(this, if (selected) R.attr.wsPrimary else R.attr.wsTextDim)
        icon.imageTintList = ColorStateList.valueOf(c)
        label.setTextColor(c)
    }

    // ------------------------------------------------------------------ drawing the state

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun refresh() {
        btnQuickTheme.imageTintList = ColorStateList.valueOf(Ui.color(this, R.attr.wsText))
        refreshHero()
        refreshSetup()
        statReceived.text = AppState.photosReceived.toString()
        statUploaded.text = AppState.photosUploaded.toString()
        val pending = AppState.photosPending
        if (pending > 0) {
            statPendingText.visibility = View.VISIBLE
            statPendingText.text = "$pending photo(s) waiting on phone to upload to Drive"
            btnRetryUploads.visibility = if (Prefs.scriptUrl(this).isNotBlank()) View.VISIBLE else View.GONE
        } else {
            statPendingText.visibility = View.GONE
            btnRetryUploads.visibility = View.GONE
        }
        activityText.text = AppState.recentText(8)
        refreshSettings()
    }

    private fun refreshHero() {
        val running = BleService.isRunning
        val c1: String
        val c2: String
        val title: String
        val sub: String
        val button: String
        var showReset = false

        if (!running) {
            c1 = "#6B6477"
            c2 = "#4A4556"
            title = "Protection is off"
            sub = "Turn it on and WeSafe watches for your band, even with the screen off."
            button = "Turn on protection"
        } else if (AppState.emergency) {
            c1 = "#E5384F"
            c2 = "#A8112B"
            title = "EMERGENCY ACTIVE"
            sub = "Alerting your contacts and collecting photos.\n" + AppState.connection
            heroEndEmergency.text = "End emergency (Manual reset)"
            showReset = true
            button = "Turn off protection"
        } else if (AppState.testTransfer) {
            c1 = "#D97706"
            c2 = "#92400E"
            title = "TEST TRANSFER ACTIVE"
            sub = "Hotspot & photo server active (no SMS sent).\n" + AppState.connection
            heroEndEmergency.text = "Stop test transfer"
            showReset = true
            button = "Turn off protection"
        } else if (AppState.bandConnected) {
            c1 = "#1FA971"
            c2 = "#0E7A53"
            title = "You're protected"
            sub = "Your band is connected. Say \"help help\" or press its button to raise the alarm."
            button = "Turn off protection"
        } else {
            c1 = "#7C4DF0"
            c2 = "#4B24B5"
            title = "Looking for your band"
            sub = AppState.connection
            button = "Turn off protection"
        }

        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor(c1), Color.parseColor(c2))
        )
        bg.cornerRadius = dp(26f)
        heroCard.background = bg
        heroTitle.text = title
        heroSub.text = sub
        heroEndEmergency.visibility = if (showReset) View.VISIBLE else View.GONE
        heroButton.text = button
    }

    private fun mark(tv: TextView, symbol: String, symbolColor: Int, text: String) {
        val sb = SpannableStringBuilder()
        sb.append(symbol).append("   ")
        sb.setSpan(ForegroundColorSpan(symbolColor), 0, symbol.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val start = sb.length
        sb.append(text)
        sb.setSpan(
            ForegroundColorSpan(Ui.color(this, R.attr.wsText)),
            start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        tv.text = sb
    }

    private fun refreshSetup() {
        val ok = Ui.color(this, R.attr.wsOk)
        val warn = Ui.color(this, R.attr.wsWarn)
        val dim = Ui.color(this, R.attr.wsTextDim)

        val count = Prefs.contacts(this).size
        if (count > 0) mark(setupContacts, "✓", ok, "Emergency contacts saved: $count")
        else mark(setupContacts, "!", warn, "Add an emergency contact")

        if (Perms.criticalOk(this)) mark(setupPermissions, "✓", ok, "Permissions granted")
        else if (Perms.hasApproximateOnlyLocation(this)) mark(setupPermissions, "!", warn, "Set Location to Precise in Settings")
        else mark(setupPermissions, "!", warn, "Permissions needed - tap to fix")

        if (Prefs.scriptUrl(this).isNotBlank()) mark(setupDrive, "✓", ok, "Google Drive backup is on")
        else mark(setupDrive, "○", dim, "Google Drive backup (optional)")
    }

    private fun styleSegment(tv: TextView, selected: Boolean) {
        if (selected) {
            tv.setBackgroundResource(R.drawable.bg_seg_selected)
            tv.setTextColor(Ui.color(this, R.attr.wsOnPrimary))
        } else {
            tv.background = null
            tv.setTextColor(Ui.color(this, R.attr.wsTextDim))
        }
    }

    private fun refreshSettings() {
        val mode = Prefs.themeMode(this)
        styleSegment(segSystem, mode == 0)
        styleSegment(segLight, mode == 1)
        styleSegment(segDark, mode == 2)

        val approxOnly = Perms.hasApproximateOnlyLocation(this)
        val groups = Perms.groups()
        val sb = SpannableStringBuilder()
        for ((index, g) in groups.withIndex()) {
            val isLoc = g.label.startsWith("Location")
            val granted = Perms.groupGranted(this, g)
            val symbol = if (granted) "✓" else if (isLoc && approxOnly) "!" else "✕"
            val symColor = Ui.color(
                this,
                if (granted) R.attr.wsOk else if (isLoc && approxOnly) R.attr.wsWarn else R.attr.wsDanger
            )
            val label = if (isLoc && approxOnly) "Location (Precise required - currently Approximate)" else g.label
            val s0 = sb.length
            sb.append(symbol).append("   ")
            sb.setSpan(ForegroundColorSpan(symColor), s0, s0 + symbol.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val s1 = sb.length
            sb.append(label)
            sb.setSpan(
                ForegroundColorSpan(Ui.color(this, R.attr.wsText)),
                s1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (index < groups.size - 1) sb.append("\n")
        }
        permList.text = sb

        btnTestTransfer.text = if (AppState.testTransfer) {
            "Stop test transfer"
        } else {
            "Test hotspot & photo transfer"
        }

        @Suppress("DEPRECATION")
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
        aboutText.text = "WeSafe $version\n" +
            "Band name: WeSafe_ESP32\n" +
            "Photos are saved on this phone first, then copied to Google Drive if you set it up.\n\n" +
            "WeSafe is a helper, not a replacement for emergency services. " +
            "If you can, always call your local emergency number (112 in India)."
    }

    // ------------------------------------------------------------------ actions

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun applyThemeMode(mode: Int) {
        if (Prefs.themeMode(this) == mode) return
        Prefs.setThemeMode(this, mode)
        recreate()
    }

    private fun saveContacts() {
        val names = listOf(name1, name2, name3)
        val phones = listOf(phone1, phone2, phone3)
        val list = ArrayList<Prefs.Contact>()
        for (i in 0 until 3) {
            val contactName = names[i].text.toString().trim()
            val raw = phones[i].text.toString()
            if (raw.isBlank()) {
                if (contactName.isNotEmpty()) {
                    phones[i].error = "Enter a phone number or clear the name"
                    phones[i].requestFocus()
                    return
                }
                continue
            }
            val number = raw.filter { it.isDigit() || it == '+' }
            if (number.count { it.isDigit() } < 5) {
                phones[i].error = "Enter a valid phone number"
                phones[i].requestFocus()
                return
            }
            list.add(Prefs.Contact(contactName, number))
        }
        Prefs.saveContacts(this, list)
        toast(if (list.isEmpty()) "Contacts cleared" else "Saved ${list.size} contact(s)")
        refresh()
    }

    private fun saveDrive() {
        val url = driveUrl.text.toString().trim()
        if (url.isNotEmpty() && !CloudUploader.isValidScriptUrl(url)) {
            driveUrl.error = "Enter a valid https:// Apps Script URL"
            driveUrl.requestFocus()
            return
        }
        Prefs.setScriptUrl(this, url)
        toast(if (url.isEmpty()) "Drive backup turned off" else "Drive link saved")
        refresh()
    }

    private fun testDrive() {
        val url = driveUrl.text.toString().trim()
        if (url.isEmpty()) {
            driveUrl.error = "Paste your Apps Script /exec link first"
            driveUrl.requestFocus()
            return
        }
        if (!CloudUploader.isValidScriptUrl(url)) {
            driveUrl.error = "Enter a valid https:// Apps Script URL"
            driveUrl.requestFocus()
            return
        }
        btnTestDrive.isEnabled = false
        btnTestDrive.text = "Testing Drive link..."
        CloudUploader.testConnection(url) { ok, msg ->
            if (isFinishing || isDestroyed) return@testConnection
            btnTestDrive.isEnabled = true
            btnTestDrive.text = "Test Drive link"
            AppState.event(msg)
            toast(msg)
            if (ok && Prefs.scriptUrl(this).isBlank()) {
                Prefs.setScriptUrl(this, url)
                refresh()
            }
        }
    }

    private fun sendTestSms() {
        val numbers = Prefs.contacts(this)
        if (numbers.isEmpty()) {
            toast("Save at least one contact first")
            return
        }
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            pendingTest = true
            requestPermissions(arrayOf(Manifest.permission.SEND_SMS), REQ_PERMS)
            return
        }
        val sent = SmsSender.send(
            this, numbers,
            "WeSafe test message. Nothing is wrong - this only checks that alerts reach you."
        )
        toast("Test SMS queued for $sent contact(s) - check Recent activity for carrier status")
    }

    private fun toggleTestTransfer() {
        if (!BleService.isRunning) {
            toast("Turn on protection on Home first")
            showPage(0)
            return
        }
        if (AppState.emergency) {
            toast("An emergency is already active")
            showPage(0)
            return
        }
        if (AppState.testTransfer) {
            BleService.endEmergency(this)
            toast("Stopping test transfer")
        } else {
            BleService.startTestTransfer(this)
            showPage(0)
        }
    }

    private fun startProtection() {
        if (Prefs.contacts(this).isEmpty()) {
            toast("Add at least one emergency contact first")
            showPage(1)
            return
        }
        if (!Perms.criticalOk(this)) {
            pendingStart = true
            requestMissing()
            return
        }
        BleService.start(this)
        refresh()
    }

    private fun requestMissing() {
        val missing = Perms.missing(this)
        if (missing.isEmpty()) {
            toast("All permissions are already granted")
            return
        }
        requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return

        if (pendingTest) {
            pendingTest = false
            if (checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                sendTestSms()
            } else {
                toast("SMS is blocked. Open Settings > Permissions for the fix.")
                showPage(2)
            }
        }
        if (pendingStart) {
            pendingStart = false
            if (Perms.criticalOk(this)) {
                BleService.start(this)
            } else if (Perms.hasApproximateOnlyLocation(this)) {
                toast("Please grant Precise location (not Approximate) in App info > Permissions.")
                showPage(2)
            } else {
                toast("Some permissions are missing. See Settings > Permissions.")
                showPage(2)
            }
        }
        refresh()
    }

    private fun openAppInfo() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        } catch (e: ActivityNotFoundException) {
            toast("Open Settings > Apps > WeSafe manually")
        }
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            openAppInfo()
        }
    }
}
