package com.vanish.writer

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate

/** The names are saved in preferences, so keep them. */
enum class ThemeMode(@StringRes val label: Int, val nightMode: Int) {
    SYSTEM(R.string.theme_system, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
    LIGHT(R.string.theme_light, AppCompatDelegate.MODE_NIGHT_NO),
    DARK(R.string.theme_dark, AppCompatDelegate.MODE_NIGHT_YES),
}

private const val KEY_THEME = "theme"

private fun preferences(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

fun currentTheme(context: Context): ThemeMode {
    val saved = preferences(context).getString(KEY_THEME, null)
    return ThemeMode.entries.firstOrNull { it.name == saved } ?: ThemeMode.SYSTEM
}

/** Remembers the choice and redraws the app with it. */
fun selectTheme(context: Context, mode: ThemeMode) {
    preferences(context).edit().putString(KEY_THEME, mode.name).apply()
    AppCompatDelegate.setDefaultNightMode(mode.nightMode)
}

class VanishApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Applied before the first activity exists, so the wrong theme never flashes up.
        AppCompatDelegate.setDefaultNightMode(currentTheme(this).nightMode)
    }
}
