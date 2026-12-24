package com.vanish.writer

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/** Stands in for a cloud app that offers its storage in Android's file screen. */
class FakeCloud : DocumentsProvider() {
    override fun onCreate() = true

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(arrayOf("root_id"))

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor {
        val cursor = MatrixCursor(projection ?: arrayOf(Document.COLUMN_DISPLAY_NAME))
        cursor.newRow().add(Document.COLUMN_DISPLAY_NAME, if (documentId == "root") "Backups" else documentId)
        return cursor
    }

    override fun queryChildDocuments(parentId: String, projection: Array<String>?, sortOrder: String?): Cursor =
        MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID))

    override fun isChildDocument(parentDocumentId: String, documentId: String) = true

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (offline) {
            throw FileNotFoundException("Offline")
        }
        // Like real providers, never reuse a name.
        val name = UniqueNames().let { names ->
            dir.listFiles()!!.forEach { names.next(it.name) }
            names.next(displayName)
        }
        File(dir, name).createNewFile()
        return name
    }

    override fun deleteDocument(documentId: String) {
        File(dir, documentId).delete()
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (offline || brokenWrites) {
            throw FileNotFoundException("Offline")
        }
        return ParcelFileDescriptor.open(File(dir, documentId), ParcelFileDescriptor.parseMode(mode))
    }

    companion object {
        private const val AUTHORITY = "test.cloud"
        lateinit var dir: File
        var offline = false
        var brokenWrites = false
        val TREE: Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")

        fun document(name: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, name)

        fun install(): File {
            dir = Files.createTempDirectory("cloud").toFile()
            dir.deleteOnExit()
            offline = false
            brokenWrites = false
            val info = ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
            }
            Robolectric.buildContentProvider(FakeCloud::class.java).create(info)
            return dir
        }
    }
}
