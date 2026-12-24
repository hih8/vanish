package com.vanish.writer

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

sealed interface LibraryDialog {
    data object NewFolder : LibraryDialog
    data class RenameFolder(val folder: Folder) : LibraryDialog
    data class DeleteFolder(val folder: Folder) : LibraryDialog
    data class SetPassword(val folder: Folder) : LibraryDialog
    data class ExportLocked(val folder: Folder) : LibraryDialog

    /** Afterwards moves the draft [thenMove] into the folder, if there is one. */
    data class Unlock(val folder: Folder, val thenMove: Long? = null) : LibraryDialog
    data class RenameDraft(val draft: Draft) : LibraryDialog
    data class MoveDraft(val draft: Draft) : LibraryDialog
    data class DeleteDraft(val draft: Draft) : LibraryDialog
}

/** Where a dragged draft would land. A null [folderId] is the top level. */
private data class DropTarget(val folderId: Long?)

/** Tracks one drag of a draft. All positions are in root coordinates. */
private class DragState {
    var draft by mutableStateOf<Draft?>(null)
    var moved by mutableStateOf(false)
    var pointer by mutableStateOf(Offset.Zero)
    var start = Offset.Zero
    var list by mutableStateOf<LayoutCoordinates?>(null)
    val rows = mutableMapOf<Any, LayoutCoordinates>()

    fun target(library: Library): DropTarget? {
        val current = draft ?: return null
        if (!moved || !contains(list)) {
            return null
        }
        val row = rows.entries.firstOrNull { contains(it.value) }?.key
        val folderId = when (row) {
            is Folder -> row.id
            is Long -> library.drafts.firstOrNull { it.id == row }?.folderId
            else -> null
        }
        return DropTarget(folderId).takeIf { folderId != current.folderId }
    }

    /** -1 or 1 while the pointer is held near the top or bottom edge of the list. */
    fun scrollDirection(edge: Float): Int {
        val area = list?.takeIf { it.isAttached && moved && draft != null } ?: return 0
        val top = area.positionInRoot().y
        return when {
            pointer.y < top + edge -> -1
            pointer.y > top + area.size.height - edge -> 1
            else -> 0
        }
    }

    private fun contains(area: LayoutCoordinates?): Boolean {
        if (area == null || !area.isAttached) {
            return false
        }
        val top = area.positionInRoot().y
        return pointer.y >= top && pointer.y < top + area.size.height
    }
}

@Composable
fun DraftsDrawer(vm: WriterViewModel, onExport: (Export) -> Unit, onClose: () -> Unit) {
    val library = vm.library
    val drag = remember { DragState() }
    val scroll = rememberScrollState()
    val edge = with(LocalDensity.current) { 48.dp.toPx() }
    var dialog by remember { mutableStateOf<LibraryDialog?>(null) }
    val target = drag.target(library)
    val direction = drag.scrollDirection(edge)

    LaunchedEffect(direction) {
        while (direction != 0) {
            withFrameNanos { }
            if (scroll.scrollBy(direction * edge / 5) == 0f) {
                break
            }
        }
    }

    LibraryDialogs(vm, dialog, onExport, onChange = { dialog = it })
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { drag.list = it }) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 16.dp)) {
                library.sortedFolders(vm.sortOrder).forEach { folder ->
                    key("folder", folder.id) {
                        FolderRow(
                            folder = folder,
                            expanded = vm.isExpanded(folder),
                            highlighted = target?.folderId == folder.id,
                            drag = drag,
                            onToggle = { vm.toggleFolder(folder.id) },
                            onExport = library.draftsIn(folder.id, SortOrder.OLDEST).takeIf { it.isNotEmpty() }
                                ?.let { drafts -> { onExport(exportFolder(folder, drafts)) } },
                            onLock = { vm.lockFolder(folder.id) },
                            onUnprotect = { vm.unprotectFolder(folder.id) },
                            onDialog = { dialog = it },
                        )
                    }
                    if (vm.isExpanded(folder)) {
                        library.draftsIn(folder.id, vm.sortOrder).forEach { draft ->
                            key("draft", draft.id) { DraftRow(vm, draft, drag, 28, onExport, onClose) { dialog = it } }
                        }
                    }
                }
                library.draftsIn(null, vm.sortOrder).forEach { draft ->
                    key("draft", draft.id) { DraftRow(vm, draft, drag, 0, onExport, onClose) { dialog = it } }
                }
                if (library.drafts.isEmpty()) {
                    Text(stringResource(R.string.no_drafts), Modifier.padding(12.dp))
                }
            }
            DragLabel(drag, target, library)
        }
        DrawerToolbar(vm, onNewDraft = {
            vm.openSetup()
            onClose()
        }, onNewFolder = { dialog = LibraryDialog.NewFolder })
    }
}

