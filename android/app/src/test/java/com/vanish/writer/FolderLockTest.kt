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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderLockTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dir: File
        get() = temp.root.resolve("drafts")

    /** A new instance knows no keys, like a restarted app. */
    private fun store() = DraftStore(dir, { "New" }, { emptySet() })

    private fun protect(store: DraftStore, folderId: Long, password: String = "geheim") {
        val (lock, key) = FolderLock.create(folderId, password, iterations = 10)
        store.protect(folderId, lock, key)
        store.load()
    }

    private fun unlock(store: DraftStore, folderId: Long, password: String): Boolean {
        val key = store.readLock(folderId).open(folderId, password) ?: return false
        store.unlock(folderId, key)
        return true
    }

    private fun DraftStore.texts() = load().drafts.associate { it.name to it.text }

    private fun assertNothingReadable(vararg secrets: String) {
        for (file in dir.listFiles().orEmpty()) {
            val content = String(file.readBytes(), Charsets.ISO_8859_1)
            for (secret in secrets) {
                assertFalse("$secret found in ${file.name}", secret in content)
            }
        }
    }

    /** One folder with "Secret plan" inside and "Public note" outside. */
    private fun filled(): Pair<DraftStore, Long> {
        val store = store()
        store.saveText(1, "Secret plan. Rob the cookie jar 😀")
        store.saveText(2, "Public note")
        store.load()
        val folder = store.createFolder("Leo").id
        store.moveDraft(1, folder)
        return store to folder
    }

    @Test
    fun passwordOpensOnlyItsOwnFolder() {
        val (lock, key) = FolderLock.create(7, "Pässwort", iterations = 10)
        val stored = FolderLock.fromJson(lock.toJson())
        assertArrayEquals(key, stored.open(7, "Pässwort"))
        assertArrayEquals("Same letters, other encoding", key, stored.open(7, "Pa\u0308sswort"))
        assertNull(stored.open(7, "pässwort"))
        assertNull(stored.open(7, ""))
        assertNull(stored.open(8, "Pässwort"))
    }

    @Test
    fun damagedDataIsRejected() {
        val key = Vault.randomBytes(32)
        val data = Vault.encrypt(key, "text".toByteArray(), byteArrayOf(1))
        assertNotNull(Vault.decrypt(key, data, byteArrayOf(1)))
        assertNull(Vault.decrypt(key, data, byteArrayOf(2)))
        data[data.size - 1] = (data.last() + 1).toByte()
        assertNull(Vault.decrypt(key, data, byteArrayOf(1)))
        assertNull(Vault.decrypt(key, ByteArray(3), byteArrayOf(1)))
    }

    @Test
    fun lockedDraftsAreEncryptedAndHidden() {
        val (store, folder) = filled()
        dir.resolve("1.txt").setLastModified(5_000_000)
        protect(store, folder)
        assertNothingReadable("cookie", "Secret", "geheim")
        assertEquals("Still open after setting the password", 2, store.load().drafts.size)
        store.lock(folder)
        assertEquals(mapOf("Public note" to "Public note"), store.texts())

        val restarted = store()
        assertEquals(Protection.LOCKED, restarted.load().folders.single().protection)
        assertEquals(1, restarted.load().drafts.size)
        assertFalse(unlock(restarted, folder, "falsch"))
        assertTrue(unlock(restarted, folder, "geheim"))
        val draft = restarted.load().drafts.single { it.id == 1L }
        assertEquals("Secret plan. Rob the cookie jar 😀", draft.text)
        assertEquals("Secret plan", draft.name)
        assertEquals(5_000_000, draft.modifiedAt)
        assertNothingReadable("cookie", "Secret")
    }

    @Test
    fun movingAndRenamingKeepsDraftsEncryptedOnlyInside() {
        val (store, folder) = filled()
        protect(store, folder)
        store.renameDraft(1, "Hidden title")
        store.moveDraft(2, folder)
        assertNothingReadable("Hidden", "Public", "cookie")
        store.lockAll()
        store.moveDraft(1, null)
        store.renameDraft(1, "Changed")
        assertNothingReadable("Changed")
        assertTrue(unlock(store, folder, "geheim"))
        store.moveDraft(1, null)
        store.lockAll()
        assertEquals(mapOf("Hidden title" to "Secret plan. Rob the cookie jar 😀"), store.texts())
        // Moving into a locked folder is refused and changes nothing.
        store.moveDraft(1, folder)
        assertEquals(1, store.load().drafts.size)
    }

    @Test
    fun movesBetweenTwoProtectedFolders() {
        val (store, folder) = filled()
        val other = store.createFolder("Other").id
        protect(store, folder)
        protect(store, other, "anders")
        store.moveDraft(1, other)
        val restarted = store()
        assertTrue(unlock(restarted, folder, "geheim"))
        assertEquals(setOf("Public note"), restarted.texts().keys)
        assertTrue(unlock(restarted, other, "anders"))
        assertEquals(setOf("Public note", "Secret plan"), restarted.texts().keys)
    }

    @Test
    fun removingPasswordOrFolderRestoresDrafts() {
        val (store, folder) = filled()
        protect(store, folder)
        store.unprotect(folder)
        assertEquals(Protection.NONE, store().load().folders.single().protection)
        assertEquals(setOf("Public note", "Secret plan"), store().texts().keys)
        protect(store, folder)
        store.deleteFolder(folder)
        assertEquals(setOf("Public note", "Secret plan"), store().texts().keys)
        assertTrue(dir.listFiles().orEmpty().none { it.extension == "enc" || it.extension == "key" })
    }

    @Test
    fun deletingLockedFolderDeletesOnlyItsDrafts() {
        val (store, folder) = filled()
        protect(store, folder)
        store.lockAll()
        store.deleteFolder(folder)
        assertEquals(setOf("Public note"), store().texts().keys)
        assertTrue(store().load().folders.isEmpty())
        assertTrue(dir.listFiles().orEmpty().none { it.extension == "enc" || it.extension == "key" })
    }

    @Test
    fun interruptedChangesNeverLoseText() {
        val (store, folder) = filled()
        val plain = dir.listFiles()!!.associate { it.name to it.readBytes() }
        protect(store, folder)
        val secret = dir.listFiles()!!.associate { it.name to it.readBytes() }
        val steps = listOf(
            // Locking stopped before the index was written: the readable file counts.
            Triple(secret + plain, false, "before index"),
            // Locking stopped before the readable file was deleted: the encrypted file counts.
            Triple(plain + secret, true, "after index"),
        )
        for ((files, isProtected, step) in steps) {
            dir.listFiles()!!.forEach { it.delete() }
            files.forEach { (name, bytes) -> dir.resolve(name).writeBytes(bytes) }
            val restarted = store()
            assertEquals(step, isProtected, restarted.load().folders.single().protection == Protection.LOCKED)
            assertEquals(step, !isProtected, dir.resolve("1.txt").exists())
            assertEquals(step, isProtected, dir.resolve("1.enc").exists())
            if (isProtected) {
                assertTrue(unlock(restarted, folder, "geheim"))
            }
            assertEquals(step, "Secret plan. Rob the cookie jar 😀", restarted.texts()["Secret plan"])
        }
    }

    @Test
    fun lostIndexStillOpensWithPassword() {
        val (store, folder) = filled()
        protect(store, folder)
        dir.resolve("library.json").writeText("{broken")
        val restarted = store()
        assertEquals(Protection.LOCKED, restarted.load().folders.single().protection)
        assertTrue(unlock(restarted, folder, "geheim"))
        assertEquals("Secret plan. Rob the cookie jar 😀", restarted.texts()["Secret plan"])
    }

    @Test
    fun interruptedMoveBetweenProtectedFoldersIsFinished() {
        val (store, folder) = filled()
        val other = store.createFolder("Other").id
        protect(store, folder)
        protect(store, other, "anders")
        val oldIndex = dir.resolve("library.json").readBytes()
        store.moveDraft(1, other)
        dir.resolve("library.json").writeBytes(oldIndex)
        val restarted = store()
        restarted.load()
        assertTrue(unlock(restarted, other, "anders"))
        assertEquals("Secret plan. Rob the cookie jar 😀", restarted.texts()["Secret plan"])
        assertEquals(other, restarted.load().drafts.single { it.id == 1L }.folderId)
    }
}
