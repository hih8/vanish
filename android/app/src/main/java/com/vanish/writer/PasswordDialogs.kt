package com.vanish.writer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun UnlockDialog(vm: WriterViewModel, folder: Folder, onDismiss: () -> Unit, onUnlocked: () -> Unit) {
    AskPasswordDialog(folder.name, R.string.unlock, onDismiss) { password ->
        vm.unlockFolder(folder.id, password).also { unlocked ->
            if (unlocked) {
                onUnlocked()
            }
        }
    }
}

/** Always asks, even for an unlocked folder, because the app never keeps the password itself. */
@Composable
fun ExportLockedDialog(vm: WriterViewModel, folder: Folder, onDismiss: () -> Unit, onExport: (Export) -> Unit) {
    val context = LocalContext.current
    AskPasswordDialog(folder.name, R.string.export_locked_zip, onDismiss, hint = R.string.export_locked_text) { password ->
        val drafts = vm.readProtectedFolder(folder.id, password)
        if (drafts != null) {
            if (drafts.isEmpty()) {
                showToast(context, R.string.folder_empty)
            } else {
                vm.lockedZip(folder, drafts, password)?.let(onExport)
            }
            onDismiss()
        }
        drafts != null
    }
}

/** [onPassword] returns whether the password was right. */
@Composable
private fun AskPasswordDialog(
    title: String,
    action: Int,
    onDismiss: () -> Unit,
    hint: Int? = null,
    onPassword: suspend (String) -> Boolean,
) {
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    PasswordDialog(
        title = title,
        action = action,
        ready = password.isNotEmpty(),
        onDismiss = onDismiss,
        onSubmit = {
            if (!onPassword(password)) {
                password = ""
                wrong = true
            }
        },
    ) { busy, focus, submit ->
        if (hint != null) {
            Text(stringResource(hint))
        }
        PasswordField(
            label = R.string.password,
            value = password,
            error = if (wrong) R.string.password_wrong else null,
            enabled = !busy,
            onDone = submit,
            modifier = Modifier.focusRequester(focus),
        ) {
            password = it
            wrong = false
        }
    }
}

@Composable
fun ImportPasswordDialog(vm: WriterViewModel, backup: LockedBackup, onDismiss: () -> Unit) {
    AskPasswordDialog(stringResource(R.string.import_all), R.string.unlock, onDismiss) { vm.unlockImport(backup, it) }
}

@Composable
fun SetPasswordDialog(vm: WriterViewModel, folder: Folder, onDismiss: () -> Unit) {
    NewPasswordDialog(R.string.lock_with_password, R.string.password_warning, R.string.lock, onDismiss) {
        vm.protectFolder(folder.id, it)
    }
}

@Composable
fun BackupPasswordDialog(vm: WriterViewModel, onDismiss: () -> Unit) {
    NewPasswordDialog(R.string.auto_backup, R.string.backup_password_warning, R.string.save, onDismiss) {
        vm.setBackupPassword(it)
    }
}

/** Asks for the password twice, because a typing mistake would lock everyone out. */
@Composable
private fun NewPasswordDialog(
    title: Int,
    warning: Int,
    action: Int,
    onDismiss: () -> Unit,
    onPassword: suspend (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    val longEnough = password.length >= FolderLock.MIN_PASSWORD_LENGTH
    PasswordDialog(
        title = stringResource(title),
        action = action,
        ready = longEnough && password == repeated,
        onDismiss = onDismiss,
        onSubmit = {
            onPassword(password)
            onDismiss()
        },
    ) { busy, focus, submit ->
        Text(stringResource(warning))
        PasswordField(
            label = R.string.password,
            value = password,
            error = if (password.isNotEmpty() && !longEnough) R.string.password_short else null,
            enabled = !busy,
            onDone = null,
            modifier = Modifier.focusRequester(focus),
        ) { password = it }
        PasswordField(
            label = R.string.password_repeat,
            value = repeated,
            // Stay quiet while the start still matches what was typed above.
            error = if (password.startsWith(repeated)) null else R.string.password_mismatch,
            enabled = !busy,
            onDone = submit,
        ) { repeated = it }
    }
}

/** Shows a progress bar while [onSubmit] runs, because checking a password is slow on purpose. */
@Composable
private fun PasswordDialog(
    title: String,
    action: Int,
    ready: Boolean,
    onDismiss: () -> Unit,
    onSubmit: suspend () -> Unit,
    fields: @Composable ColumnScope.(busy: Boolean, focus: FocusRequester, submit: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    val submit: () -> Unit = {
        if (ready && !busy) {
            busy = true
            scope.launch(Dispatchers.Main) {
                onSubmit()
                busy = false
            }
        }
    }
    LaunchedEffect(busy) {
        if (!busy) {
            focus.requestFocus()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                fields(busy, focus, submit)
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = ready && !busy) { Text(stringResource(action)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PasswordField(
    label: Int,
    value: String,
    error: Int?,
    enabled: Boolean,
    onDone: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(label)) },
        supportingText = error?.let { { Text(stringResource(it)) } },
        isError = error != null,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
    )
}