@Composable
private fun DrawerToolbar(vm: WriterViewModel, onNewDraft: () -> Unit, onNewFolder: () -> Unit) {
    var sortSheet by remember { mutableStateOf(false) }
    if (sortSheet) {
        OptionSheet(SORT_GROUPS, vm.sortOrder, onSelect = vm::changeSortOrder, onDismiss = { sortSheet = false })
    }
    val openFolders = vm.library.folders.filter { it.protection != Protection.LOCKED }
    val anyExpanded = openFolders.any(vm::isExpanded)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        ToolbarIcon(R.drawable.ic_new_draft, stringResource(R.string.new_draft), onClick = onNewDraft)
        ToolbarIcon(R.drawable.ic_new_folder, stringResource(R.string.new_folder), onClick = onNewFolder)
        ToolbarIcon(R.drawable.ic_sort, stringResource(R.string.sort_order)) { sortSheet = true }
        ToolbarIcon(
            if (anyExpanded) R.drawable.ic_collapse_all else R.drawable.ic_expand_all,
            stringResource(if (anyExpanded) R.string.collapse_all else R.string.expand_all),
            enabled = openFolders.isNotEmpty(),
        ) { vm.expandAll(!anyExpanded) }
    }
}

private val SORT_GROUPS = listOf(
    listOf(SortOrder.NAME_ASC to R.string.sort_name_asc, SortOrder.NAME_DESC to R.string.sort_name_desc),
    listOf(SortOrder.NEWEST to R.string.sort_created_newest, SortOrder.OLDEST to R.string.sort_created_oldest),
)

@Composable
private fun ToolbarIcon(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), label) }
}

@Composable
private fun FolderRow(
    folder: Folder,
    expanded: Boolean,
    highlighted: Boolean,
    drag: DragState,
    onToggle: () -> Unit,
    onExport: (() -> Unit)?,
    onLock: () -> Unit,
    onUnprotect: () -> Unit,
    onDialog: (LibraryDialog) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val quarterTurn = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
    DisposableEffect(folder) {
        onDispose { drag.rows.remove(folder) }
    }
    Box(Modifier.onGloballyPositioned { drag.rows[folder] = it }) {
        Row(
            Modifier.fillMaxWidth().clip(CircleShape).background(rowColor(highlighted || menu))
                .combinedClickable(
                    onLongClickLabel = stringResource(R.string.more_options),
                    onLongClick = { menu = true },
                    onClick = {
                        if (folder.protection == Protection.LOCKED) {
                            onDialog(LibraryDialog.Unlock(folder))
                        } else {
                            onToggle()
                        }
                    },
                )
                .heightIn(min = 48.dp)
                .padding(start = 12.dp, end = if (folder.protection == Protection.NONE) 12.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_chevron), null,
                Modifier.size(18.dp).rotate(if (expanded) quarterTurn else 0f),
            )
            Text(
                folder.name, Modifier.weight(1f).padding(start = 10.dp),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (folder.protection != Protection.NONE) {
                LockButton(folder.protection == Protection.LOCKED, onLock) { onDialog(LibraryDialog.Unlock(folder)) }
            }
        }
    }
    if (menu) {
        val locking = when (folder.protection) {
            Protection.NONE -> listOf(
                Action(R.drawable.ic_lock, R.string.lock_with_password) { onDialog(LibraryDialog.SetPassword(folder)) },
            )
            Protection.LOCKED -> listOf(
                Action(R.drawable.ic_lock_open, R.string.unlock) { onDialog(LibraryDialog.Unlock(folder)) },
            )
            Protection.UNLOCKED -> listOf(
                Action(R.drawable.ic_lock, R.string.lock, onClick = onLock),
                Action(R.drawable.ic_lock_open, R.string.remove_password, onClick = onUnprotect),
            )
        }
        // A folder with a password never leaves the app unencrypted.
        val export = if (folder.protection == Protection.NONE) {
            onExport?.let { listOf(Action(R.drawable.ic_export, R.string.export_zip, onClick = it)) }
        } else {
            listOf(
                Action(R.drawable.ic_export, R.string.export_locked_zip) {
                    onDialog(LibraryDialog.ExportLocked(folder))
                },
            )
        }
        val editing = listOf(
            Action(R.drawable.ic_rename, R.string.rename) { onDialog(LibraryDialog.RenameFolder(folder)) },
            Action(R.drawable.ic_delete, R.string.delete, isDestructive = true) {
                onDialog(LibraryDialog.DeleteFolder(folder))
            },
        )
        ActionSheet(listOfNotNull(locking, export, editing), onDismiss = { menu = false })
    }
}

