package com.vanish.writer

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TIME_OPTIONS = listOf(3, 5, 10, 15, 20, 30, 60)
private val WORD_OPTIONS = listOf(75, 150, 250, 500, 1000)
private val CUSTOM_MINUTES = 1..600
private val CUSTOM_WORDS = 1..50_000

/** Below these heights, such as in landscape with a keyboard, the page itself needs the space. */
private val ROOM_FOR_TITLE = 420.dp
private val ROOM_FOR_CONTROLS = 260.dp

/** The start screen. A tap on the page opens it for writing, and the first letter starts the clock. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PageScreen(vm: WriterViewModel, onOpenDrawer: () -> Unit) {
    val session = vm.session
    val isLive = session != null
    val isDone = session?.status == Status.COMPLETED
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val view = LocalView.current
    var hasFocus by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    val leave = {
        focusManager.clearFocus()
        confirmLeave = false
        vm.leaveSession()
    }

    LaunchedEffect(Unit) {
        // After the phone was turned, for example.
        if (isLive) {
            focus.requestFocus()
        }
    }
    DisposableEffect(view, isLive) {
        view.keepScreenOn = isLive
        onDispose { view.keepScreenOn = false }
    }
    BackHandler(enabled = isLive) {
        if (session?.status == Status.WRITING) {
            confirmLeave = true
        } else {
            leave()
        }
    }
    val touches = remember { MutableInteractionSource() }
    LaunchedEffect(touches) {
        touches.interactions.collect {
            if (it is PressInteraction.Release) {
                vm.openPage()
            }
        }
    }
    val hasKeyboard = WindowInsets.isImeVisible
    var hadKeyboard by remember { mutableStateOf(false) }
    LaunchedEffect(hasKeyboard) {
        if (hasKeyboard && hasFocus) {
            // Screen readers open the page without a touch.
            vm.openPage()
        } else if (hadKeyboard && vm.session?.status == Status.WAITING) {
            // Going back closes the keyboard first. Without any text, that is enough to leave.
            leave()
        }
        hadKeyboard = hasKeyboard
    }
    if (confirmLeave && session?.status == Status.WRITING) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.give_up)) },
            text = { Text(stringResource(R.string.give_up_text)) },
            confirmButton = { TextButton(onClick = leave) { Text(stringResource(R.string.erase_and_leave)) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.keep_writing)) } },
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val showTitle = !isLive && maxHeight >= ROOM_FOR_TITLE
        val showControls = !isLive && maxHeight >= ROOM_FOR_CONTROLS
        Column(Modifier.fillMaxSize()) {
            if (session != null) {
                SessionBar(session)
            } else if (showControls) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 24.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    RoundIcon(R.drawable.ic_sidebar, R.string.saved_drafts, onOpenDrawer)
                    RoundIcon(R.drawable.ic_settings, R.string.settings, vm::openSettings)
                }
            }
            if (isDone) {
                DoneBar(vm, onDone = leave)
            }
            if (showControls && vm.backupStatus.isOverdue) {
                Text(
                    stringResource(R.string.backup_failed),
                    Modifier.clickable(role = Role.Button, onClick = vm::openBackup)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            AnimatedVisibility(showTitle) {
                Title(showCursor = !hasFocus)
            }
            Page(vm, session, touches, Modifier.weight(1f).focusRequester(focus).onFocusChanged { hasFocus = it.hasFocus })
            AnimatedVisibility(showControls) {
                Controls(vm)
            }
        }
    }
}

@Composable
private fun Title(showCursor: Boolean) {
    Row(
        Modifier.padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 12.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.start_writing),
            Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.displaySmall,
            fontFamily = FontFamily.Serif,
        )
        // The real cursor takes over once the page has been tapped.
        val color = if (showCursor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background
        Box(Modifier.width(3.dp).fillMaxHeight().background(color))
    }
}

@Composable
private fun Page(vm: WriterViewModel, session: SessionUi?, touches: MutableInteractionSource, modifier: Modifier) {
    val danger = session?.danger ?: 0f
    val isHidden = session?.status == Status.WRITING && session.config.hardcore
    val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val plain = MaterialTheme.colorScheme.onBackground
    val ink = lerp(plain, MaterialTheme.colorScheme.error, danger)
    val label = stringResource(R.string.start_writing)
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp).then(modifier)) {
        if (vm.field.text.isEmpty() && session == null) {
            // Fades away, as the text will if nobody keeps typing.
            Text(
                stringResource(R.string.intro),
                Modifier.clipToBounds(),
                style = TextStyle(
                    brush = Brush.verticalGradient(listOf(plain, plain.copy(alpha = 0.4f))),
                    fontFamily = FontFamily.Serif, fontSize = 24.sp, lineHeight = 36.sp,
                ),
            )
        }
        if (session?.status == Status.WAITING) {
            Text(
                stringResource(R.string.placeholder),
                color = plain.copy(alpha = 0.6f),
                fontSize = 19.sp, lineHeight = 30.sp, fontFamily = FontFamily.Serif,
            )
        }
        BasicTextField(
            value = vm.field,
            onValueChange = vm::onFieldChange,
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    if (session == null) {
                        contentDescription = label
                    }
                }
                .alpha(1f - danger * 0.9f)
                .then(if (isHidden && canBlur) Modifier.blur(9.dp) else Modifier),
            textStyle = LocalTextStyle.current.copy(
                color = ink, fontSize = 19.sp, lineHeight = 30.sp, fontFamily = FontFamily.Serif,
                textDirection = TextDirection.Content,
            ),
            interactionSource = touches,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            visualTransformation = if (isHidden) MaskWords else VisualTransformation.None,
        )
    }
}

/** Hides the letters on every Android version; Modifier.blur only works on 12 and later. */
private val MaskWords = VisualTransformation { text ->
    val masked = text.text.map { if (it.isWhitespace()) it else '•' }.joinToString("")
    TransformedText(AnnotatedString(masked), OffsetMapping.Identity)
}

