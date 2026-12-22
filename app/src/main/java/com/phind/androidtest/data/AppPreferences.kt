package com.phind.androidtest.data

import android.content.Context
import android.content.res.Configuration

class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("app_preferences", Context.MODE_PRIVATE)
    private val systemDark = context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    var darkMode: Boolean
        get() = prefs.getBoolean("dark_mode", systemDark)
        set(value) { prefs.edit().putBoolean("dark_mode", value).apply() }

    var notificationAsked: Boolean
        get() = prefs.getBoolean("notification_asked", false)
        set(value) { prefs.edit().putBoolean("notification_asked", value).apply() }
}
