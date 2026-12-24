package com.vanish.writer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** [lock] is the [FolderLock] as JSON, or null for a folder without a password. */
class BackupFolder(val id: Long, val name: String, val lock: String?)

/**
 * [content] is the draft's file as it is on disk. Without a [name] the file is encrypted,
 * with the name inside it.
 */
class BackupDraft(
    val id: Long,
    val folderId: Long?,
    val name: String?,
    val auto: Boolean?,
    val modifiedAt: Long,
    val content: ByteArray,
) {
    val isEncrypted: Boolean
        get() = name == null
}

class Backup(val folders: List<BackupFolder>, val drafts: List<BackupDraft>)

/** A backup that needs a password before it can be read. */
class LockedBackup(private val lock: FolderLock, private val encrypted: ByteArray) {
    /** Slow on purpose, so call it off the main thread. Returns null for a wrong password. */
    fun open(password: String): ByteArray? {
        val key = lock.open(BackupFile.LOCK_ID, password) ?: return null
        return Vault.decrypt(key, encrypted, BackupFile.LOCK_CONTEXT)
    }
}

/** What happened to the drafts of a backup. [blocked] ones belong to a folder whose password differs. */
data class ImportResult(val added: Int, val known: Int, val blocked: Int)

/**
 * A backup as a ZIP that people can browse: drafts are text files in folders, next to a list
 * of them. The list holds a checksum of every file, and a seal covers the list, so a change
 * anywhere is noticed.
 */
object BackupFile {
    private const val VERSION = 1
    private const val LIST = "vanish.json"
    private const val SEAL = "vanish.seal"
    private const val LOCK = "vanish.lock"
    private const val ENCRYPTED = "vanish.enc"

    /** Folder ids are creation times, so this can never be one of them. */
    const val LOCK_ID = 0L
    val LOCK_CONTEXT = "vanish backup".toByteArray()

    /** Far more than anyone types, but little enough to fit into memory. */
    const val MAX_BYTES = 64 * 1024 * 1024

    /**
     * Shows that a backup comes from this app. It has to be the same on every phone, or a
     * backup would be useless on a new one. Whoever takes the app apart can find it, so it
     * stops edited and homemade files, but not a determined forger. Never change it.
     */
    private const val SEAL_KEY = "3f0418fd99b40d0fec4851915872f70aea08e81d731ecbc35c40faf3d970c3d9"

    /** Two backups with the same content have the same fingerprint. */
    fun fingerprint(backup: Backup): String = checksum(describe(backup).first)

    fun write(backup: Backup): ByteArray {
        val (list, files) = describe(backup)
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((path, draft) in files) {
                zip.putNextEntry(ZipEntry(path).apply { time = draft.modifiedAt })
                zip.write(draft.content)
            }
            zip.putNextEntry(ZipEntry(LIST))
            zip.write(list)
            zip.putNextEntry(ZipEntry(SEAL))
            zip.write(seal(list).toByteArray())
        }
        return bytes.toByteArray()
    }

    /** Encrypts a finished backup. The result is a ZIP too, but reveals nothing except its size. */
    fun lock(zip: ByteArray, lock: String, key: ByteArray): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry(LOCK))
            it.write(lock.toByteArray())
            it.putNextEntry(ZipEntry(ENCRYPTED))
            it.write(Vault.encrypt(key, zip, LOCK_CONTEXT))
        }
        return bytes.toByteArray()
    }

    /** Null if this is not a backup with a password. */
    fun readLocked(bytes: ByteArray): LockedBackup? = orNull {
        val files = unzip(bytes)
        val lock = files[LOCK]
        val encrypted = files[ENCRYPTED]
        if (lock == null || encrypted == null) null else LockedBackup(FolderLock.fromJson(String(lock)), encrypted)
    }

    /** The list as JSON, and the path of every draft in the ZIP. */
    private fun describe(backup: Backup): Pair<ByteArray, Map<String, BackupDraft>> {
        val files = linkedMapOf<String, BackupDraft>()
        val folderNames = UniqueNames()
        val paths = backup.folders.associate { it.id to folderNames.next(safeFileName(it.name)) + "/" }
        val names = mutableMapOf<Long?, UniqueNames>()
        val drafts = JSONArray()
        for (draft in backup.drafts) {
            val used = names.getOrPut(draft.folderId) { UniqueNames() }
            val file = used.next(safeFileName(draft.name ?: draft.id.toString()))
            val path = paths[draft.folderId].orEmpty() + file + if (draft.isEncrypted) ".enc" else ".txt"
            files[path] = draft
            drafts.put(
                JSONObject().put("id", draft.id).put("file", path).put("sha256", checksum(draft.content))
                    .put("modified", draft.modifiedAt).putOpt("folder", draft.folderId)
                    .putOpt("name", draft.name).putOpt("auto", draft.auto),
            )
        }
        val folders = JSONArray()
        backup.folders.forEach {
            folders.put(JSONObject().put("id", it.id).put("name", it.name).putOpt("lock", it.lock))
        }
        val list = JSONObject().put("version", VERSION).put("folders", folders).put("drafts", drafts)
            .toString().toByteArray()
        return list to files
    }

    /** Null if this is not a backup from this app, or if anything in it was changed. */
    fun read(bytes: ByteArray): Backup? = orNull {
        val files = unzip(bytes)
        val list = files[LIST]
        val seal = files[SEAL]
        if (list == null || seal == null || !MessageDigest.isEqual(seal, this.seal(list).toByteArray())) {
            null
        } else {
            parse(JSONObject(String(list)), files)
        }
    }

    private fun <T> orNull(read: () -> T?): T? = try {
        read()
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        // Some damaged ZIPs cause this instead of an IOException.
        null
    }

    private fun parse(list: JSONObject, files: Map<String, ByteArray>): Backup? {
        if (list.getInt("version") != VERSION) {
            return null
        }
        val folders = list.getJSONArray("folders").objects().map {
            BackupFolder(it.getLong("id"), it.getString("name"), if (it.has("lock")) it.getString("lock") else null)
        }
        val drafts = list.getJSONArray("drafts").objects().map {
            val content = files[it.getString("file")]
            if (content == null || checksum(content) != it.getString("sha256")) {
                return null
            }
            BackupDraft(
                it.getLong("id"),
                if (it.has("folder")) it.getLong("folder") else null,
                if (it.has("name")) it.getString("name") else null,
                if (it.has("auto")) it.getBoolean("auto") else null,
                it.getLong("modified"),
                content,
            )
        }
        return Backup(folders, drafts)
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val files = mutableMapOf<String, ByteArray>()
        var left = MAX_BYTES
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val content = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) {
                        break
                    }
                    left -= count
                    if (left < 0) {
                        // A tiny ZIP can unpack to more than the memory holds.
                        throw IOException("Too large")
                    }
                    content.write(buffer, 0, count)
                }
                files[entry.name] = content.toByteArray()
            }
        }
        return files
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun checksum(content: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(content))

    private fun seal(list: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(SEAL_KEY.toByteArray(), "HmacSHA256"))
        return hex(mac.doFinal(list))
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
