package com.vanish.writer

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** [savedAt] is 0 before the first backup. [isOverdue] asks for a warning outside the settings. */
data class BackupStatus(
    val isOn: Boolean = false,
    val placeName: String = "",
    val savedAt: Long = 0,
    val failed: Boolean = false,
    val isOverdue: Boolean = false,
    val hasPassword: Boolean = false,
)

enum class BackupOutcome { SAVED, FAILED, NOTHING_TO_DO }

/**
 * Writes backups to a place the user chose in Android's file screen. Cloud apps offer their
 * storage there and do the uploading, so Vanish itself needs no internet access.
 */
class AutoBackup(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    private val place: Uri?
        get() = prefs.getString(KEY_PLACE, null)?.let(Uri::parse)

    fun status(): BackupStatus {
        val failed = prefs.getBoolean(KEY_FAILED, false)
        return BackupStatus(
            isOn = place != null,
            placeName = prefs.getString(KEY_NAME, null).orEmpty(),
            savedAt = prefs.getLong(KEY_SAVED_AT, 0),
            failed = failed,
            isOverdue = place != null && failed && age(KEY_GOOD_AT) > OVERDUE_MS,
            hasPassword = prefs.contains(KEY_LOCK),
        )
    }

    /** Returns false if the app behind [uri] does not allow access later on. */
    fun choose(uri: Uri, isFolder: Boolean): Boolean {
        try {
            resolver.takePersistableUriPermission(uri, ACCESS)
        } catch (_: SecurityException) {
            return false
        }
        if (uri != place) {
            releasePlace()
        }
        prefs.edit()
            .putString(KEY_PLACE, uri.toString())
            .putBoolean(KEY_IS_FOLDER, isFolder)
            .putString(KEY_NAME, displayName(uri, isFolder))
            .putLong(KEY_GOOD_AT, System.currentTimeMillis())
            .remove(KEY_SAVED_AT).remove(KEY_FAILED).remove(KEY_FINGERPRINT).remove(KEY_CREATED)
            .apply()
        schedule()
        return true
    }

    /** Leaves the existing backups alone, and keeps the password in case it is turned on again. */
    fun turnOff() {
        releasePlace()
        prefs.edit()
            .remove(KEY_PLACE).remove(KEY_IS_FOLDER).remove(KEY_NAME).remove(KEY_GOOD_AT).remove(KEY_TRIED_AT)
            .remove(KEY_SAVED_AT).remove(KEY_FAILED).remove(KEY_FINGERPRINT).remove(KEY_CREATED)
            .apply()
        jobs().cancel(JOB_ID)
    }

    /**
     * Keeps the key, but never the password. The app's own storage already holds the readable
     * drafts, so the key gives nothing away there.
     */
    fun setPassword(lock: FolderLock, key: ByteArray) {
        prefs.edit()
            .putString(KEY_LOCK, lock.toJson())
            .putString(KEY_KEY, Base64.getEncoder().encodeToString(key))
            .remove(KEY_FINGERPRINT)
            .apply()
    }

    fun removePassword() {
        prefs.edit().remove(KEY_LOCK).remove(KEY_KEY).remove(KEY_FINGERPRINT).apply()
    }

    /** True if Android has not run the daily job for a while, or if the last try failed. */
    fun isDue(): Boolean {
        val wait = if (prefs.getBoolean(KEY_FAILED, false)) RETRY_MS else DAY_MS
        return place != null && age(KEY_TRIED_AT) > wait
    }

    /** Skips the work if nothing changed since the last backup, unless [force] is set. */
    suspend fun run(store: DraftStore, force: Boolean): BackupOutcome = running.withLock {
        val target = place ?: return BackupOutcome.NOTHING_TO_DO
        try {
            // The store is only used on the main thread.
            val backup = withContext(Dispatchers.Main) { store.backup() }
            val fingerprint = withContext(Dispatchers.Default) { BackupFile.fingerprint(backup) }
            // An empty app must never replace a good backup, for example after reinstalling.
            val isEmpty = backup.drafts.isEmpty() && backup.folders.isEmpty()
            if (isEmpty || (!force && fingerprint == prefs.getString(KEY_FINGERPRINT, null))) {
                finished(target) { remove(KEY_FAILED) }
                return BackupOutcome.NOTHING_TO_DO
            }
            withContext(Dispatchers.IO) { save(target, pack(backup)) }
            finished(target) {
                remove(KEY_FAILED)
                putLong(KEY_SAVED_AT, System.currentTimeMillis())
                putString(KEY_FINGERPRINT, fingerprint)
            }
            BackupOutcome.SAVED
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Storage providers are other apps and can fail in any way.
            finished(target) { putBoolean(KEY_FAILED, true) }
            BackupOutcome.FAILED
        }
    }

    /** Ignores the result if another place was chosen meanwhile. */
    private fun finished(target: Uri, change: SharedPreferences.Editor.() -> Unit) {
        if (target != place) {
            return
        }
        val now = System.currentTimeMillis()
        val editor = prefs.edit().putLong(KEY_TRIED_AT, now)
        editor.change()
        editor.apply()
        if (!prefs.getBoolean(KEY_FAILED, false)) {
            prefs.edit().putLong(KEY_GOOD_AT, now).apply()
        }
    }

    private fun pack(backup: Backup): ByteArray {
        val zip = BackupFile.write(backup)
        val lock = prefs.getString(KEY_LOCK, null) ?: return zip
        val key = Base64.getDecoder().decode(checkNotNull(prefs.getString(KEY_KEY, null)))
        return BackupFile.lock(zip, lock, key)
    }

    private fun save(target: Uri, content: ByteArray) {
        if (!prefs.getBoolean(KEY_IS_FOLDER, false)) {
            write(target, content)
            return
        }
        val folder = DocumentsContract.buildDocumentUriUsingTree(target, DocumentsContract.getTreeDocumentId(target))
        val time = SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(Date())
        val file = DocumentsContract.createDocument(resolver, folder, "application/zip", "Vanish $time.zip")
            ?: throw IOException("Could not create a file")
        try {
            write(file, content)
        } catch (e: Exception) {
            delete(file)
            throw e
        }
        // Only files from this list are ever deleted, so nothing else in the folder is at risk.
        val created = created() + file
        created.dropLast(KEEP).forEach(::delete)
        prefs.edit().putString(KEY_CREATED, JSONArray(created.takeLast(KEEP).map { it.toString() }).toString()).apply()
    }

    private fun created(): List<Uri> {
        val list = JSONArray(prefs.getString(KEY_CREATED, null) ?: "[]")
        return List(list.length()) { Uri.parse(list.getString(it)) }
    }

    private fun write(file: Uri, content: ByteArray) {
        val stream = resolver.openOutputStream(file, "wt") ?: throw IOException("No access")
        stream.use { it.write(content) }
    }

    private fun delete(file: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, file)
        } catch (_: Exception) {
            // The user may have deleted it already.
        }
    }

    private fun displayName(uri: Uri, isFolder: Boolean): String {
        try {
            val document = if (isFolder) {
                DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            } else {
                uri
            }
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            resolver.query(document, columns, null, null)?.use {
                if (it.moveToFirst()) {
                    return it.getString(0) ?: uri.authority.orEmpty()
                }
            }
        } catch (_: Exception) {
            // The name is only for show.
        }
        return uri.authority.orEmpty()
    }

    private fun releasePlace() {
        try {
            place?.let { resolver.releasePersistableUriPermission(it, ACCESS) }
        } catch (_: SecurityException) {
            // Access was already gone.
        }
    }

    private fun schedule() {
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, BackupJobService::class.java))
            .setPeriodic(DAY_MS)
            .setPersisted(true)
            .build()
        jobs().schedule(job)
    }

    private fun jobs(): JobScheduler = context.getSystemService(JobScheduler::class.java)

    /** Also correct after the clock was set back. */
    private fun age(key: String): Long = abs(System.currentTimeMillis() - prefs.getLong(key, 0))

    private companion object {
        /** The daily job and the open app must not write at the same time. */
        val running = Mutex()

        const val KEEP = 10
        const val JOB_ID = 1
        const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val DAY_MS = TimeUnit.DAYS.toMillis(1)
        val RETRY_MS = TimeUnit.HOURS.toMillis(1)
        val OVERDUE_MS = TimeUnit.DAYS.toMillis(3)

        const val KEY_PLACE = "place"
        const val KEY_IS_FOLDER = "isFolder"
        const val KEY_NAME = "name"
        const val KEY_SAVED_AT = "savedAt"
        const val KEY_TRIED_AT = "triedAt"

        /** The last time that everything was known to be saved, even if nothing was written. */
        const val KEY_GOOD_AT = "goodAt"
        const val KEY_FAILED = "failed"
        const val KEY_FINGERPRINT = "fingerprint"
        const val KEY_CREATED = "created"
        const val KEY_LOCK = "lock"
        const val KEY_KEY = "key"
    }
}

/** Android starts this about once a day, even while the app is closed. */
class BackupJobService : JobService() {
    private var scope = MainScope()

    override fun onStartJob(params: JobParameters): Boolean {
        scope = MainScope()
        scope.launch {
            AutoBackup(applicationContext).run(openStore(applicationContext), force = false)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.cancel()
        return true
    }
}
