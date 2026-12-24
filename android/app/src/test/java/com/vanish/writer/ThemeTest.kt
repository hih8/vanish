package com.vanish.writer

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ThemeTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @After
    fun reset() {
        rule.runOnUiThread { selectTheme(rule.activity, ThemeMode.SYSTEM) }
    }

    private fun choose(name: String) {
        rule.onNodeWithText("Theme").performClick()
        rule.onNode(hasText(name) and isSelectable()).performClick()
        rule.waitForIdle()
    }

    /** Checks the configuration, the drawn background and the status bar icons. */
    private fun assertDark(expected: Boolean, screenshot: String) {
        rule.waitForIdle()
        rule.runOnUiThread {
            val activity = rule.activity
            val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            assertEquals(expected, night == Configuration.UI_MODE_NIGHT_YES)
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val background = Color.luminance(bitmap.getPixel(view.width / 2, view.height - 200))
            assertEquals(expected, background < 0.5f)
            val bars = WindowCompat.getInsetsController(activity.window, view)
            assertEquals(!expected, bars.isAppearanceLightStatusBars)
            val dir = File("build/screens").apply { mkdirs() }
            File(dir, "$screenshot.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun switchesInSettingsAndRemembers() {
        rule.onNodeWithContentDescription("Settings").performClick()
        assertDark(false, "theme-system")
        val activity = rule.activity
        choose("Dark")
        assertDark(true, "theme-dark")
        assertSame("The screen was rebuilt, which flashes", activity, rule.activity)
        rule.onNodeWithText("Dark").assertExists()
        assertEquals(ThemeMode.DARK, currentTheme(rule.activity))
        choose("Light")
        assertDark(false, "theme-light")
        choose("Dark")

        // A fresh start of the app applies the saved choice.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        (rule.activity.applicationContext as Application).onCreate()
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xhdpi")
    fun lightOverridesDarkPhone() {
        rule.onNodeWithContentDescription("Settings").performClick()
        assertDark(true, "theme-night-phone")
        choose("Light")
        assertDark(false, "theme-light-on-night-phone")
    }
}
