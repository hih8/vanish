package com.vanish.writer

import android.app.Application
import android.app.job.JobScheduler
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoBackupTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val app: Application = RuntimeEnvironment.getApplication()
    private lateinit var cloud: File
    private lateinit var store: DraftStore
    private lateinit var backup: AutoBackup

    @Before
    fun setUp() {
        cloud = FakeCloud.install()
        store = DraftStore(temp.root.resolve("drafts"), { "New" }, { emptySet() })
        backup = AutoBackup(app)
        store.saveText(1, "First draft")
    }

    private fun run(force: Boolean = false): BackupOutcome {
        val job = CoroutineScope(Dispatchers.Default).async { backup.run(store, force) }
        val end = System.nanoTime() + 20_000_000_000
        while (!job.isCompleted) {
            check(System.nanoTime() < end) { "Timeout" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
        @Suppress("OPT_IN_USAGE")
        return job.getCompleted()
    }

    private fun files() = cloud.listFiles()!!.sortedBy { it.name }

    private fun age(key: String, days: Int) {
        app.getSharedPreferences("backup", Context.MODE_PRIVATE).edit()
            .putLong(key, System.currentTimeMillis() - days * 86_400_000L - 1000).commit()
    }

    @Test
    fun savesOnlyWhenSomethingChanged() {
        assertEquals(BackupOutcome.NOTHING_TO_DO, run(force = true))
        assertFalse(backup.isDue())
        assertTrue(backup.choose(FakeCloud.TREE, isFolder = true))
        assertTrue(backup.isDue())
        assertEquals("Backups", backup.status().placeName)
        assertEquals(BackupOutcome.SAVED, run())
        assertFalse(backup.isDue())
        assertTrue(files().single().name.matches(Regex("Vanish [-\\d]+ [-\\d]+\\.zip")))
        assertEquals("First draft", String(BackupFile.read(files().single().readBytes())!!.drafts.single().content))

        assertEquals(BackupOutcome.NOTHING_TO_DO, run())
        store.renameDraft(1, "Other name")
        assertEquals(BackupOutcome.SAVED, run())
        store.createFolder("Leo")
        assertEquals(BackupOutcome.SAVED, run())
        assertEquals(BackupOutcome.SAVED, run(force = true))
        assertEquals(4, files().size)
    }

    @Test
    fun keepsTenAndNeverTouchesOtherFiles() {
        cloud.resolve("Vanish 2020-01-01 00-00-00.zip").writeText("from another phone")
        cloud.resolve("photo.jpg").writeText("mine")
        backup.choose(FakeCloud.TREE, isFolder = true)
        repeat(13) {
            store.saveText(1, "Version $it")
            assertEquals(BackupOutcome.SAVED, run())
        }
        val own = files().filter { it.name != "photo.jpg" && "2020" !in it.name }
        assertEquals(10, own.size)
        assertEquals(12, files().size)
        val texts = own.map { String(BackupFile.read(it.readBytes())!!.drafts.single().content) }.toSet()
        assertEquals((3..12).map { "Version $it" }.toSet(), texts)
    }

    @Test
    fun failuresAreReportedAndLeaveNoPieces() {
        backup.choose(FakeCloud.TREE, isFolder = true)
        assertEquals(BackupOutcome.SAVED, run())
        store.saveText(2, "Second")
        FakeCloud.offline = true
        assertEquals(BackupOutcome.FAILED, run())
        FakeCloud.offline = false
        FakeCloud.brokenWrites = true
        assertEquals(BackupOutcome.FAILED, run())
        assertEquals(1, files().size)
        assertTrue(backup.status().failed)
        assertFalse(backup.status().isOverdue)
        age("goodAt", 4)
        assertTrue(backup.status().isOverdue)
        age("triedAt", 0)
        FakeCloud.brokenWrites = false
        assertEquals(BackupOutcome.SAVED, run())
        assertFalse(backup.status().failed)
        assertFalse(backup.status().isOverdue)
    }

    @Test
    fun singleFileIsReplacedButNeverByNothing() {
        val file = cloud.resolve("Vanish Backup.zip").apply { writeText("x".repeat(100_000)) }
        backup.choose(FakeCloud.document(file.name), isFolder = false)
        assertEquals(BackupOutcome.SAVED, run())
        assertNotNull(BackupFile.read(file.readBytes()))
        assertTrue(file.length() < 5000)
        val before = file.readBytes().toList()
        store.deleteDraft(1)
        assertEquals(BackupOutcome.NOTHING_TO_DO, run(force = true))
        assertEquals(before, file.readBytes().toList())
    }

    @Test
    fun passwordProtectsNewBackups() {
        backup.choose(FakeCloud.TREE, isFolder = true)
        val (lock, key) = FolderLock.create(BackupFile.LOCK_ID, "geheim", iterations = 10)
        backup.setPassword(lock, key)
        assertEquals(BackupOutcome.SAVED, run())
        val bytes = files().single().readBytes()
        assertNull(BackupFile.read(bytes))
        val locked = BackupFile.readLocked(bytes)!!
        assertNull(locked.open("falsch"))
        assertNotNull(BackupFile.read(locked.open("geheim")!!))
        assertTrue(File(app.dataDir, "shared_prefs").listFiles().orEmpty().none { "geheim" in it.readText() })
        // Without the password the next backup is written even though the drafts are the same.
        backup.removePassword()
        assertEquals(BackupOutcome.SAVED, run())
        assertEquals(1, files().count { BackupFile.read(it.readBytes()) != null })
    }

    @Test
    fun dailyJobFollowsTheSwitch() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        assertTrue(jobs.allPendingJobs.isEmpty())
        backup.choose(FakeCloud.TREE, isFolder = true)
        val job = jobs.allPendingJobs.single()
        assertTrue(job.isPeriodic && job.isPersisted)
        assertEquals(1, app.contentResolver.persistedUriPermissions.size)
        backup.turnOff()
        assertTrue(jobs.allPendingJobs.isEmpty())
        assertEquals(0, app.contentResolver.persistedUriPermissions.size)
        assertEquals(BackupOutcome.NOTHING_TO_DO, run(force = true))
        assertFalse(backup.isDue())
    }
}
