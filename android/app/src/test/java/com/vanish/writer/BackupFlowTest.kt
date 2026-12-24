package com.vanish.writer

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class BackupFlowTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private lateinit var vm: WriterViewModel
    private lateinit var store: DraftStore

    @Before
    fun launch() {
        rule.runOnUiThread { vm = ViewModelProvider(rule.activity)[WriterViewModel::class.java] }
        val dir = File(vm.getApplication<Application>().filesDir, "drafts")
        dir.deleteRecursively()
        store = DraftStore(dir, { "New draft" }, { emptySet() })
        rule.runOnUiThread { vm.refreshLibrary() }
        rule.onNodeWithContentDescription("Settings").performClick()
    }

    private fun waitFor(condition: () -> Boolean) = rule.waitUntil(20_000) {
        rule.waitForIdle()
        condition()
    }

    private fun shot(name: String, view: View) {
        rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val dir = File("build/screens").apply { mkdirs() }
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Answers the system's file screen, during which the app is in the background. */
    private fun choose(action: String, uri: Uri): Intent {
        val request = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(action, request.intent.action)
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.runOnUiThread {
            shadowOf(rule.activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        return request.intent
    }

    private fun import(content: ByteArray) {
        val uri = Uri.parse("content://test/import")
        // The view model may belong to another test's application, see DrawerTest.
        shadowOf(vm.getApplication<Application>().contentResolver)
            .registerInputStream(uri, ByteArrayInputStream(content))
        rule.onNodeWithText("Import").performClick()
        rule.waitForIdle()
        choose(Intent.ACTION_OPEN_DOCUMENT, uri)
        waitFor { vm.importState != null && vm.importState != ImportState.Running }
    }

    @Test
    fun exportsAndImportsInSettings() {
        rule.onNodeWithText("Export everything").performClick()
        rule.waitForIdle()
        assertTrue(ShadowToast.getTextOfLatestToast().startsWith("No drafts yet"))

        rule.runOnUiThread {
            store.saveText(1, "Hello world")
            store.createFolder("Leo")
            vm.refreshLibrary()
        }
        rule.waitForIdle()
        shot("settings", rule.activity.window.decorView)
        rule.onNodeWithText("Export everything").performClick()
        waitFor { vm.pendingExport != null }
        rule.waitForIdle()
        val saved = ByteArrayOutputStream()
        val uri = Uri.parse("content://test/export")
        shadowOf(rule.activity.contentResolver).registerOutputStream(uri, saved)
        val name = choose(Intent.ACTION_CREATE_DOCUMENT, uri).getStringExtra(Intent.EXTRA_TITLE)!!
        assertTrue(name, name.matches(Regex("Vanish \\d{4}-\\d\\d-\\d\\d\\.zip")))
        assertEquals("Exported", ShadowToast.getTextOfLatestToast())

        rule.runOnUiThread {
            vm.deleteDraft(1)
            vm.deleteFolder(vm.library.folders.single().id)
        }
        import(saved.toByteArray())
        rule.onNodeWithText("Import finished").assertExists()
        rule.onNodeWithText("Added: 1").assertExists()
        val dialog = rule.onNodeWithText("Added: 1").fetchSemanticsNode().root as ViewRootForTest
        shot("import-done", dialog.view.rootView)
        assertEquals("Hello world", vm.library.drafts.single().text)
        assertEquals("Leo", vm.library.folders.single().name)
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText("Import finished").assertDoesNotExist()

        import("Something else".toByteArray())
        rule.onNodeWithText("was not exported from Vanish", substring = true).assertExists()
        assertEquals(1, vm.library.drafts.size)
    }

    private fun answer(uri: Uri) {
        val request = shadowOf(rule.activity).nextStartedActivityForResult
        rule.runOnUiThread {
            shadowOf(rule.activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h470dp-mdpi")
    fun automaticBackupCanBeSetUpAndRestored() {
        val cloud = FakeCloud.install()
        rule.runOnUiThread {
            vm.turnOffBackup()
            vm.removeBackupPassword()
            store.saveText(1, "Hello world")
            vm.refreshLibrary()
        }
        rule.onNodeWithText("Automatic backup").performScrollTo().performClick()
        rule.onNodeWithText("Turn off").assertDoesNotExist()
        rule.onNodeWithText("Password").performScrollTo().performClick()
        val fields = rule.onAllNodes(dialogField)
        fields[0].performTextInput("geheim")
        fields[1].performTextInput("geheim")
        rule.onNode(hasText("Save") and hasClickAction()).performClick()
        waitFor { vm.backupStatus.hasPassword }

        rule.onNodeWithText("Choose a folder").performScrollTo().performClick()
        rule.waitForIdle()
        answer(FakeCloud.TREE)
        waitFor { vm.backupStatus.savedAt > 0 }
        assertEquals("Backup saved", ShadowToast.getTextOfLatestToast())
        rule.onNodeWithText("Location: Backups").assertExists()
        rule.onNodeWithText("Turn off").assertExists()
        val file = cloud.listFiles()!!.single()
        assertTrue(!String(file.readBytes(), Charsets.ISO_8859_1).contains("Hello world"))

        rule.runOnUiThread {
            vm.deleteDraft(1)
            vm.openSettings()
        }
        val uri = Uri.parse("content://test/locked")
        shadowOf(vm.getApplication<Application>().contentResolver)
            .registerInputStream(uri, ByteArrayInputStream(file.readBytes()))
        rule.runOnUiThread { vm.importFrom(uri) }
        waitFor { vm.importState is ImportState.Locked }
        rule.onNode(dialogField).performTextInput("falsch")
        rule.onNode(hasText("Unlock") and hasClickAction()).performClick()
        waitFor { rule.onAllNodesWithText("Wrong password").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(dialogField).performTextInput("geheim")
        rule.onNode(hasText("Unlock") and hasClickAction()).performClick()
        waitFor { vm.importState is ImportState.Finished }
        assertEquals("Hello world", vm.library.drafts.single().text)
        rule.runOnUiThread { vm.turnOffBackup() }
        assertEquals(1, cloud.listFiles()!!.size)
    }

    @Test
    fun backupPageLooksRight() {
        FakeCloud.install()
        rule.runOnUiThread {
            vm.removeBackupPassword()
            store.saveText(1, "Hello world")
            vm.openBackup()
        }
        rule.waitForIdle()
        shot("backup-off", rule.activity.window.decorView)
        rule.runOnUiThread { assertTrue(vm.chooseBackupPlace(FakeCloud.TREE, isFolder = true)) }
        rule.runOnUiThread { vm.backUp(force = true) {} }
        waitFor { vm.backupStatus.savedAt > 0 && !vm.isBackingUp }
        rule.waitForIdle()
        shot("backup-on", rule.activity.window.decorView)
        rule.runOnUiThread { vm.turnOffBackup() }
    }
}
