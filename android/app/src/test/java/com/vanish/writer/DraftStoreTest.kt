package com.vanish.writer

import org.junit.Assert.assertEquals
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
class DraftStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dir: File
        get() = temp.root.resolve("drafts")

    private fun store() = DraftStore(dir, { "New draft" }, { setOf("Dec 21", "21. Dez.") })

    /** Modified times come from the clock, so they are left out of comparisons. */
    private fun drafts() = store().load().drafts.map { it.copy(modifiedAt = it.id) }

    private fun names() = store().load().drafts.map { it.name }

    @Test
    fun loadsDraftsFromOlderVersionsWithUniqueNames() {
        dir.mkdirs()
        dir.resolve("1.txt").writeText("first")
        dir.resolve("2.txt").writeText("first")
        val drafts = store().load().drafts
        assertEquals(listOf("first", "first"), drafts.map { it.text })
        assertEquals(listOf("first", "first (2)"), drafts.map { it.name })
        assertEquals(listOf("first", "first (2)"), names())
    }

    @Test
    fun savingTextKeepsNameAndFolder() {
        store().saveText(1, "old")
        store().load()
        val folder = store().createFolder("Leo")
        store().renameDraft(1, "Chapter \"one\"")
        store().moveDraft(1, folder.id)
        store().saveText(1, "new")
        assertEquals(listOf(Draft(1, "new", "Chapter \"one\"", folder.id)), drafts())
    }

    @Test
    fun deletingFolderKeepsItsDrafts() {
        store().saveText(1, "text")
        val a = store().createFolder("A")
        val b = store().createFolder("B")
        assertTrue(a.id != b.id)
        store().moveDraft(1, a.id)
        store().renameFolder(b.id, "C")
        store().deleteFolder(a.id)
        val library = store().load()
        assertEquals(listOf("C"), library.folders.map { it.name })
        assertEquals(listOf(Draft(1, "text", "text")), drafts())
        store().deleteDraft(1)
        assertEquals(emptyList<Draft>(), store().load().drafts)
    }

    @Test
    fun damagedIndexNeverLosesText() {
        store().saveText(1, "text")
        dir.resolve("library.json").writeText("{broken")
        assertEquals("text", store().load().drafts.single().text)
    }

    @Test
    fun savingUnchangedTextKeepsModifiedTime() {
        store().saveText(1, "text")
        dir.resolve("1.txt").setLastModified(1_000_000)
        store().saveText(1, "text")
        assertEquals(1_000_000, store().load().drafts.single().modifiedAt)
        store().saveText(1, "changed")
        assertTrue(store().load().drafts.single().modifiedAt > 1_000_000)
    }

    @Test
    fun replacesOldDateNamesButKeepsChosenOnes() {
        for ((id, text) in listOf(1 to "Heute war ich mit Leo", 2 to "Noch ein Text", 3 to "Mein Text", 4 to "...")) {
            store().saveText(id.toLong(), text)
        }
        dir.resolve("library.json").writeText(
            """{"folders":[{"id":9,"name":"F"}],"drafts":[{"id":1,"name":"21. Dez.","folder":9},""" +
                """{"id":2,"name":"Dec 21 (2)"},{"id":3,"name":"Kapitel 1"},{"id":4,"name":"Dec 21"}]}""",
        )
        assertEquals(listOf("Heute war ich mit", "Noch ein Text", "Kapitel 1", "New draft"), names())
        assertEquals(9L, store().load().drafts.first().folderId)
        // Only names from old versions are replaced. Choosing a date now is respected.
        store().renameDraft(3, "Dec 21")
        assertEquals("Dec 21", names()[2])
    }

    @Test
    fun automaticNameFollowsTextUntilRenamed() {
        store().saveText(1, "one two t")
        assertEquals(listOf("one two t"), names())
        store().saveText(1, "one two three")
        assertEquals(listOf("one two three"), names())
        store().renameDraft(1, "Mine")
        store().saveText(1, "something else")
        assertEquals(listOf("Mine"), names())
    }
}
