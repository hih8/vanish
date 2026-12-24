package com.vanish.writer

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface Screen {
    data object Setup : Screen
    data object Writing : Screen
    data class Erased(val words: Int) : Screen
    data object Settings : Screen
    data object Languages : Screen
    data object Backup : Screen
    data class Reader(val draftId: Long) : Screen
}

data class SessionUi(
    val config: SessionConfig,
    val status: Status = Status.WAITING,
    val words: Int = 0,
    val elapsedMs: Long = 0,
    val danger: Float = 0f,
    val progress: Float = 0f,
)

class WriterViewModel(app: Application) : AndroidViewModel(app) {
    private val store = openStore(app)
    private val autoBackup = AutoBackup(app)
    private val prefs = app.getSharedPreferences("library", Context.MODE_PRIVATE)
    private var engine: SessionEngine? = null
    private var ticker: Job? = null
    private var draftId = 0L
    private var lastWords = 0

    var screen by mutableStateOf<Screen>(Screen.Setup)
        private set
    var session by mutableStateOf<SessionUi?>(null)
        private set
    var field by mutableStateOf(TextFieldValue())
        private set
    var library by mutableStateOf(store.load())
        private set
    var sortOrder by mutableStateOf(
        // Versions before 1.13.1 could also sort by the modified time, as in "MODIFIED_NEWEST".
        prefs.getString(KEY_SORT, null)?.removePrefix("MODIFIED_")
            .let { saved -> SortOrder.entries.firstOrNull { it.name == saved } } ?: SortOrder.NAME_ASC,
    )
        private set
    var expandedFolders by mutableStateOf(
        prefs.getStringSet(KEY_EXPANDED, null).orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
    )
        private set

    /** What the next session will use. Remembered, so most people choose it only once. */
    var nextSession by mutableStateOf(loadNextSession())
        private set

    fun changeNextSession(config: SessionConfig) {
        nextSession = config
        val goal = config.goal
        prefs.edit()
            .putInt(KEY_MINUTES, (goal as? Goal.Time)?.minutes ?: 0)
            .putInt(KEY_WORDS, (goal as? Goal.Words)?.count ?: 0)
            .putBoolean(KEY_HARDCORE, config.hardcore)
            .apply()
    }

    private fun loadNextSession(): SessionConfig {
        val minutes = prefs.getInt(KEY_MINUTES, 0)
        val words = prefs.getInt(KEY_WORDS, 0)
        val goal = when {
            minutes > 0 -> Goal.Time(minutes)
            words > 0 -> Goal.Words(words)
            else -> Goal.Time(DEFAULT_MINUTES)
        }
        return SessionConfig(goal, prefs.getBoolean(KEY_HARDCORE, false))
    }

    /** Opens the writing screen. The clock waits for the first letter. */
    fun openPage() {
        if (screen == Screen.Setup) {
            start(nextSession)
        }
    }

    private fun start(config: SessionConfig) {
        ticker?.cancel()
        engine = SessionEngine(config)
        lastWords = 0
        draftId = 0L
        session = SessionUi(config)
        screen = Screen.Writing
        ticker = viewModelScope.launch {
            while (true) {
                delay(50)
                val current = engine ?: break
                current.tick(SystemClock.elapsedRealtime())
                refresh(current)
                if (current.status == Status.COMPLETED || current.status == Status.ERASED) {
                    break
                }
            }
        }
    }

    fun onFieldChange(value: TextFieldValue) {
        if (value.text.isNotEmpty()) {
            // Keyboards can type into the start screen without a tap.
            openPage()
        }
        val current = engine ?: return
        if (current.onTextChanged(value.text, SystemClock.elapsedRealtime())) {
            val lockCursor = current.config.hardcore && current.status != Status.COMPLETED
            field = if (lockCursor) value.copy(selection = TextRange(value.text.length)) else value
        }
        if (current.status == Status.WRITING && current.text.isEmpty()) {
            // Everything was deleted, such as a letter typed by accident. The clock waits again.
            start(current.config)
            return
        }
        refresh(current)
    }

    private fun refresh(current: SessionEngine) {
        if (current.status == Status.ERASED) {
            field = TextFieldValue()
            engine = null
            session = null
            screen = Screen.Erased(lastWords)
            return
        }
        lastWords = current.wordCount
        if (current.status == Status.COMPLETED && draftId == 0L) {
            // Save at once, so finished work can never be lost.
            draftId = System.currentTimeMillis()
            persist()
        }
        session = SessionUi(
            config = current.config,
            status = current.status,
            words = lastWords,
            elapsedMs = current.elapsedMs,
            danger = current.danger(SystemClock.elapsedRealtime()),
            progress = if (current.status == Status.COMPLETED) 1f else current.progress(),
        )
    }