/** The goal and hardcore mode, with one line that explains the current choice. */
@Composable
private fun Controls(vm: WriterViewModel) {
    var pickGoal by rememberSaveable { mutableStateOf(false) }
    val config = vm.nextSession
    if (pickGoal) {
        GoalSheet(
            config.goal,
            onSelect = { vm.changeNextSession(config.copy(goal = it)) },
            onDismiss = { pickGoal = false },
        )
    }
    Column(
        Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(if (config.hardcore) R.string.hardcore_description else R.string.placeholder),
            Modifier.padding(horizontal = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val size = Modifier.fillMaxHeight().heightIn(min = 52.dp)
            Surface(
                onClick = { pickGoal = true },
                modifier = size.weight(2f),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                PillLabel(goalText(config.goal)) {
                    Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(18.dp))
                }
            }
            Surface(
                checked = config.hardcore,
                onCheckedChange = { vm.changeNextSession(config.copy(hardcore = it)) },
                // Some languages have long words for this.
                modifier = size.weight(3f),
                shape = CircleShape,
                color = with(MaterialTheme.colorScheme) { if (config.hardcore) primary else surfaceContainerHigh },
                contentColor = with(MaterialTheme.colorScheme) { if (config.hardcore) onPrimary else onSurface },
            ) {
                PillLabel(stringResource(R.string.hardcore)) {}
            }
        }
    }
}

@Composable
private fun PillLabel(text: String, icon: @Composable () -> Unit) {
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f, fill = false), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        icon()
    }
}

@Composable
private fun goalText(goal: Goal): String = when (goal) {
    is Goal.Time -> stringResource(R.string.minutes_option, goal.minutes)
    is Goal.Words -> stringResource(R.string.words_option, goal.count)
}

/** A choice closes the sheet at once. Custom numbers have to be saved first. */
@Composable
private fun GoalSheet(current: Goal, onSelect: (Goal) -> Unit, onDismiss: () -> Unit) {
    BottomSheet(onDismiss) { close ->
        val select: (Goal) -> Unit = { goal -> close { onSelect(goal) } }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GoalSection(
                R.string.goal_time, R.string.minutes, TIME_OPTIONS.map { Goal.Time(it) }, CUSTOM_MINUTES,
                current, (current as? Goal.Time)?.minutes, { Goal.Time(it) }, select,
            )
            HorizontalDivider()
            GoalSection(
                R.string.goal_word_count, R.string.words, WORD_OPTIONS.map { Goal.Words(it) }, CUSTOM_WORDS,
                current, (current as? Goal.Words)?.count, { Goal.Words(it) }, select,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GoalSection(
    title: Int,
    unit: Int,
    options: List<Goal>,
    range: IntRange,
    current: Goal,
    /** The current number, if it belongs to this section. */
    amount: Int?,
    toGoal: (Int) -> Goal,
    onSelect: (Goal) -> Unit,
) {
    val isCustom = amount != null && current !in options
    var showField by rememberSaveable { mutableStateOf(isCustom) }
    var input by rememberSaveable { mutableStateOf(if (isCustom) amount.toString() else "") }
    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            FilterChip(option == current && !showField, { onSelect(option) }, label = { Text(goalText(option)) })
        }
        FilterChip(showField, onClick = { showField = !showField }, label = { Text(stringResource(R.string.custom)) })
    }
    if (showField) {
        val number = input.toIntOrNull()?.takeIf { it in range }
        val save = {
            if (number != null) {
                onSelect(toGoal(number))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = toAsciiDigits(it).take(5) },
                modifier = Modifier.weight(1f),
                label = { Text(stringResource(unit)) },
                supportingText = { Text(stringResource(R.string.number_range, range.first, range.last)) },
                isError = input.isNotEmpty() && number == null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
            TextButton(save, Modifier.padding(top = 12.dp), enabled = number != null) { Text(stringResource(R.string.save)) }
        }
    }
}

/** Accepts native digits, such as Arabic or Hindi ones, and drops everything else. */
private fun toAsciiDigits(input: String): String =
    input.filter { it.isDigit() }.map { it.digitToInt() }.joinToString("")

@Composable
private fun SessionBar(session: SessionUi) {
    LinearProgressIndicator(progress = { session.progress }, modifier = Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
        Text(statusLine(session), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Text(stringResource(R.string.words_count, session.words), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun statusLine(session: SessionUi): String {
    if (session.status == Status.COMPLETED) {
        return stringResource(R.string.goal_reached)
    }
    return when (val goal = session.config.goal) {
        is Goal.Time -> {
            val left = (goal.minutes * 60_000L - session.elapsedMs + 999).coerceAtLeast(0) / 1000
            stringResource(R.string.time_left, "%d:%02d".format(appLocale(), left / 60, left % 60))
        }
        is Goal.Words -> stringResource(R.string.goal_words, goal.count)
    }
}

@Composable
private fun DoneBar(vm: WriterViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    Row(Modifier.padding(horizontal = 12.dp)) {
        TextButton(onDone) { Text(stringResource(R.string.done)) }
        TextButton(onClick = { copyText(context, vm.field.text) }) { Text(stringResource(R.string.copy)) }
        TextButton(onClick = { shareText(context, vm.field.text) }) { Text(stringResource(R.string.share)) }
    }
}
