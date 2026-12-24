package com.vanish.writer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AppFlowTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    /** Robolectric shares one view model application between tests, so earlier drafts can linger. */
    @Before
    fun emptyLibrary() {
        rule.runOnUiThread {
            val vm = ViewModelProvider(rule.activity)[WriterViewModel::class.java]
            vm.refreshLibrary()
            vm.library.drafts.forEach { vm.deleteDraft(it.id) }
            vm.library.folders.forEach { vm.deleteFolder(it.id) }
            vm.changeNextSession(SessionConfig(Goal.Time(5), hardcore = false))
        }
    }

    private fun advance(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        rule.waitForIdle()
    }

    private fun shot(name: String, view: View = rule.activity.window.decorView) {
        rule.waitForIdle()
        val dir = File("build/screens").apply { mkdirs() }
        rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** The page itself has no label once writing has started, and dialogs are closed by then. */
    private val page = hasSetTextAction()

    private fun type(text: String) {
        rule.onNode(page).performTextInput(text)
        rule.waitForIdle()
    }

    private fun pickGoal(vararg steps: String) {
        rule.onNodeWithText("5 min").performClick()
        steps.forEach { rule.onNodeWithText(it).performScrollTo().performClick() }
        rule.waitForIdle()
    }

    /** The custom fields of time and words look alike, so this opens the one at [index]. */
    private fun openCustom(index: Int): SemanticsNodeInteraction {
        rule.onNodeWithText("5 min").performClick()
        rule.onAllNodesWithText("Custom")[index].performScrollTo().performClick()
        return rule.onNode(dialogField)
    }

    @Test
    fun firstLetterStartsAndIdlingErases() {
        shot("setup")
        rule.onNode(page).performClick()
        rule.onNodeWithText("5:00 left").assertExists()
        rule.onNodeWithText("The clock starts with your first letter.").assertExists()
        rule.onNodeWithText("Start writing").assertDoesNotExist()
        shot("setup-tapped")
        advance(10_000)
        rule.onNodeWithText("5:00 left").assertExists()
        type("The lighthouse keeper had not slept in three days")
        rule.onNodeWithText("Start writing").assertDoesNotExist()
        rule.onNode(page).assertIsFocused()
        shot("writing")
        advance(3_500)
        shot("fading")
        advance(2_000)
        rule.onNodeWithText("It's gone.").assertExists()
        rule.onNodeWithText("You stopped typing. Words erased: 9.").assertExists()
        shot("erased")
        rule.onNodeWithText("Try again").performClick()
        rule.onNodeWithText("Start writing").assertExists()
    }

    @Test
    fun goingBackWithoutTextNeedsNoQuestion() {
        rule.onNode(page).performClick()
        rule.onNodeWithText("5:00 left").assertExists()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Start writing").assertExists()
        rule.onNode(page).assertIsNotFocused()
        pickGoal("20 min")
        rule.onNodeWithText("Start writing").assertExists()
        rule.onNode(page).performClick()
        rule.onNodeWithText("20:00 left").assertExists()
    }

    private fun setKeyboard(visible: Boolean) {
        rule.runOnUiThread {
            val size = Insets.of(0, 0, 0, if (visible) 600 else 0)
            val insets = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), size)
                .setVisible(WindowInsets.Type.ime(), visible)
                .build()
            rule.activity.window.decorView.dispatchApplyWindowInsets(insets)
        }
        rule.waitForIdle()
    }

    @Test
    fun closingTheKeyboardLeavesOnlyAnEmptyPage() {
        rule.onNode(page).performClick()
        setKeyboard(true)
        rule.onNodeWithText("5:00 left").assertExists()
        setKeyboard(false)
        rule.onNodeWithText("Start writing").assertExists()
        rule.onNode(page).performClick()
        setKeyboard(true)
        type("Hello")
        setKeyboard(false)
        rule.onNodeWithText("Words: 1").assertExists()
    }

    @Test
    fun deletingAnAccidentalLetterStopsTheClock() {
        type("a")
        rule.onNodeWithText("5:00 left").assertExists()
        rule.onNode(page).performTextReplacement("")
        advance(10_000)
        rule.onNodeWithText("5:00 left").assertExists()
        type("b")
        rule.onNodeWithText("Words: 1").assertExists()
    }

    @Test
    fun leavingAsksFirst() {
        type("Some words")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Keep writing").performClick()
        rule.onNodeWithText("Words: 2").assertExists()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Erase and leave").performClick()
        rule.onNodeWithText("Start writing").assertExists()
        rule.onNode(page).assertIsNotFocused()
    }

    @Test
    fun hardcoreWordGoalSavesDraft() {
        pickGoal("75 words")
        rule.onNode(isToggleable()).performClick()
        rule.onNodeWithText("Your text is hidden", substring = true).assertExists()
        shot("setup-hardcore")
        type("rain ".repeat(40))
        shot("hardcore")
        type("rain ".repeat(35))
        advance(10_000)
        rule.onNodeWithText("Goal reached. Draft saved.").assertExists()
        shot("completed")
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText("75 words").assertExists()
        rule.onNodeWithContentDescription("Saved drafts").performClick()
        rule.onNodeWithText("rain rain rain rain").performClick()
        rule.onNodeWithText("Words: 75", substring = true).assertIsDisplayed()
        shot("reader")
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Share").assertExists()
        rule.onNodeWithText("Delete").performScrollTo().performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Start writing").assertExists()
        rule.onNodeWithText("No drafts yet. Finish a session and it is saved here.").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun customWordGoal() {
        val field = openCustom(1)
        rule.onNodeWithText("Save").assertIsNotEnabled()
        field.performTextInput("0")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        field.performTextReplacement("3")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.onNodeWithText("3 words").assertExists()
        type("one two")
        rule.onNodeWithText("Goal: 3 words").assertExists()
        type(" three")
        rule.onNodeWithText("Goal reached. Draft saved.").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun customMinutes() {
        val field = openCustom(0)
        field.performTextInput("601")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        field.performTextReplacement("7")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.onNodeWithText("7 min").assertExists()
        type("a")
        rule.onNodeWithText("7:00 left").assertExists()
    }

    @Test
    fun goalSheet() {
        rule.onNodeWithText("5 min").performClick()
        rule.waitForIdle()
        val sheet = rule.onNodeWithText("Word count").fetchSemanticsNode().root as ViewRootForTest
        shot("goal", sheet.view.rootView)
        rule.onNodeWithText("20 min").performClick()
        rule.onNodeWithText("20 min").assertExists()
    }
}
