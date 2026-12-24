package com.vanish.writer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
fun lastBackup(status: BackupStatus): String {
    if (status.savedAt == 0L) {
        return stringResource(R.string.backup_never)
    }
    val locale = LocalConfiguration.current.locales[0]
    val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
    return stringResource(R.string.backup_last, format.format(Date(status.savedAt)))
}

@Composable
fun BackupScreen(vm: WriterViewModel) {
    val context = LocalContext.current
    val status = vm.backupStatus
    var askPassword by remember { mutableStateOf(false) }
    var passwordMenu by remember { mutableStateOf(false) }
    val backUp = {
        vm.backUp(force = true) { outcome ->
            val message = when (outcome) {
                BackupOutcome.SAVED -> R.string.backup_done
                BackupOutcome.FAILED -> R.string.backup_failed
                BackupOutcome.NOTHING_TO_DO -> R.string.no_drafts
            }
            showToast(context, message)
        }
    }
    val onChosen: (Uri?, Boolean) -> Unit = { uri, isFolder ->
        if (uri != null) {
            if (vm.chooseBackupPlace(uri, isFolder)) {
                backUp()
            } else {
                showToast(context, R.string.backup_unsupported)
            }
        }
    }
    val folderLauncher = rememberLauncherForActivityResult(OpenDocumentTree()) { onChosen(it, true) }
    val fileLauncher = rememberLauncherForActivityResult(CreateDocument("application/zip")) { onChosen(it, false) }
    val launch: (() -> Unit) -> Unit = { open ->
        try {
            open()
        } catch (_: ActivityNotFoundException) {
            showToast(context, R.string.backup_unsupported)
        }
    }

    if (askPassword) {
        BackupPasswordDialog(vm, onDismiss = { askPassword = false })
    }
    if (passwordMenu) {
        val remove = Action(R.drawable.ic_lock_open, R.string.remove_password, onClick = vm::removeBackupPassword)
        ActionSheet(listOf(listOf(remove)), onDismiss = { passwordMenu = false })
    }
    SubPage(R.string.auto_backup, onBack = vm::openSettings) {
        Text(stringResource(R.string.backup_intro), Modifier.padding(horizontal = 4.dp))
        if (status.isOn) {
            CardGroup(listOf(true, false)) { isNow ->
                if (isNow) {
                    val state = when {
                        vm.isBackingUp -> stringResource(R.string.backup_running)
                        status.failed -> stringResource(R.string.backup_failed)
                        else -> lastBackup(status)
                    }
                    val isWarning = status.failed && !vm.isBackingUp
                    SettingRow(stringResource(R.string.backup_now), state, isWarning, onClick = backUp)
                    if (vm.isBackingUp) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                } else {
                    SettingRow(
                        stringResource(R.string.backup_turn_off),
                        stringResource(R.string.backup_turn_off_text),
                        onClick = vm::turnOffBackup,
                    )
                }
            }
            Text(
                stringResource(R.string.backup_place) + ": " + status.placeName,
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleSmall,
            )
        }
        CardGroup(listOf(true, false)) { isFolder ->
            if (isFolder) {
                SettingRow(stringResource(R.string.backup_folder), stringResource(R.string.backup_folder_text)) {
                    launch { folderLauncher.launch(null) }
                }
            } else {
                SettingRow(stringResource(R.string.backup_file), stringResource(R.string.backup_file_text)) {
                    launch { fileLauncher.launch("Vanish Backup.zip") }
                }
            }
        }
        CardGroup(listOf(status.hasPassword)) { hasPassword ->
            val state = if (hasPassword) R.string.on else R.string.backup_password_off
            SettingRow(stringResource(R.string.password), stringResource(state)) {
                if (hasPassword) {
                    passwordMenu = true
                } else {
                    askPassword = true
                }
            }
        }
    }
}
