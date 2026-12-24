package com.vanish.writer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.io.inputstream.ZipInputStream as LockedZipInputStream

class LibraryTest {
    private val library = Library(
        drafts = listOf(Draft(3, "", "Dec 9"), Draft(1, "", "Dec 14"), Draft(2, "", "apple"), Draft(4, "", "in", 7)),
    )

    private fun names(order: SortOrder) = library.draftsIn(null, order).map { it.name }

    @Test
    fun sortsByNameAndAge() {
        assertEquals(listOf("apple", "Dec 9", "Dec 14"), names(SortOrder.NAME_ASC))
        assertEquals(listOf("Dec 14", "Dec 9", "apple"), names(SortOrder.NAME_DESC))
        assertEquals(listOf("Dec 9", "apple", "Dec 14"), names(SortOrder.NEWEST))
        assertEquals(listOf("Dec 14", "apple", "Dec 9"), names(SortOrder.OLDEST))
        assertEquals(1, library.draftsIn(7, SortOrder.NEWEST).size)
    }

    @Test
    fun comparesOddNames() {
        assertEquals(0, compareNatural("", ""))
        assertTrue(compareNatural("", "a") < 0)
        assertTrue(compareNatural("v99999999999999999999", "v100000000000000000000") < 0)
    }

    @Test
    fun sortsByCreatedTime() {
        // Later changes do not matter.
        val library = Library(
            folders = listOf(Folder(5, "later"), Folder(1, "earlier")),
            drafts = listOf(Draft(1, "", "a", modifiedAt = 90), Draft(2, "", "b"), Draft(3, "", "c", 1, 50)),
        )
        assertEquals(listOf("b", "a"), library.draftsIn(null, SortOrder.NEWEST).map { it.name })
        assertEquals(listOf("a", "b"), library.draftsIn(null, SortOrder.OLDEST).map { it.name })
        assertEquals(listOf("later", "earlier"), library.sortedFolders(SortOrder.NEWEST).map { it.name })
    }

    @Test
    fun titlesUseTheFirstWords() {
        assertEquals("Heute war ich mit", draftTitle("\n  Heute war ich mit Leo unterwegs"))
        assertEquals("Hallo", draftTitle("Hallo. Mein Name ist"))
        assertEquals("Hallo, mein Name ist", draftTitle("„Hallo, mein Name ist Leo“"))
        assertEquals("Version 1.5 ist da", draftTitle("Version 1.5 ist da!"))
        assertEquals("今天很好", draftTitle("今天很好。我去了公园"))
        assertEquals("मैंने", draftTitle("मैंने।"))
        assertEquals("a".repeat(30), draftTitle("a".repeat(80)))
        assertEquals("a".repeat(29), draftTitle("a".repeat(29) + "😀😀"))
        assertEquals("", draftTitle(" ... \n"))
    }

    @Test
    fun exportUsesSafeUniqueNames() {
        assertEquals("a_b_ c_", safeFileName("a/b: c?"))
        assertEquals("Größe 😀", safeFileName(" Größe 😀. "))
        assertEquals("_", safeFileName("..."))
        val drafts = listOf(Draft(1, "eins", "Hallo"), Draft(2, "zwei", "hallo"), Draft(3, "drei", "Hallo (2)"))
        val zip = ZipInputStream(ByteArrayInputStream(exportFolder(Folder(1, "F"), drafts).content))
        val files = generateSequence { zip.nextEntry }.map { it.name to String(zip.readBytes()) }.toList()
        assertEquals(listOf("Hallo.txt" to "eins", "hallo (2).txt" to "zwei", "Hallo (2) (2).txt" to "drei"), files)
    }

    @Test
    fun lockedExportNeedsThePasswordAndHidesNames() {
        val drafts = listOf(Draft(1, "Größe 😀", "Geheim"), Draft(2, "zwei", "Plan"))
        // The accent is typed as two characters here and as one below.
        val export = exportLockedFolder(Folder(1, "F"), drafts, "pa\u0308ss word")
        File("build/locked-sample.zip").writeBytes(export.content)
        assertEquals("F.zip", export.fileName)
        val raw = String(export.content, Charsets.ISO_8859_1)
        assertFalse(raw.contains("Geheim") || raw.contains("Plan"))

        val inner = LockedZipInputStream(ByteArrayInputStream(export.content), "p\u00e4ss word".toCharArray()).run {
            assertEquals("drafts.zip", nextEntry.fileName)
            readBytes()
        }
        val zip = ZipInputStream(ByteArrayInputStream(inner))
        val files = generateSequence { zip.nextEntry }.map { it.name to String(zip.readBytes()) }.toList()
        assertEquals(listOf("Geheim.txt" to "Größe 😀", "Plan.txt" to "zwei"), files)
        assertThrows(ZipException::class.java) {
            LockedZipInputStream(ByteArrayInputStream(export.content), "wrong".toCharArray()).nextEntry
        }
    }
}
