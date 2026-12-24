package com.vanish.writer

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.IdlingPolicies
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Robolectric never goes idle with a text field in a dialog on larger screens, even without app code. */
private const val SMALL = "w320dp-h470dp-mdpi"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-night-xhdpi")
class DrawerTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private lateinit var store: DraftStore
    private lateinit var vm: WriterViewModel

    @Before
    fun launch() {
        IdlingPolicies.setMasterPolicyTimeout(10, TimeUnit.SECONDS)
        rule.runOnUiThread { vm = ViewModelProvider(rule.activity)[WriterViewModel::class.java] }
        // Under Robolectric the view model can hold an earlier test's application, so ask it.
        val dir = File(vm.getApplication<Application>().filesDir, "drafts")
        dir.deleteRecursively()
        store = DraftStore(dir, { "New draft" }, { emptySet() })
        store.createFolder("Leo")
        listOf("Dec 14", "Dec 9", "Zebra").forEachIndexed { i, name ->
            store.saveText(i + 1L, "Text of $name")
            store.renameDraft(i + 1L, name)
        }
        rule.runOnUiThread {
            vm.refreshLibrary()
            vm.expandAll(false)
            vm.changeSortOrder(SortOrder.NAME_ASC)
        }
        rule.onNodeWithContentDescription("Saved drafts").performClick()
        rule.waitForIdle()
    }

    private fun shot(name: String, view: View = rule.activity.window.decorView) {
        rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val dir = File("build/screens").apply { mkdirs() }
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun folderOf(name: String): String? {
        val library = store.load()
        val id = library.drafts.single { it.name == name }.folderId
        return library.folders.firstOrNull { it.id == id }?.name
    }

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    /** Holds [from], drags it onto [to] and releases there. */
    private fun drag(from: String, to: String, screenshot: String? = null) {
        val delta = top(to) - top(from)
        // The floating label repeats the name, but only the row can be tapped.
        val node = rule.onNode(hasText(from) and hasClickAction())
        node.performTouchInput {
            down(center)
            advanceEventTime(700)
            moveBy(Offset(0f, delta / 2))
            moveBy(Offset(0f, delta / 2))
        }
        if (screenshot != null) {
            rule.waitForIdle()
            shot(screenshot)
        }
        node.performTouchInput { up() }
        rule.waitForIdle()
    }

    @Test
    fun sortSheetSlidesUpAndCloses() {
        rule.onNodeWithContentDescription("Sort order").performClick()
        rule.onNodeWithText("Name (A to Z)").assertIsSelected()
        val sheet = rule.onNodeWithText("Name (A to Z)").fetchSemanticsNode().root as ViewRootForTest
        shot("sheet", sheet.view.rootView)
        rule.onNodeWithText("Created time (new to old)").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Created time (new to old)").assertDoesNotExist()
        assertEquals(true, top("Zebra") < top("Dec 14"))
        rule.onNodeWithContentDescription("Sort order").performClick()
        rule.onNodeWithText("Created time (new to old)").assertIsSelected()
    }

    @Test
    fun dragIntoFolderAndBackOut() {
        shot("drawer")
        drag("Zebra", "Leo", "drag")
        assertEquals("Leo", folderOf("Zebra"))
        shot("drawer-moved")
        drag("Zebra", "Dec 9")
        assertEquals(null, folderOf("Zebra"))
        rule.onNodeWithText("Start writing").assertExists()
    }

    @Test
    @Config(qualifiers = SMALL)
    fun holdOpensMenuWithoutOpeningDraft() {
        rule.onNodeWithText("Zebra").performTouchInput {
            down(center)
            advanceEventTime(700)
            up()
        }
        rule.onNodeWithText("Rename").performScrollTo().performClick()
        rule.onNode(dialogField).performTextReplacement("Yak")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Yak").assertExists()
        rule.onNodeWithText("Text of Zebra").assertDoesNotExist()
        rule.onNodeWithText("Yak").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Text of Zebra").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = SMALL)
    fun toolbarWorks() {
        rule.onNodeWithContentDescription("New folder").performClick()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNode(dialogField).performTextInput("Diary")
        rule.onNodeWithText("Save").performClick()
        assertEquals(true, top("Diary") < top("Leo"))

        store.moveDraft(1, store.load().folders.single { it.name == "Leo" }.id)
        rule.onNodeWithText("Zebra").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        rule.onNodeWithText("Move").performScrollTo().performClick()
        rule.onNode(hasText("Diary") and hasAnyAncestor(isDialog())).performClick()
        rule.waitForIdle()
        assertEquals("Diary", folderOf("Zebra"))

        rule.onNodeWithContentDescription("Collapse all").performClick()
        rule.onNodeWithText("Zebra").assertDoesNotExist()
        rule.onNodeWithContentDescription("Expand all").performClick()
        rule.onNodeWithText("Zebra").assertExists()
        rule.onNodeWithText("Dec 14").assertExists()

        rule.onNodeWithContentDescription("Sort order").performClick()
        rule.onNodeWithText("Name (Z to A)").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Name (Z to A)").assertDoesNotExist()
        assertEquals(true, top("Leo") < top("Diary"))

        rule.onNodeWithText("Diary").performTouchInput { longClick() }
        rule.onNodeWithText("Delete").performScrollTo().performClick()
        rule.onNodeWithText("Delete").performClick()
        assertEquals(null, folderOf("Zebra"))

        rule.onNodeWithContentDescription("New draft").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Start writing").assertIsDisplayed()
    }

    /** Lets the main thread run between checks, which waitUntil alone does not do. */
    private fun waitFor(condition: () -> Boolean) = rule.waitUntil(20_000) {
        rule.waitForIdle()
        condition()
    }

    private fun waitForText(text: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForIcon(label: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
    }

    private fun enterPassword(password: String) {
        rule.onNode(dialogField).performTextInput(password)
        rule.onNode(hasText("Unlock") and hasClickAction()).performClick()
    }

    private val isSecure: Boolean
        get() = rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    @Config(qualifiers = SMALL)
    fun lockFolderWithPassword() {
        drag("Zebra", "Leo")
        // Without a password there is no icon, only the menu.
        rule.onNodeWithContentDescription("Unlock").assertDoesNotExist()
        rule.onNodeWithContentDescription("Lock").assertDoesNotExist()
        rule.onNodeWithText("Leo").performTouchInput { longClick() }
        rule.onNodeWithText("Lock with password").performScrollTo().performClick()
        val fields = rule.onAllNodes(dialogField)
        val confirm = rule.onNode(hasText("Lock") and hasClickAction())
        fields[0].performTextInput("abc")
        rule.onNodeWithText("Use at least 4 characters").assertExists()
        fields[0].performTextReplacement("secret")
        fields[1].performTextInput("secreT")
        rule.onNodeWithText("The passwords do not match").assertExists()
        val dialog = rule.onNodeWithText("The passwords do not match").fetchSemanticsNode().root as ViewRootForTest
        shot("password", dialog.view.rootView)
        confirm.assertIsNotEnabled()
        fields[1].performTextReplacement("secret")
        confirm.performClick()
        waitForIcon("Unlock")
        rule.onNodeWithText("Zebra").assertDoesNotExist()
        assertEquals(false, isSecure)

        // A wrong password keeps it shut, the right one shows the drafts.
        rule.onNodeWithText("Leo").performClick()
        enterPassword("wrong")
        waitForText("Wrong password")
        enterPassword("secret")
        waitForIcon("Lock")
        rule.onNodeWithText("Zebra").assertExists()
        assertEquals(true, isSecure)

        // The lock icon locks without asking.
        rule.onNodeWithContentDescription("Lock").performClick()
        rule.onNodeWithText("Zebra").assertDoesNotExist()

        // Moving into the locked folder asks first and then moves.
        drag("Dec 9", "Leo")
        rule.onNodeWithText("Dec 9").assertExists()
        enterPassword("secret")
        waitForIcon("Lock")
        assertEquals(true, top("Dec 9") > top("Leo") && top("Dec 9") < top("Dec 14"))

        // Leaving the app while reading locks the folder and closes the draft.
        rule.onNodeWithText("Zebra").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Text of Zebra").assertExists()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        rule.onNodeWithText("Text of Zebra").assertDoesNotExist()
        rule.onNodeWithText("Start writing").assertExists()
        rule.onNodeWithContentDescription("Unlock").assertExists()
        assertEquals(false, isSecure)
    }

    @Test
    fun lockIconsLookRight() {
        rule.runOnUiThread {
            val id = store.load().folders.single().id
            val (lock, key) = FolderLock.create(id, "secret", iterations = 10)
            vm.moveDraft(3, id)
            store.protect(id, lock, key)
            store.createFolder("Notes")
            vm.refreshLibrary()
        }
        rule.waitForIdle()
        shot("locked")
    }

    /** Answers the system's save dialog, during which the app is in the background. */
    private fun saveAs(expectedName: String, expectedType: String): ByteArray {
        val request = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        assertEquals(expectedName, request.intent.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(expectedType, request.intent.type)
        val saved = ByteArrayOutputStream()
        val uri = Uri.parse("content://test/$expectedName")
        shadowOf(rule.activity.contentResolver).registerOutputStream(uri, saved)
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.runOnUiThread {
            shadowOf(rule.activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals("Exported", ShadowToast.getTextOfLatestToast())
        assertEquals(null, vm.pendingExport)
        return saved.toByteArray()
    }

    @Test
    fun exportsDraftAsTextFile() {
        rule.onNodeWithText("Zebra").performTouchInput { longClick() }
        val sheet = rule.onNodeWithText("Export as file").fetchSemanticsNode().root as ViewRootForTest
        shot("actions", sheet.view.rootView)
        rule.onNodeWithText("Export as file").performClick()
        rule.waitForIdle()
        assertEquals("Text of Zebra", String(saveAs("Zebra.txt", "text/plain")))
    }

    @Test
    fun exportsFolderAsZip() {
        drag("Zebra", "Leo")
        rule.onNodeWithText("Leo").performTouchInput { longClick() }
        rule.onNodeWithText("Export as locked ZIP").assertDoesNotExist()
        rule.onNodeWithText("Export as ZIP").performClick()
        rule.waitForIdle()
        val zip = ZipInputStream(ByteArrayInputStream(saveAs("Leo.zip", "application/zip")))
        assertEquals("Zebra.txt", zip.nextEntry.name)
        assertEquals("Text of Zebra", String(zip.readBytes()))
        assertEquals(null, zip.nextEntry)
    }

    private fun protectLeo(vararg drafts: Long) {
        rule.runOnUiThread {
            val id = store.load().folders.single().id
            drafts.forEach { vm.moveDraft(it, id) }
            val (lock, key) = FolderLock.create(id, "secret", iterations = 10)
            store.protect(id, lock, key)
            vm.lockFolder(id)
        }
        rule.waitForIdle()
    }

    private fun exportLeo(password: String) {
        rule.onNode(dialogField).performTextInput(password)
        rule.onNode(hasText("Export as locked ZIP") and hasClickAction()).performClick()
    }

    @Test
    @Config(qualifiers = SMALL)
    fun exportsLockedFolderAsLockedZip() {
        protectLeo(3)
        rule.onNodeWithText("Leo").performTouchInput { longClick() }
        rule.onNodeWithText("Export as ZIP").assertDoesNotExist()
        rule.onNodeWithText("Export as locked ZIP").performScrollTo().performClick()
        rule.waitForIdle()
        val dialog = rule.onNode(dialogField).fetchSemanticsNode().root as ViewRootForTest
        shot("export", dialog.view.rootView)
        exportLeo("wrong")
        waitForText("Wrong password")
        assertEquals(null, vm.pendingExport)
        exportLeo("secret")
        waitFor { vm.pendingExport != null }
        rule.waitForIdle()
        // Exporting does not open the folder.
        rule.onNodeWithContentDescription("Unlock").assertExists()
        rule.onNodeWithText("Zebra").assertDoesNotExist()
        val saved = saveAs("Leo.zip", "application/zip")
        assertEquals(false, String(saved, Charsets.ISO_8859_1).contains("Zebra"))
    }

    @Test
    @Config(qualifiers = SMALL)
    fun emptyLockedFolderIsNotExported() {
        protectLeo()
        rule.onNodeWithText("Leo").performTouchInput { longClick() }
        rule.onNodeWithText("Export as locked ZIP").performScrollTo().performClick()
        exportLeo("secret")
        waitFor { ShadowToast.getTextOfLatestToast() == "This folder is empty" }
        assertEquals(null, vm.pendingExport)
    }

    private fun openMoveSheet(draft: String) {
        rule.onNodeWithText(draft).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        rule.onNodeWithText("Move").performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun inSheet(text: String) = rule.onNode(hasText(text) and isSelectable() and hasAnyAncestor(isDialog()))

    @Test
    @Config(qualifiers = SMALL)
    fun moveSheetFindsFolders() {
        rule.runOnUiThread {
            (1..12).forEach { vm.createFolder("Untitled $it") }
        }
        openMoveSheet("Zebra")
        inSheet("/").assertIsSelected()
        val search = rule.onNode(dialogField)
        search.performTextInput("TITLED 12")
        inSheet("/").assertDoesNotExist()
        inSheet("Untitled 1").assertDoesNotExist()
        search.performImeAction()
        rule.waitForIdle()
        assertEquals("Untitled 12", folderOf("Zebra"))

        openMoveSheet("Dec 9")
        search.performTextInput("xyz")
        rule.onNodeWithText("No folder found").assertExists()
        search.performImeAction()
        // The cross empties the field first and then closes the sheet.
        rule.onNodeWithContentDescription("Cancel").performClick()
        inSheet("Leo").performClick()
        rule.waitForIdle()
        assertEquals("Leo", folderOf("Dec 9"))
        openMoveSheet("Dec 14")
        rule.onNodeWithContentDescription("Cancel").performClick()
        rule.waitForIdle()
        inSheet("/").assertDoesNotExist()
        assertEquals(null, folderOf("Dec 14"))
    }

    @Test
    fun moveSheetLooksRight() {
        rule.runOnUiThread {
            (1..12).forEach { vm.createFolder("Untitled $it") }
        }
        openMoveSheet("Zebra")
        val sheet = inSheet("Untitled 1").fetchSemanticsNode().root as ViewRootForTest
        shot("move", sheet.view.rootView)
        inSheet("Untitled 1").performClick()
        rule.waitForIdle()
        assertEquals("Untitled 1", folderOf("Zebra"))
    }
}

/** Any text field except the page on the start screen, which stays behind dialogs. */
val dialogField = hasSetTextAction() and !hasContentDescription("Start writing")
