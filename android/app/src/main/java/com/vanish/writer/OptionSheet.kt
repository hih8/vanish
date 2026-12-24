package com.vanish.writer

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** One line of an [ActionSheet]. */
class Action(
    @DrawableRes val icon: Int,
    @StringRes val label: Int,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit,
)

/** Slides up from the bottom of the screen with groups of things to do. */
@Composable
fun ActionSheet(groups: List<List<Action>>, onDismiss: () -> Unit) {
    GroupSheet(groups, onDismiss) { action, close ->
        val color = if (action.isDestructive) MaterialTheme.colorScheme.error else LocalContentColor.current
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { close(action.onClick) }
                .heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(action.icon), null, Modifier.size(22.dp), tint = color)
            Text(stringResource(action.label), color = color, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Slides up from the bottom of the screen with groups of options and their labels. */
@Composable
fun <T> OptionSheet(groups: List<List<Pair<T, Int>>>, current: T, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    GroupSheet(groups, onDismiss) { (option, label), close ->
        OptionRow(stringResource(label), option == current) { close { onSelect(option) } }
    }
}

@Composable
private fun <T> GroupSheet(
    groups: List<List<T>>,
    onDismiss: () -> Unit,
    row: @Composable (item: T, close: (() -> Unit) -> Unit) -> Unit,
) {
    BottomSheet(onDismiss) { close ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            groups.forEach { group ->
                CardGroup(group, MaterialTheme.colorScheme.surfaceContainerHighest) { row(it, close) }
            }
        }
    }
}

/**
 * The content calls close with what to do next. That happens once the sheet has slid away, so a
 * redraw or a dialog cannot cut it short.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomSheet(
    onDismiss: () -> Unit,
    hasHandle: Boolean = true,
    content: @Composable ColumnScope.(close: (() -> Unit) -> Unit) -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val close: (() -> Unit) -> Unit = { next ->
        scope.launch { sheet.hide() }.invokeOnCompletion {
            onDismiss()
            next()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        dragHandle = if (hasHandle) ({ BottomSheetDefaults.DragHandle() }) else null,
    ) {
        content(close)
    }
}

/** A rounded card holding one row per item, with lines in between. */
@Composable
fun <T> CardGroup(
    items: List<T>,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    row: @Composable (T) -> Unit,
) {
    Surface(shape = RoundedCornerShape(24.dp), color = color) {
        Column {
            items.forEachIndexed { index, item ->
                if (index > 0) {
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                }
                row(item)
            }
        }
    }
}

@Composable
fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (selected) {
            Icon(painterResource(R.drawable.ic_check), null, Modifier.padding(start = 12.dp))
        }
    }
}
