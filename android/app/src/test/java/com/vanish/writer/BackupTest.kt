package com.vanish.writer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun store(phone: String) = DraftStore(temp.root.resolve(phone), { "New" }, { emptySet() })

    private fun unlock(store: DraftStore, folderId: Long, password: String) {
        store.unlock(folderId, checkNotNull(store.readLock(folderId).open(folderId, password)))
    }

    private fun protect(store: DraftStore, folderId: Long, password: String) {
        val (lock, key) = FolderLock.create(folderId, password, iterations = 10)
        store.protect(folderId, lock, key)
        store.lock(folderId)
    }

    private fun import(store: DraftStore, zip: ByteArray): ImportResult {
        val plan = store.planImport(checkNotNull(BackupFile.read(zip)))
        store.prepare(plan)
        store.finish(plan)
        return plan.result
    }

    private fun unzip(zip: ByteArray): Map<String, ByteArray> {
        val input = ZipInputStream(ByteArrayInputStream(zip))
        return generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            files.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
            }
        }
        return bytes.toByteArray()
    }

    private var open = 0L
    private var secret = 0L

    /** A draft at the top, one in the folder "Open", one in the locked folder "Secret". */
    private fun filled(phone: String = "old"): DraftStore {
        val store = store(phone)
        store.saveText(1, "Top draft here")
        store.saveText(2, "Größe 😀\r\nline two")
        store.saveText(3, "Hidden diary entry")
        store.renameDraft(2, "a/b")
        store.load()
        open = store.createFolder("Open").id
        secret = store.createFolder("Secret").id
        store.moveDraft(2, open)
        store.moveDraft(3, secret)
        listOf(1L, 2L, 3L).forEach { temp.root.resolve("$phone/$it.txt").setLastModified(it * 1_000_000) }
        protect(store, secret, "geheim")
        return store
    }

    @Test
    fun newPhoneGetsEverythingBack() {
        val old = filled()
        val zip = BackupFile.write(old.backup())
        File("build/backup-sample.zip").writeBytes(zip)
        val names = unzip(zip).keys
        assertTrue(names.containsAll(listOf("Top draft here.txt", "Open/a_b.txt", "Secret/3.enc")))
        assertFalse(unzip(zip).values.any { "Hidden" in String(it, Charsets.ISO_8859_1) })

        val new = store("new")
        assertEquals(ImportResult(added = 3, known = 0, blocked = 0), import(new, zip))
        assertEquals(old.load(), new.load())
        unlock(old, secret, "geheim")
        unlock(new, secret, "geheim")
        assertEquals(old.load(), new.load())
        assertEquals("Hidden diary entry", new.load().drafts.single { it.id == 3L }.text)
        assertEquals(listOf(1_000_000L, 2_000_000L, 3_000_000L), new.load().drafts.map { it.modifiedAt })
        // Nothing changes the second time.
        assertEquals(ImportResult(added = 0, known = 3, blocked = 0), import(new, zip))
        assertEquals(old.load(), new.load())
    }

    @Test
    fun currentDraftsAndNamesWin() {
        val store = filled()
        val zip = BackupFile.write(store.backup())
        store.renameDraft(1, "Renamed")
        store.renameFolder(open, "Other")
        store.deleteDraft(2)
        store.deleteDraft(3)
        store.saveText(4, "Newer")
        assertEquals(ImportResult(added = 2, known = 1, blocked = 0), import(store, zip))
        unlock(store, secret, "geheim")
        val library = store.load()
        assertEquals(listOf("Other", "Secret"), library.folders.map { it.name })
        assertEquals(listOf("Renamed", "a/b", "Hidden diary entry", "Newer"), library.drafts.map { it.name })
        assertEquals(listOf(null, open, secret, null), library.drafts.map { it.folderId })
    }

    @Test
    fun changedPasswordsNeverMixDrafts() {
        val store = filled()
        val zip = BackupFile.write(store.backup())
        // The locked folder gets a new password, and the open one gets its first.
        unlock(store, secret, "geheim")
        store.unprotect(secret)
        store.deleteDraft(3)
        protect(store, secret, "anders")
        store.deleteDraft(2)
        protect(store, open, "neu")
        assertEquals(ImportResult(added = 1, known = 1, blocked = 1), import(store, zip))
        assertNull(store.load().drafts.single { it.id == 2L }.folderId)
        unlock(store, secret, "anders")
        assertTrue(store.load().drafts.none { it.id == 3L })

        // Once that folder is gone, its old version can come back.
        store.lock(secret)
        store.deleteFolder(secret)
        assertEquals(1, import(store, zip).added)
        unlock(store, secret, "geheim")
        assertEquals("Hidden diary entry", store.load().drafts.single { it.id == 3L }.text)
    }

    @Test
    fun onlyUnchangedExportsAreAccepted() {
        val zip = BackupFile.write(filled().backup())
        val files = unzip(zip)
        assertNotNull("Unpacked and packed again", BackupFile.read(zip(files + ("extra.txt" to byteArrayOf(1)))))

        fun changed(name: String, change: (String) -> String) =
            zip(files + (name to change(String(files.getValue(name))).toByteArray()))
        assertNull(BackupFile.read(changed("Top draft here.txt") { "$it!" }))
        assertNull(BackupFile.read(changed("vanish.json") { it.replace("Open", "Oben") }))
        assertNull(BackupFile.read(changed("vanish.seal") { it.reversed() }))
        assertNull(BackupFile.read(zip(files - "vanish.seal")))
        assertNull(BackupFile.read(zip(files - "Open/a_b.txt")))
        assertNull(BackupFile.read(zip(mapOf("note.txt" to "Homemade".toByteArray()))))
        assertNull(BackupFile.read("Just text".toByteArray()))
        assertNull(BackupFile.read(ByteArray(0)))
        assertNull(BackupFile.read(zip.copyOf(zip.size / 2)))
    }

    @Test
    fun interruptedImportCanBeRepeated() {
        val zip = BackupFile.write(filled().backup())
        val new = store("new")
        import(new, zip)
        val dir = temp.root.resolve("new")
        // As if the app had died after the folders and before the last files.
        dir.resolve("2.txt").delete()
        dir.resolve("3.enc").delete()
        assertEquals(listOf(1L), new.load().drafts.map { it.id })
        assertEquals(ImportResult(added = 2, known = 1, blocked = 0), import(store("new"), zip))
        assertEquals(store("old").load(), store("new").load())
    }

    @Test
    fun backupChangesNothing() {
        val store = filled()
        val before = temp.root.resolve("old").listFiles()!!.associate { it.name to it.readBytes().toList() }
        store.backup()
        val after = temp.root.resolve("old").listFiles()!!.associate { it.name to it.readBytes().toList() }
        assertEquals(before, after)
        assertArrayEquals("Top draft here".toByteArray(), store.backup().drafts.first().content)
    }
}
