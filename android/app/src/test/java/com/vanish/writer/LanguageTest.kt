package com.vanish.writer

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

/** Runs on Android 12, where AppCompat itself applies the chosen language. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], qualifiers = "de-w360dp-h760dp-xhdpi")
class LanguageTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun shot(name: String) {
        rule.waitForIdle()
        val dir = File("build/screens").apply { mkdirs() }
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @After
    fun reset() {
        rule.runOnUiThread { selectLanguage(null) }
    }

    @Test
    fun followsPhoneThenSwitchesInApp() {
        rule.onNodeWithText("Schreiben starten").assertExists()
        shot("setup-gear")
        rule.onNodeWithContentDescription("Einstellungen").performClick()
        rule.onNodeWithText("Systemsprache").assertExists()
        shot("settings")
        rule.onNodeWithText("Sprache", substring = true).performClick()
        rule.onNodeWithText("Systemsprache").assertIsSelected()
        shot("languages")
        val activity = rule.activity
        // The phone's own language: nothing is redrawn, but the check mark still has to move.
        rule.onNodeWithText("Deutsch").performScrollTo().performClick()
        rule.onNodeWithText("Deutsch").assertIsSelected()
        rule.onNodeWithText("Systemsprache").assertIsNotSelected()
        rule.onNodeWithText("Español").performScrollTo().performClick()
        rule.waitForIdle()
        // The language page stays open and shows the new choice.
        rule.onNodeWithText("Idioma").assertExists()
        rule.onNodeWithText("Español").performScrollTo().assertIsSelected()
        assertEquals("es", AppCompatDelegate.getApplicationLocales().toLanguageTags())
        // Robolectric's recreate() leaks the activity's locale into the application, unlike a device.
        RuntimeEnvironment.setQualifiers("+de")
        rule.onAllNodes(isSelectable()).onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("", AppCompatDelegate.getApplicationLocales().toLanguageTags())
        rule.onNodeWithText("Systemsprache").assertIsSelected()
        rule.onNodeWithContentDescription("Zurück").performClick()
        rule.onNodeWithText("Einstellungen").assertExists()
        rule.onNodeWithContentDescription("Zurück").performClick()
        rule.onNodeWithText("Schreiben starten").assertExists()
        assertSame("The screen was rebuilt, which flashes", activity, rule.activity)
    }

    @Test
    fun everyLanguageLoads() {
        val seen = mutableSetOf<String>()
        for (language in LANGUAGES) {
            rule.runOnUiThread { selectLanguage(language) }
            rule.waitForIdle()
            val start = rule.activity.getString(R.string.start_writing)
            seen += start
            rule.onNodeWithText(start).assertExists()
            shot("lang-${language.tag}")
            val gear = rule.onNodeWithContentDescription(rule.activity.getString(R.string.settings))
            val onLeft = gear.fetchSemanticsNode().boundsInRoot.left < 200
            assertEquals(language.tag in setOf("ar", "fa"), onLeft)
        }
        assertEquals(LANGUAGES.size, seen.size)
    }

    /** From Android 13 on the system, not AppCompat, delivers the new language. */
    @Test
    @Config(sdk = [35])
    fun systemDeliveredLanguageRedrawsInPlace() {
        rule.onNodeWithText("Schreiben starten").assertExists()
        rule.runOnUiThread {
            val config = Configuration(rule.activity.resources.configuration)
            config.setLocale(Locale.forLanguageTag("es"))
            @Suppress("DEPRECATION")
            rule.activity.resources.updateConfiguration(config, null)
            rule.activity.onConfigurationChanged(config)
        }
        rule.onNodeWithText("Empezar a escribir").assertExists()
    }
}