    /** Saves edits made after completion. Does nothing during a live session. */
    fun persist() {
        val current = engine ?: return
        if (current.status == Status.COMPLETED && draftId != 0L) {
            store.saveText(draftId, current.text)
            refreshLibrary()
        }
    }

    fun leaveSession() {
        persist()
        ticker?.cancel()
        engine = null
        session = null
        field = TextFieldValue()
        screen = Screen.Setup
    }

    fun openSetup() {
        screen = Screen.Setup
    }

    fun openSettings() {
        screen = Screen.Settings
    }

    fun openLanguages() {
        screen = Screen.Languages
    }

    fun openBackup() {
        screen = Screen.Backup
    }

    /** Opens the drawer's data fresh from disk. */
    fun refreshLibrary() {
        library = store.load()
    }

    fun openDraft(id: Long) {
        screen = Screen.Reader(id)
    }

    fun renameDraft(id: Long, name: String) = change { store.renameDraft(id, name) }

    fun moveDraft(id: Long, folderId: Long?) = change {
        store.moveDraft(id, folderId)
        if (folderId != null) {
            setExpanded(expandedFolders + folderId)
        }
    }

    fun deleteDraft(id: Long) = change {
        store.deleteDraft(id)
        if (screen == Screen.Reader(id)) {
            screen = Screen.Setup
        }
    }

    fun createFolder(name: String) = change { store.createFolder(name) }

    fun renameFolder(id: Long, name: String) = change { store.renameFolder(id, name) }

    fun deleteFolder(id: Long) {
        store.deleteFolder(id)
        afterLocking()
    }

    private fun change(action: () -> Unit) {
        action()
        refreshLibrary()
    }

    /** Changes whenever open folders were locked by leaving the app. Open dialogs then close. */
    var lockCount by mutableIntStateOf(0)
        private set
    private var passwordChecks = 0

    /** Kept only while the system asks where to save it. */
    var pendingExport: Export? = null

    var backupStatus by mutableStateOf(autoBackup.status())
        private set
    var isBackingUp by mutableStateOf(false)
        private set

    /** Catches up when the app comes to the front, because some phones stop daily jobs. */
    fun checkBackup() {
        backupStatus = autoBackup.status()
        if (autoBackup.isDue()) {
            backUp(force = false) {}
        }
    }

    fun backUp(force: Boolean, onDone: (BackupOutcome) -> Unit) {
        if (isBackingUp) {
            return
        }
        isBackingUp = true
        viewModelScope.launch {
            try {
                onDone(autoBackup.run(store, force))
            } finally {
                isBackingUp = false
                backupStatus = autoBackup.status()
            }
        }
    }

    /** Returns false if this place cannot be used without asking again every time. */
    fun chooseBackupPlace(uri: Uri, isFolder: Boolean): Boolean {
        val chosen = autoBackup.choose(uri, isFolder)
        backupStatus = autoBackup.status()
        return chosen
    }

    fun turnOffBackup() {
        autoBackup.turnOff()
        backupStatus = autoBackup.status()
    }

    suspend fun setBackupPassword(password: String) {
        val (lock, key) = withContext(Dispatchers.Default) { FolderLock.create(BackupFile.LOCK_ID, password) }
        autoBackup.setPassword(lock, key)
        backupStatus = autoBackup.status()
    }

    fun removeBackupPassword() {
        autoBackup.removePassword()
        backupStatus = autoBackup.status()
    }

    /** Shown as a dialog until it is null again. */
    var importState by mutableStateOf<ImportState?>(null)
        private set

    fun exportAll(onReady: (Export) -> Unit) {
        val backup = store.backup()
        viewModelScope.launch {
            onReady(withContext(Dispatchers.Default) { exportEverything(backup) })
        }
    }

