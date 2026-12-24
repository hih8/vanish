package com.vanish.writer

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream as LockedZipOutputStream

/** A finished file, waiting for the user to choose where to save it. */
class Export(val fileName: String, val isZip: Boolean, val content: ByteArray)

fun exportDraft(draft: Draft) = Export(safeFileName(draft.name) + ".txt", false, draft.text.toByteArray())

fun exportFolder(folder: Folder, drafts: List<Draft>): Export {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        val names = UniqueNames()
        for (draft in drafts) {
            val name = names.next(safeFileName(draft.name))
            zip.putNextEntry(ZipEntry("$name.txt").apply { time = draft.modifiedAt })
            zip.write(draft.text.toByteArray())
            zip.closeEntry()
        }
    }
    return Export(safeFileName(folder.name) + ".zip", true, bytes.toByteArray())
}

/**
 * A ZIP that needs the password. File names in an encrypted ZIP stay readable, so the drafts
 * are in a second ZIP inside, which hides their names too.
 */
fun exportLockedFolder(folder: Folder, drafts: List<Draft>, password: String): Export {
    val inner = exportFolder(folder, drafts)
    val settings = ZipParameters().apply {
        fileNameInZip = "drafts.zip"
        isEncryptFiles = true
        encryptionMethod = EncryptionMethod.AES
        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
    }
    // The same spelling of accents that FolderLock uses, whatever keyboard typed them.
    val normalized = Normalizer.normalize(password, Normalizer.Form.NFC)
    val bytes = ByteArrayOutputStream()
    LockedZipOutputStream(bytes, normalized.toCharArray()).use { zip ->
        zip.putNextEntry(settings)
        zip.write(inner.content)
        zip.closeEntry()
    }
    return Export(inner.fileName, true, bytes.toByteArray())
}

fun exportEverything(backup: Backup): Export {
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
    return Export("Vanish $date.zip", true, BackupFile.write(backup))
}

/** Numbers names that were already used. */
class UniqueNames {
    private val used = mutableSetOf<String>()

    // Windows and many phones treat "A.txt" and "a.txt" as the same file.
    fun next(base: String): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }.first { used.add(it.lowercase()) }
}

/** Replaces what Android or Windows do not allow in file names. */
fun safeFileName(name: String): String {
    val safe = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim { it.isWhitespace() || it == '.' }
    return safe.ifEmpty { "_" }
}

/**
 * Returns a function that asks where to save an export and then writes it. The system's save
 * dialog counts as leaving the app, which locks folders, so the content is kept ready before.
 */
@Composable
fun rememberExporter(vm: WriterViewModel): (Export) -> Unit {
    val context = LocalContext.current
    val onResult: (Uri?) -> Unit = { uri ->
        val export = vm.pendingExport
        vm.pendingExport = null
        if (uri != null) {
            val saved = export != null && write(context, uri, export.content)
            if (!saved) {
                deleteEmptyFile(context, uri)
            }
            showToast(context, if (saved) R.string.export_done else R.string.export_failed)
        }
    }
    val textLauncher = rememberLauncherForActivityResult(CreateDocument("text/plain"), onResult)
    val zipLauncher = rememberLauncherForActivityResult(CreateDocument("application/zip"), onResult)
    return { export ->
        vm.pendingExport = export
        try {
            (if (export.isZip) zipLauncher else textLauncher).launch(export.fileName)
        } catch (_: ActivityNotFoundException) {
            vm.pendingExport = null
            showToast(context, R.string.export_failed)
        }
    }
}

private fun write(context: Context, uri: Uri, content: ByteArray): Boolean = try {
    val stream = context.contentResolver.openOutputStream(uri, "wt")
    stream?.use { it.write(content) }
    stream != null
} catch (_: Exception) {
    // Storage providers are other apps and can fail in any way.
    false
}

private fun deleteEmptyFile(context: Context, uri: Uri) {
    try {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    } catch (_: Exception) {
        // Nothing more can be done, and the user is told that the export failed.
    }
}

fun showToast(context: Context, message: Int) {
    Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
}
