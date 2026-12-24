package com.vanish.writer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private const val TOP_LEVEL = "/"

/** Lists all folders with a search field below. [onMove] gets null for the top level. */
@Composable
fun MoveSheet(vm: WriterViewModel, draft: Draft, onDismiss: () -> Unit, onMove: (Long?) -> Unit) {
    var query by remember { mutableStateOf("") }
    val topLevel = stringResource(R.string.top_level)
    val folders = listOf<Folder?>(null) + vm.library.sortedFolders(vm.sortOrder)
    val matches = folders.filter { folder ->
        val names = if (folder == null) listOf(TOP_LEVEL, topLevel) else listOf(folder.name)
        names.any { it.contains(query.trim(), ignoreCase = true) }
    }
    BottomSheet(onDismiss, hasHandle = false) { close ->
        Column(Modifier.fillMaxHeight(0.88f).imePadding().padding(horizontal = 12.dp)) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 12.dp)) {
                items(matches, key = { it?.id ?: 0L }) { folder ->
                    FolderOption(
                        folder,
                        // The keyboard's enter key picks this one.
                        isFirst = folder == matches.first(),
                        isCurrent = folder?.id == draft.folderId,
                    ) { close { onMove(folder?.id) } }
                }
                if (matches.isEmpty()) {
                    item { Text(stringResource(R.string.folder_not_found), Modifier.padding(12.dp)) }
                }
            }
            SearchField(
                query,
                onChange = { query = it },
                onDone = {
                    if (matches.isNotEmpty()) {
                        val target = matches.first()?.id
                        close { onMove(target) }
                    }
                },
                onClear = { if (query.isEmpty()) close {} else query = "" },
            )
        }
    }
}

@Composable
private fun FolderOption(folder: Folder?, isFirst: Boolean, isCurrent: Boolean, onClick: () -> Unit) {
    val color = if (isFirst) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent
    Row(
        Modifier.fillMaxWidth().clip(CircleShape).background(color)
            .selectable(isCurrent, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            folder?.name ?: TOP_LEVEL, Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (folder?.protection == Protection.LOCKED) {
            Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(18.dp))
        }
        if (isCurrent) {
            Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, onDone: () -> Unit, onClear: () -> Unit) {
    val color = MaterialTheme.colorScheme.surfaceContainerHighest
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        placeholder = { Text(stringResource(R.string.folder_search)) },
        trailingIcon = {
            IconButton(onClick = onClear) {
                Icon(painterResource(R.drawable.ic_clear), stringResource(R.string.cancel))
            }
        },
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = color,
            unfocusedContainerColor = color,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
    )
}
