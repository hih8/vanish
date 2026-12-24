package com.vanish.writer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Stores drafts as one file each: "<id>.txt", or "<id>.enc" inside a folder with a password.
 * Names and folders live in an index file, so the texts survive even if the index is lost.
 *
 * Files in a protected folder are always encrypted on disk, together with their names.
 * Unlocking only keeps the folder's key in memory. When a draft changes between the two
 * forms, the new file is written first, then the index, and the old file is deleted last.
 * If that is interrupted, [load] uses the index to tell which of the two files counts.
 */
class DraftStore(
    private val dir: File,
    private val fallbackName: () -> String,
    private val oldDateNames: (Long) -> Set<String>,
) {
    /**
     * A null [name] is chosen on the next load. [auto] tells whether the app chose the name,
     * and is null for entries from versions that did not record it. Drafts in protected
     * folders have neither here, because both are inside the encrypted file.
     */
    private class Entry(val name: String?, val folderId: Long?, val auto: Boolean?)

    private class IndexFolder(val name: String, val isProtected: Boolean)

    private class Index(val folders: MutableMap<Long, IndexFolder>, val entries: MutableMap<Long, Entry>) {
        fun isProtected(folderId: Long?): Boolean = folderId != null && folders[folderId]?.isProtected == true
    }

    private class Content(val name: String, val auto: Boolean, val text: String)

    private val indexFile = File(dir, "library.json")
    private val keys = mutableMapOf<Long, ByteArray>()

    val hasUnlockedFolders: Boolean
        get() = keys.isNotEmpty()

    /** Drafts in locked folders are left out entirely. */
    fun load(): Library {
        val index = readIndex()
        var changed = repair(index)
        val drafts = mutableListOf<Draft>()
        for (id in draftIds()) {
            val folderId = index.entries[id]?.folderId?.takeIf { it in index.folders }
            if (index.isProtected(folderId)) {
                val content = readSecret(id, folderId!!) ?: continue
                drafts += Draft(id, content.text, content.name, folderId, secretFile(id).lastModified())
                continue
            }
            val file = textFile(id)
            if (!file.exists()) {
                continue
            }
            val text = file.readText()
            val old = index.entries[id] ?: Entry(null, null, true)
            val entry = named(id, text, old, index)
            if (entry !== index.entries[id]) {
                index.entries[id] = entry
                changed = true
            }
            drafts += Draft(id, text, entry.name!!, folderId, file.lastModified())
        }
        if (changed) {
            writeIndex(index)
        }
        val folders = index.folders.map { (id, folder) ->
            val protection = when {
                !folder.isProtected -> Protection.NONE
                id in keys -> Protection.UNLOCKED
                else -> Protection.LOCKED
            }
            Folder(id, folder.name, protection)
        }
        return Library(folders, drafts)
    }

    /** Creates the draft or replaces its text. Its folder is kept, and so is a name the user chose. */
    fun saveText(id: Long, text: String) {
        val file = textFile(id)
        // Rewriting unchanged text would falsely update the modified time.
        if (!file.exists() || file.readText() != text) {
            writeAtomically(file, text.toByteArray())
            val entry = readIndex().entries[id]
            if (entry?.auto == true) {
                edit { it.entries[id] = Entry(null, entry.folderId, true) }
            }
        }
    }

    fun renameDraft(id: Long, name: String) = edit { index ->
        val folderId = index.entries[id]?.folderId
        if (index.isProtected(folderId)) {
            readSecret(id, folderId!!)?.let { writeSecret(id, folderId, Content(name, false, it.text)) }
        } else {
            index.entries[id] = Entry(name, folderId, false)
        }
    }

    /** Moves the draft, encrypting or decrypting it as needed. Does nothing if a lock is in the way. */
    fun moveDraft(id: Long, folderId: Long?) {
        val index = readIndex()
        val from = index.entries[id]?.folderId
        val wasSecret = index.isProtected(from)
        val isSecret = index.isProtected(folderId)
        if (from == folderId || (wasSecret && from !in keys) || (isSecret && folderId !in keys)) {
            return
        }
        if (!wasSecret && !isSecret) {
            val entry = index.entries[id]
            index.entries[id] = Entry(entry?.name, folderId, if (entry == null) true else entry.auto)
            writeIndex(index)
            return
        }
        val content = (if (wasSecret) readSecret(id, from!!) else readPlain(id, index)) ?: return
        if (isSecret) {
            writeSecret(id, folderId!!, content)
            index.entries[id] = Entry(null, folderId, null)
        } else {
            writePlain(id, content)
            index.entries[id] = Entry(content.name, folderId, content.auto)
        }
        writeIndex(index)
        if (!isSecret) {
            secretFile(id).delete()
        } else if (!wasSecret) {
            textFile(id).delete()
        }
    }

    fun deleteDraft(id: Long) {
        textFile(id).delete()
        secretFile(id).delete()
        edit { it.entries.remove(id) }
    }

    fun createFolder(name: String): Folder {
        val index = readIndex()
        val newest = index.folders.keys.maxOrNull() ?: 0L
        val id = maxOf(System.currentTimeMillis(), newest + 1)
        index.folders[id] = IndexFolder(name, false)
        writeIndex(index)
        return Folder(id, name)
    }

    fun renameFolder(id: Long, name: String) = edit { index ->
        index.folders[id]?.let { index.folders[id] = IndexFolder(name, it.isProtected) }
    }

    /**
     * Removes the folder and moves its drafts to the top level. The drafts of a locked folder
     * cannot be read, so they are deleted with it.
     */
    fun deleteFolder(id: Long) {
        if (readIndex().isProtected(id)) {
            if (id in keys) {
                unprotect(id)
            } else {
                destroyLocked(id)
                return
            }
        }
        edit { index ->
            index.folders.remove(id)
            index.entries.replaceAll { _, entry -> if (entry.folderId == id) Entry(entry.name, null, entry.auto) else entry }
        }
    }

    private fun destroyLocked(id: Long) {
        val inside = draftIds().filter { secretFolder(it) == id }
        edit { index ->
            index.folders.remove(id)
            index.entries.values.removeAll { it.folderId == id }
        }
        inside.forEach { secretFile(it).delete() }
        keyFile(id).delete()
    }

    fun readLock(folderId: Long): FolderLock = FolderLock.fromJson(keyFile(folderId).readText())

    /** Keeps a key from [FolderLock.open] in memory, which makes the folder readable. */
    fun unlock(folderId: Long, key: ByteArray) {
        keys[folderId] = key
    }

    fun lock(folderId: Long) {
        keys.remove(folderId)?.fill(0)
    }

    fun lockAll() {
        keys.keys.toList().forEach(::lock)
    }

    /** Reads a protected folder without leaving it unlocked if it was locked before. */
    fun readWithKey(folderId: Long, key: ByteArray): List<Draft> {
        val wasLocked = folderId !in keys
        if (wasLocked) {
            unlock(folderId, key)
        }
        try {
            return load().drafts.filter { it.folderId == folderId }
        } finally {
            if (wasLocked) {
                lock(folderId)
            }
        }
    }

    /** Encrypts everything in the folder. It stays unlocked until [lock] is called. */
    fun protect(folderId: Long, lock: FolderLock, key: ByteArray) {
        val index = readIndex()
        val folder = index.folders[folderId] ?: return
        if (folder.isProtected) {
            return
        }
        writeAtomically(keyFile(folderId), lock.toJson().toByteArray())
        keys[folderId] = key
        val inside = index.entries.filterValues { it.folderId == folderId }.keys.filter { textFile(it).exists() }
        for (id in inside) {
            writeSecret(id, folderId, readPlain(id, index)!!)
            index.entries[id] = Entry(null, folderId, null)
        }
        index.folders[folderId] = IndexFolder(folder.name, true)
        writeIndex(index)
        inside.forEach { textFile(it).delete() }
    }

    /** Decrypts everything in an unlocked folder and forgets its password. */
    fun unprotect(folderId: Long) {
        val index = readIndex()
        val folder = index.folders[folderId] ?: return
        if (!folder.isProtected || folderId !in keys) {
            return
        }
        val inside = draftIds().filter { index.entries[it]?.folderId == folderId && secretFile(it).exists() }
        for (id in inside) {
            val content = checkNotNull(readSecret(id, folderId)) { "Draft $id is damaged, so the password stays" }
            writePlain(id, content)
            index.entries[id] = Entry(content.name, folderId, content.auto)
        }
        index.folders[folderId] = IndexFolder(folder.name, false)
        writeIndex(index)
        inside.forEach { secretFile(it).delete() }
        keyFile(folderId).delete()
        lock(folderId)
    }

    /** Everything as it is on disk, so locked folders need no password and stay encrypted. */
    fun backup(): Backup {
        // Gives every draft its name first.
        load()
        val index = readIndex()
        val folders = index.folders.map { (id, folder) ->
            BackupFolder(id, folder.name, if (folder.isProtected) keyFile(id).readText() else null)
        }
        val drafts = draftIds().map { id ->
            val entry = index.entries[id]
            val folderId = entry?.folderId?.takeIf { it in index.folders }
            if (secretFile(id).exists()) {
                BackupDraft(id, folderId, null, null, secretFile(id).lastModified(), secretFile(id).readBytes())
            } else {
                val name = entry?.name ?: fallbackName()
                BackupDraft(id, folderId, name, entry?.auto, textFile(id).lastModified(), textFile(id).readBytes())
            }
        }
        return Backup(folders, drafts)
    }

    /** Decided by [planImport], written to disk by [prepare] and made visible by [finish]. */
    class ImportPlan(val folders: List<BackupFolder>, val drafts: List<BackupDraft>, val result: ImportResult)

    /** Picks what is missing here. Drafts and folders are recognized by their creation time. */
    fun planImport(backup: Backup): ImportPlan {
        val index = readIndex()
        val present = draftIds().toSet()
        val newFolders = backup.folders.filter { it.id !in index.folders }
        // Encrypted drafts can only be opened in a folder with exactly the key they were made with.
        val matching = newFolders.filter { it.lock != null }.map { it.id } + backup.folders.filter {
            it.lock != null && index.isProtected(it.id) && keyFile(it.id).readText() == it.lock
        }.map { it.id }
        val (known, missing) = backup.drafts.partition { it.id in present }
        val (addable, blocked) = missing.partition { !it.isEncrypted || it.folderId in matching }
        return ImportPlan(newFolders, addable, ImportResult(addable.size, known.size, blocked.size))
    }

    /** The slow part. It only writes temporary files, so it may run in the background. */
    fun prepare(plan: ImportPlan) {
        plan.drafts.forEach { writeTemp(fileFor(it), it.content) }
    }

    /**
     * The index comes before the drafts. If this is interrupted, the drafts that did not make
     * it are still missing, and importing again adds them.
     */
    fun finish(plan: ImportPlan) {
        val index = readIndex()
        for (folder in plan.folders) {
            folder.lock?.let { writeAtomically(keyFile(folder.id), it.toByteArray()) }
            index.folders[folder.id] = IndexFolder(folder.name, folder.lock != null)
        }
        for (draft in plan.drafts) {
            // A readable draft cannot go into a folder that has a password by now.
            val folderId = draft.folderId.takeIf { draft.isEncrypted || !index.isProtected(it) }
            index.entries[draft.id] = Entry(draft.name, folderId?.takeIf { it in index.folders }, draft.auto)
        }
        writeIndex(index)
        for (draft in plan.drafts) {
            val file = fileFor(draft)
            moveTemp(file)
            file.setLastModified(draft.modifiedAt)
        }
    }

    private fun fileFor(draft: BackupDraft) = if (draft.isEncrypted) secretFile(draft.id) else textFile(draft.id)

    /** Finishes interrupted changes and restores what a lost index knew about encrypted files. */
    private fun repair(index: Index): Boolean {
        var changed = false
        for (id in draftIds()) {
            if (!secretFile(id).exists()) {
                continue
            }
            val hasText = textFile(id).exists()
            val entryFolder = index.entries[id]?.folderId
            val isSecret = index.isProtected(entryFolder)
            if (hasText) {
                (if (isSecret) textFile(id) else secretFile(id)).delete()
            } else {
                val folderId = secretFolder(id) ?: continue
                // The file itself knows best which folder's key it needs.
                if ((!isSecret || folderId != entryFolder) && keyFile(folderId).exists()) {
                    index.folders[folderId] = IndexFolder(index.folders[folderId]?.name ?: fallbackName(), true)
                    index.entries[id] = Entry(null, folderId, null)
                    changed = true
                }
            }
        }
        return changed
    }

    private fun named(id: Long, text: String, old: Entry, index: Index): Entry {
        var entry = old
        if (entry.auto == null) {
            val auto = entry.name?.replace(NUMBER_SUFFIX, "") in oldDateNames(id)
            entry = Entry(entry.name.takeUnless { auto }, entry.folderId, auto)
        }
        if (entry.name == null) {
            entry = Entry(unusedName(draftTitle(text).ifEmpty(fallbackName), index), entry.folderId, true)
        }
        return entry
    }

    private fun unusedName(base: String, index: Index): String {
        val used = index.entries.values.mapNotNull { it.name }.toSet()
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }.first { it !in used }
    }

    private fun readPlain(id: Long, index: Index): Content? {
        val file = textFile(id)
        if (!file.exists()) {
            return null
        }
        val text = file.readText()
        val entry = named(id, text, index.entries[id] ?: Entry(null, null, true), index)
        return Content(entry.name!!, entry.auto == true, text)
    }

    private fun writePlain(id: Long, content: Content) {
        val modifiedAt = secretFile(id).lastModified()
        writeAtomically(textFile(id), content.text.toByteArray())
        textFile(id).setLastModified(modifiedAt)
    }

    private fun readSecret(id: Long, folderId: Long): Content? {
        val key = keys[folderId] ?: return null
        val file = secretFile(id)
        if (!file.exists() || secretFolder(id) != folderId) {
            return null
        }
        val data = file.readBytes()
        val plain = Vault.decrypt(key, data.copyOfRange(HEADER_BYTES, data.size), header(folderId) + bytes(id))
            ?: return null
        val json = JSONObject(String(plain))
        return Content(json.getString("name"), json.getBoolean("auto"), json.getString("text"))
    }

    private fun writeSecret(id: Long, folderId: Long, content: Content) {
        val key = checkNotNull(keys[folderId]) { "Folder $folderId is locked" }
        val source = listOf(textFile(id), secretFile(id)).firstOrNull { it.exists() }
        val modifiedAt = source?.lastModified()
        val json = JSONObject().put("name", content.name).put("auto", content.auto).put("text", content.text)
        val encrypted = Vault.encrypt(key, json.toString().toByteArray(), header(folderId) + bytes(id))
        writeAtomically(secretFile(id), header(folderId) + encrypted)
        modifiedAt?.let { secretFile(id).setLastModified(it) }
        // The readable original is deleted after this, so make sure it can be restored.
        check(readSecret(id, folderId)?.text == content.text) { "Could not encrypt draft $id" }
    }

    /** The folder whose key encrypted this draft, from the readable start of the file. */
    private fun secretFolder(id: Long): Long? {
        val file = secretFile(id)
        if (!file.exists() || file.length() < HEADER_BYTES) {
            return null
        }
        val start = file.inputStream().use { input -> ByteArray(HEADER_BYTES).also { input.read(it) } }
        val folderId = ByteBuffer.wrap(start, MAGIC.size, Long.SIZE_BYTES).long
        return folderId.takeIf { start.contentEquals(header(it)) }
    }

    private fun header(folderId: Long): ByteArray = MAGIC + bytes(folderId)

    private fun bytes(value: Long): ByteArray = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(value).array()

    private fun textFile(id: Long) = File(dir, "$id.txt")

    private fun secretFile(id: Long) = File(dir, "$id.enc")

    private fun keyFile(folderId: Long) = File(dir, "folder-$folderId.key")

    private fun draftIds(): List<Long> = dir.listFiles().orEmpty()
        .filter { it.extension == "txt" || it.extension == "enc" }
        .mapNotNull { it.nameWithoutExtension.toLongOrNull() }
        .distinct().sorted()

    private fun edit(change: (Index) -> Unit) {
        val index = readIndex()
        change(index)
        writeIndex(index)
    }

    private fun readIndex(): Index {
        val index = Index(linkedMapOf(), linkedMapOf())
        if (!indexFile.exists()) {
            return index
        }
        try {
            val json = JSONObject(indexFile.readText())
            val folders = json.getJSONArray("folders")
            for (i in 0 until folders.length()) {
                val folder = folders.getJSONObject(i)
                index.folders[folder.getLong("id")] =
                    IndexFolder(folder.getString("name"), folder.optBoolean("protected"))
            }
            val drafts = json.getJSONArray("drafts")
            for (i in 0 until drafts.length()) {
                val draft = drafts.getJSONObject(i)
                index.entries[draft.getLong("id")] = Entry(
                    if (draft.has("name")) draft.getString("name") else null,
                    if (draft.has("folder")) draft.getLong("folder") else null,
                    if (draft.has("auto")) draft.getBoolean("auto") else null,
                )
            }
        } catch (_: JSONException) {
            // A damaged index only costs names and folders. Keep whatever was readable.
        }
        return index
    }

    private fun writeIndex(index: Index) {
        val folders = JSONArray()
        index.folders.forEach { (id, folder) ->
            folders.put(JSONObject().put("id", id).put("name", folder.name).put("protected", folder.isProtected))
        }
        val drafts = JSONArray()
        index.entries.forEach { (id, entry) ->
            drafts.put(
                JSONObject().put("id", id).putOpt("name", entry.name)
                    .putOpt("folder", entry.folderId).putOpt("auto", entry.auto),
            )
        }
        val json = JSONObject().put("folders", folders).put("drafts", drafts)
        writeAtomically(indexFile, json.toString().toByteArray())
    }

    private fun writeAtomically(target: File, content: ByteArray) {
        writeTemp(target, content)
        moveTemp(target)
    }

    private fun tempFile(target: File) = File(dir, "${target.name}.tmp")

    private fun writeTemp(target: File, content: ByteArray) {
        dir.mkdirs()
        FileOutputStream(tempFile(target)).use {
            it.write(content)
            // Reach the disk before the rename, so a power cut cannot leave an empty file.
            it.fd.sync()
        }
    }

    private fun moveTemp(target: File) {
        check(tempFile(target).renameTo(target)) { "Could not save ${target.name}" }
    }

    private companion object {
        val NUMBER_SUFFIX = Regex(" \\(\\d+\\)$")
        val MAGIC = "VNSH1".toByteArray()
        const val HEADER_BYTES = 5 + Long.SIZE_BYTES
    }
}
