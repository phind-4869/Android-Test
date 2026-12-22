package com.phind.androidtest

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Switch
import android.widget.TextView
import com.phind.androidtest.data.AppPreferences
import com.phind.androidtest.ui.PermissionManager

class MainActivity : Activity() {
    private lateinit var preferences: AppPreferences
    private lateinit var container: FrameLayout
    private var page = HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        preferences = AppPreferences(this)
        if (preferences.darkMode) setTheme(R.style.AppThemeDark)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        if (Build.VERSION.SDK_INT >= 35) {
            val root = findViewById<View>(android.R.id.content)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        container = findViewById(R.id.page_container)
        findViewById<Button>(R.id.nav_home).setOnClickListener { navigate(HOME) }
        findViewById<Button>(R.id.nav_settings).setOnClickListener { navigate(SETTINGS) }
        navigate(savedInstanceState?.getString("page") ?: HOME)
    }

    private fun navigate(destination: String) {
        page = destination
        container.removeAllViews()
        val layout = when (page) {
            SETTINGS -> R.layout.page_settings
            DIGITS -> R.layout.page_digits
            else -> R.layout.page_home
        }
        layoutInflater.inflate(layout, container, true)
        findViewById<Button>(R.id.nav_home).isSelected = page == HOME
        findViewById<Button>(R.id.nav_settings).isSelected = page == SETTINGS
        if (page == SETTINGS) bindSettings()
        if (page == HOME) {
            findViewById<Button>(R.id.open_chat).setOnClickListener {
                startActivity(Intent(this, com.phind.androidtest.chat.ChatActivity::class.java))
            }
            findViewById<Button>(R.id.open_digits).setOnClickListener { navigate(DIGITS) }
            findViewById<Button>(R.id.open_lab).setOnClickListener {
                startActivity(Intent(this, com.phind.androidtest.lab.LabActivity::class.java))
            }
        }
        if (page == DIGITS) bindDigits()
    }

    private fun bindDigits() {
        val pad = findViewById<com.phind.androidtest.ui.DigitPad>(R.id.digit_pad)
        val result = findViewById<TextView>(R.id.digit_result)
        val model = assets.open("digits.mlp").use { com.phind.androidtest.ml.DigitNetwork(it) }
        findViewById<Button>(R.id.recognize_digit).setOnClickListener {
            val input = pad.toModelInput()
            if (input == null) {
                result.setText(R.string.digit_empty)
            } else {
                val scores = model.predict(input)
                val top = scores.indices.sortedByDescending { scores[it] }.take(3)
                result.text = getString(R.string.digit_prediction, top.first()) + "\n" +
                    top.joinToString("   ") { digit -> "$digit：${(scores[digit] * 100).toInt()}%" }
            }
        }
        findViewById<Button>(R.id.clear_digit).setOnClickListener {
            pad.clear()
            result.setText(R.string.digit_hint)
        }
        pad.onDrawStarted = { result.setText(R.string.digit_hint) }
    }

    private fun bindSettings() {
        findViewById<Switch>(R.id.dark_mode).apply {
            isChecked = preferences.darkMode
            setOnCheckedChangeListener { _, checked ->
                preferences.darkMode = checked
                recreate()
            }
        }
        findViewById<Button>(R.id.permission_button).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33 &&
                (!preferences.notificationAsked || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
            ) {
                preferences.notificationAsked = true
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
            } else {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        updatePermissionStatus()
    }

    private fun updatePermissionStatus() {
        if (page != SETTINGS) return
        val allowed = PermissionManager.notificationsAllowed(this)
        findViewById<TextView>(R.id.permission_status).setText(
            if (allowed) R.string.permission_granted else R.string.permission_needed
        )
        findViewById<Button>(R.id.permission_button).apply {
            visibility = if (allowed) View.GONE else View.VISIBLE
            val settingsNeeded = Build.VERSION.SDK_INT < 33 ||
                (preferences.notificationAsked && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
            setText(if (settingsNeeded) R.string.open_settings else R.string.notification_permission)
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFICATION_REQUEST) updatePermissionStatus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (page != HOME) navigate(HOME) else super.onBackPressed()
    }

    companion object {
        private const val HOME = "home"
        private const val SETTINGS = "settings"
        private const val DIGITS = "digits"
        private const val NOTIFICATION_REQUEST = 100
    }
}