/** Only for folders with a password. A closed lock asks for it, an open one locks. */
@Composable
private fun LockButton(locked: Boolean, onLock: () -> Unit, onUnlock: () -> Unit) {
    IconButton(onClick = if (locked) onUnlock else onLock) {
        Icon(
            painterResource(if (locked) R.drawable.ic_lock else R.drawable.ic_lock_open),
            stringResource(if (locked) R.string.unlock else R.string.lock),
            Modifier.size(20.dp),
            tint = if (locked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
        )
    }
}

/** Moves the draft, asking for the password first if the target folder is locked. */
private fun moveOrUnlock(vm: WriterViewModel, draftId: Long, folderId: Long?, onDialog: (LibraryDialog) -> Unit) {
    val folder = vm.library.folders.firstOrNull { it.id == folderId }
    if (folder?.protection == Protection.LOCKED) {
        onDialog(LibraryDialog.Unlock(folder, thenMove = draftId))
    } else {
        vm.moveDraft(draftId, folderId)
    }
}

/** Tap to open, hold and release for the menu, hold and drag to move. */
@Composable
private fun DraftRow(
    vm: WriterViewModel,
    draft: Draft,
    drag: DragState,
    indent: Int,
    onExport: (Export) -> Unit,
    onClose: () -> Unit,
    onDialog: (LibraryDialog) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val slop = LocalViewConfiguration.current.touchSlop
    val moreLabel = stringResource(R.string.more_options)
    val isOpen = (vm.screen as? Screen.Reader)?.draftId == draft.id
    DisposableEffect(draft.id) {
        onDispose { drag.rows.remove(draft.id) }
    }
    Box(Modifier.padding(start = indent.dp).onGloballyPositioned { drag.rows[draft.id] = it }) {
        Row(
            Modifier.fillMaxWidth().clip(CircleShape)
                .background(rowColor(isOpen || menu || (drag.moved && drag.draft?.id == draft.id)))
                .clickable {
                    vm.openDraft(draft.id)
                    onClose()
                }
                .semantics {
                    onLongClick(moreLabel) {
                        menu = true
                        true
                    }
                }
                .pointerInput(draft) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { position ->
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            drag.start = drag.rows[draft.id]?.localToRoot(position) ?: Offset.Zero
                            drag.pointer = drag.start
                            drag.moved = false
                            drag.draft = draft
                        },
                        onDragCancel = { drag.draft = null },
                        onDragEnd = {
                            val target = drag.target(vm.library)
                            val wasMoved = drag.moved
                            drag.draft = null
                            drag.moved = false
                            if (!wasMoved) {
                                menu = true
                            } else if (target != null) {
                                moveOrUnlock(vm, draft.id, target.folderId, onDialog)
                            }
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            drag.pointer = drag.rows[draft.id]?.localToRoot(change.position) ?: drag.pointer
                            if ((drag.pointer - drag.start).getDistance() > slop) {
                                drag.moved = true
                            }
                        },
                    )
                }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(draft.name, Modifier.padding(start = 28.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (menu) {
        DraftSheet(draft, onExport, onDialog, onDismiss = { menu = false })
    }
}

/** Everything that can be done with a saved draft. */
@Composable
fun DraftSheet(
    draft: Draft,
    onExport: (Export) -> Unit,
    onDialog: (LibraryDialog) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val groups = listOf(
        listOf(
            Action(R.drawable.ic_move, R.string.move) { onDialog(LibraryDialog.MoveDraft(draft)) },
            Action(R.drawable.ic_export, R.string.export_file) { onExport(exportDraft(draft)) },
        ),
        listOf(
            Action(R.drawable.ic_copy, R.string.copy) { copyText(context, draft.text) },
            Action(R.drawable.ic_share, R.string.share) { shareText(context, draft.text) },
        ),
        listOf(
            Action(R.drawable.ic_rename, R.string.rename) { onDialog(LibraryDialog.RenameDraft(draft)) },
            Action(R.drawable.ic_delete, R.string.delete, isDestructive = true) {
                onDialog(LibraryDialog.DeleteDraft(draft))
            },
        ),
    )
    ActionSheet(groups, onDismiss)
}

@Composable
private fun rowColor(active: Boolean): Color =
    if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent

/** Floats above the finger and says where the draft would go. */
@Composable
private fun DragLabel(drag: DragState, target: DropTarget?, library: Library) {
    val draft = drag.draft
    val list = drag.list
    if (draft == null || list == null || !drag.moved) {
        return
    }
    val margin = with(LocalDensity.current) { 8.dp.toPx() }
    val lift = with(LocalDensity.current) { 84.dp.toPx() }
    Surface(
        Modifier.absoluteOffset {
            val position = drag.pointer - list.positionInRoot()
            IntOffset(
                (position.x - lift).coerceIn(margin, maxOf(margin, list.size.width * 0.4f)).roundToInt(),
                (position.y - lift).coerceAtLeast(margin).roundToInt(),
            )
        }.widthIn(max = 220.dp),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                draft.name, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (target != null) {
                val folder = library.folders.firstOrNull { it.id == target.folderId }
                Text(
                    stringResource(R.string.move_to, folder?.name ?: stringResource(R.string.top_level)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** [onChange] gets the next dialog, or null to close the current one. */
@Composable
fun LibraryDialogs(
    vm: WriterViewModel,
    dialog: LibraryDialog?,
    onExport: (Export) -> Unit,
    onChange: (LibraryDialog?) -> Unit,
) {
    val onDismiss = { onChange(null) }
    // Leaving the app locks folders, and a dialog must not keep showing what was inside.
    val openedAt = remember(dialog) { vm.lockCount }
    if (dialog != null && vm.lockCount != openedAt) {
        LaunchedEffect(dialog) { onDismiss() }
        return
    }
    when (dialog) {
        null -> Unit
        LibraryDialog.NewFolder -> NameDialog(R.string.new_folder, "", onDismiss, vm::createFolder)
        is LibraryDialog.RenameFolder ->
            NameDialog(R.string.rename, dialog.folder.name, onDismiss) { vm.renameFolder(dialog.folder.id, it) }
        is LibraryDialog.RenameDraft ->
            NameDialog(R.string.rename, dialog.draft.name, onDismiss) { vm.renameDraft(dialog.draft.id, it) }
        is LibraryDialog.DeleteFolder ->
            DeleteDialog(
                R.string.delete_folder,
                if (dialog.folder.protection == Protection.LOCKED) {
                    R.string.delete_locked_text
                } else {
                    R.string.delete_folder_text
                },
                onDismiss,
            ) {
                vm.deleteFolder(dialog.folder.id)
            }
        is LibraryDialog.SetPassword -> SetPasswordDialog(vm, dialog.folder, onDismiss)
        is LibraryDialog.ExportLocked -> ExportLockedDialog(vm, dialog.folder, onDismiss, onExport)
        is LibraryDialog.Unlock -> UnlockDialog(vm, dialog.folder, onDismiss) {
            dialog.thenMove?.let { vm.moveDraft(it, dialog.folder.id) }
            onDismiss()
        }
        is LibraryDialog.DeleteDraft ->
            DeleteDialog(R.string.delete_draft, R.string.cannot_undo, onDismiss) { vm.deleteDraft(dialog.draft.id) }
        is LibraryDialog.MoveDraft -> MoveSheet(vm, dialog.draft, onDismiss) { folderId ->
            moveOrUnlock(vm, dialog.draft.id, folderId, onChange)
        }
    }
}

@Composable
private fun NameDialog(title: Int, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    val name = value.text.trim()
    val save = {
        if (name.isNotEmpty()) {
            onSave(name)
            onDismiss()
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { input ->
                    if (input.text.length <= 100) {
                        value = input
                    }
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
        },
        confirmButton = {
            TextButton(onClick = save, enabled = name.isNotEmpty()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun DeleteDialog(title: Int, text: Int, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = {
            TextButton(onClick = {
                onDelete()
                onDismiss()
            }) { Text(stringResource(R.string.delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
