package com.vanish.writer

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

sealed interface ImportState {
    data object Running : ImportState
    data class Finished(val result: ImportResult) : ImportState

    data class Locked(val backup: LockedBackup) : ImportState

    /** Not a backup from this app, or changed afterwards. */
    data object Refused : ImportState
    data object Unreadable : ImportState
}

/** Returns a function that asks for a file and then imports it. */
@Composable
fun rememberImporter(vm: WriterViewModel): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) {
            vm.importFrom(uri)
        }
    }
    return {
        try {
            // Many apps save ZIPs under some other type, and wrong files are refused anyway.
            launcher.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            showToast(context, R.string.import_unreadable)
        }
    }
}

@Composable
fun ImportDialog(vm: WriterViewModel, state: ImportState, onDismiss: () -> Unit) {
    if (state is ImportState.Locked) {
        ImportPasswordDialog(vm, state.backup, onDismiss)
        return
    }
    val isRunning = state == ImportState.Running
    val title = when (state) {
        ImportState.Running -> R.string.importing
        is ImportState.Finished -> R.string.import_done
        else -> R.string.import_all
    }
    AlertDialog(
        onDismissRequest = {
            if (!isRunning) {
                onDismiss()
            }
        },
        title = { Text(stringResource(title)) },
        text = {
            when (state) {
                ImportState.Running -> LinearProgressIndicator(Modifier.fillMaxWidth())
                is ImportState.Finished -> Text(summary(state.result))
                is ImportState.Locked -> Unit
                ImportState.Refused -> Text(stringResource(R.string.import_refused))
                ImportState.Unreadable -> Text(stringResource(R.string.import_unreadable))
            }
        },
        confirmButton = {
            if (!isRunning) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
            }
        },
    )
}

@Composable
private fun summary(result: ImportResult): String {
    val lines = mutableListOf(stringResource(R.string.import_added, result.added))
    if (result.known > 0) {
        lines += stringResource(R.string.import_known, result.known)
    }
    if (result.blocked > 0) {
        lines += stringResource(R.string.import_blocked, result.blocked)
    }
    return lines.joinToString("\n")
}