    fun importFrom(uri: Uri) {
        if (importState == ImportState.Running) {
            return
        }
        importState = ImportState.Running
        viewModelScope.launch {
            importState = try {
                val bytes = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use(::readLimited)
                }
                if (bytes == null) ImportState.Unreadable else importBackup(bytes)
            } catch (_: Exception) {
                // Files come from other apps, which can fail in any way.
                ImportState.Unreadable
            }
        }
    }

    /** Stops soon after the limit, so choosing a long video does not fill the memory. */
    private fun readLimited(input: InputStream): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (bytes.size() <= BackupFile.MAX_BYTES) {
            val count = input.read(buffer)
            if (count < 0) {
                break
            }
            bytes.write(buffer, 0, count)
        }
        return bytes.toByteArray()
    }

    private suspend fun importBackup(bytes: ByteArray): ImportState {
        if (bytes.size > BackupFile.MAX_BYTES) {
            return ImportState.Refused
        }
        withContext(Dispatchers.Default) { BackupFile.readLocked(bytes) }?.let { return ImportState.Locked(it) }
        val backup = withContext(Dispatchers.Default) { BackupFile.read(bytes) } ?: return ImportState.Refused
        val plan = store.planImport(backup)
        withContext(Dispatchers.IO) { store.prepare(plan) }
        store.finish(plan)
        refreshLibrary()
        return ImportState.Finished(plan.result)
    }

    /** Returns false for a wrong password. Otherwise the import goes on. */
    suspend fun unlockImport(locked: LockedBackup, password: String): Boolean {
        val bytes = withContext(Dispatchers.Default) { locked.open(password) } ?: return false
        viewModelScope.launch {
            importState = ImportState.Running
            importState = try {
                importBackup(bytes)
            } catch (_: Exception) {
                ImportState.Unreadable
            }
        }
        return true
    }

    fun closeImport() {
        importState = null
    }

    /** Returns false for a wrong password, or if the app was left before the check was done. */
    suspend fun unlockFolder(id: Long, password: String): Boolean {
        val key = checkPassword { store.readLock(id).open(id, password) } ?: return false
        store.unlock(id, key)
        setExpanded(expandedFolders + id)
        refreshLibrary()
        return true
    }

    /** Encrypts the folder and locks it right away. */
    suspend fun protectFolder(id: Long, password: String): Boolean {
        val (lock, key) = checkPassword { FolderLock.create(id, password) } ?: return false
        store.protect(id, lock, key)
        lockFolder(id)
        return true
    }

    /** The drafts of a protected folder, which stays as it is. Null like in [unlockFolder]. */
    suspend fun readProtectedFolder(id: Long, password: String): List<Draft>? {
        val key = checkPassword { store.readLock(id).open(id, password) } ?: return null
        return store.readWithKey(id, key)
    }

    /** Null if the app was left meanwhile. */
    suspend fun lockedZip(folder: Folder, drafts: List<Draft>, password: String): Export? =
        checkPassword { exportLockedFolder(folder, drafts, password) }

    /** Runs the slow password work in the background. Null if the app was left meanwhile. */
    private suspend fun <T> checkPassword(work: () -> T): T? {
        val before = lockCount
        passwordChecks++
        try {
            return withContext(Dispatchers.Default) { work() }.takeIf { lockCount == before }
        } finally {
            passwordChecks--
        }
    }

    fun unprotectFolder(id: Long) = change { store.unprotect(id) }

    fun lockFolder(id: Long) {
        store.lock(id)
        afterLocking()
    }

    fun lockAllFolders() {
        if (store.hasUnlockedFolders || passwordChecks > 0) {
            lockCount++
            store.lockAll()
            afterLocking()
        }
    }

    private fun afterLocking() {
        refreshLibrary()
        val reader = screen as? Screen.Reader
        if (reader != null && library.drafts.none { it.id == reader.draftId }) {
            screen = Screen.Setup
        }
    }

    fun toggleFolder(id: Long) {
        setExpanded(if (id in expandedFolders) expandedFolders - id else expandedFolders + id)
    }

    fun isExpanded(folder: Folder): Boolean =
        folder.id in expandedFolders && folder.protection != Protection.LOCKED

    fun expandAll(expand: Boolean) {
        setExpanded(if (expand) library.folders.map { it.id }.toSet() else emptySet())
    }

    private fun setExpanded(ids: Set<Long>) {
        expandedFolders = ids
        prefs.edit().putStringSet(KEY_EXPANDED, ids.map { it.toString() }.toSet()).apply()
    }

    fun changeSortOrder(order: SortOrder) {
        sortOrder = order
        prefs.edit().putString(KEY_SORT, order.name).apply()
    }

    private companion object {
        const val KEY_SORT = "sort"
        const val KEY_EXPANDED = "expanded"
        const val KEY_MINUTES = "goal_minutes"
        const val KEY_WORDS = "goal_words"
        const val KEY_HARDCORE = "hardcore"
        const val DEFAULT_MINUTES = 5
    }
}

fun openStore(context: Context) = DraftStore(
    File(context.filesDir, "drafts"),
    fallbackName = { context.getString(R.string.new_draft) },
    oldDateNames = ::oldDateNames,
)

/** The date names that versions before 1.6 gave to drafts, in any app language. */
private fun oldDateNames(id: Long): Set<String> {
    val locales = LANGUAGES.map { Locale.forLanguageTag(it.tag) } + Locale.getDefault()
    return locales.map { locale ->
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "MMMd"), locale).format(Date(id))
    }.toSet()
}
