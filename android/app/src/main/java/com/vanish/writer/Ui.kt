package com.vanish.writer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun VanishTheme(content: @Composable () -> Unit) {
    val red = Color(0xFFD13B2E)
    val colors = if (isSystemInDarkTheme()) {
        darkColorScheme(
            primary = Color(0xFFFF8A7A), onPrimary = Color(0xFF3A0905),
            background = Color(0xFF141313), surface = Color(0xFF141313), error = Color(0xFFFF6B5B),
            secondaryContainer = Color(0xFF5A2A24), onSecondaryContainer = Color(0xFFFFDAD4),
            surfaceContainerLow = Color(0xFF1E1C1C), surfaceContainer = Color(0xFF262323),
            surfaceContainerHigh = Color(0xFF2E2A2A), surfaceContainerHighest = Color(0xFF393434),
        )
    } else {
        lightColorScheme(
            primary = red, background = Color(0xFFFAF8F5), surface = Color(0xFFFAF8F5), error = red,
            secondaryContainer = Color(0xFFF6D9D4), onSecondaryContainer = Color(0xFF3A0905),
            surfaceContainerLow = Color(0xFFF4F0EB), surfaceContainer = Color(0xFFF2EDE8),
            surfaceContainerHigh = Color(0xFFEDE7E1), surfaceContainerHighest = Color(0xFFE6DFD9),
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun VanishApp(vm: WriterViewModel) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val openDrawer: () -> Unit = { scope.launch { drawer.open() } }
    val export = rememberExporter(vm)
    val importFile = rememberImporter(vm)
    vm.importState?.let { ImportDialog(vm, it, onDismiss = vm::closeImport) }
    val screen = vm.screen
    ModalNavigationDrawer(
        drawerState = drawer,
        // Never during a session, where a stray swipe could cost the text.
        gesturesEnabled = drawer.isOpen || screen == Screen.Setup || screen is Screen.Reader,
        drawerContent = {
            ModalDrawerSheet(Modifier.fillMaxWidth(0.84f)) {
                BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
                DraftsDrawer(vm, onExport = export, onClose = { scope.launch { drawer.close() } })
            }
        },
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.safeDrawingPadding()) {
                when (screen) {
                    // One page for both, so the keyboard stays open when the first letter starts the clock.
                    Screen.Setup, Screen.Writing -> PageScreen(vm, openDrawer)
                    is Screen.Erased -> ErasedScreen(vm, screen.words)
                    Screen.Settings -> SettingsScreen(vm, export, importFile)
                    Screen.Languages -> LanguagesScreen(vm)
                    Screen.Backup -> BackupScreen(vm)
                    is Screen.Reader -> vm.library.drafts.firstOrNull { it.id == screen.draftId }?.let {
                        ReaderScreen(vm, it, drawer.isOpen, export, openDrawer)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(vm: WriterViewModel, onExport: (Export) -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current
    var pickTheme by rememberSaveable { mutableStateOf(false) }
    var theme by remember { mutableStateOf(currentTheme(context)) }
    if (pickTheme) {
        OptionSheet(
            groups = listOf(ThemeMode.entries.map { it to it.label }),
            current = theme,
            onSelect = {
                theme = it
                selectTheme(context, it)
            },
            onDismiss = { pickTheme = false },
        )
    }
    val languageValue = currentLanguage()?.name ?: stringResource(R.string.system_default)
    SubPage(R.string.settings, onBack = vm::openSetup) {
        CardGroup(listOf(false, true)) { isLanguage ->
            if (isLanguage) {
                SettingRow(stringResource(R.string.language), languageValue, onClick = vm::openLanguages)
            } else {
                SettingRow(stringResource(R.string.theme), stringResource(theme.label)) { pickTheme = true }
            }
        }
        CardGroup(listOf(vm.backupStatus)) { status ->
            val state = when {
                !status.isOn -> stringResource(R.string.off)
                status.failed -> stringResource(R.string.backup_failed)
                else -> lastBackup(status)
            }
            SettingRow(stringResource(R.string.auto_backup), state, isWarning = status.failed, onClick = vm::openBackup)
        }
        CardGroup(listOf(true, false)) { isExport ->
            if (isExport) {
                SettingRow(stringResource(R.string.export_all), stringResource(R.string.export_all_text)) {
                    if (vm.library == Library()) {
                        showToast(context, R.string.no_drafts)
                    } else {
                        vm.exportAll(onExport)
                    }
                }
            } else {
                SettingRow(stringResource(R.string.import_all), stringResource(R.string.import_text), onClick = onImport)
            }
        }
    }
}

@Composable
fun SettingRow(title: String, value: String, isWarning: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                value,
                color = if (isWarning) MaterialTheme.colorScheme.error else Color.Unspecified,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp))
    }
}

@Composable
private fun LanguagesScreen(vm: WriterViewModel) {
    // Held as state, because choosing the phone's own language does not redraw the activity.
    var current by remember { mutableStateOf(currentLanguage()) }
    val select: (Language?) -> Unit = {
        current = it
        selectLanguage(it)
    }
    SubPage(R.string.language, onBack = vm::openSettings) {
        CardGroup(listOf<Language?>(null)) {
            OptionRow(stringResource(R.string.system_default), current == null) { select(null) }
        }
        CardGroup(LANGUAGES) { language ->
            OptionRow(language.name, language == current) { select(language) }
        }
    }
}

/** A full page with a back arrow, a title and cards below. */
@Composable
fun SubPage(title: Int, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIcon(R.drawable.ic_back, R.string.back, onBack)
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun ErasedScreen(vm: WriterViewModel, words: Int) {
    BackHandler(onBack = vm::openSetup)
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.gone), style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Serif)
        Text(stringResource(R.string.stopped_typing, words), style = MaterialTheme.typography.bodyLarge)
        Button(onClick = vm::openSetup) { Text(stringResource(R.string.try_again)) }
    }
}

@Composable
private fun ReaderScreen(
    vm: WriterViewModel,
    draft: Draft,
    drawerOpen: Boolean,
    onExport: (Export) -> Unit,
    onOpenDrawer: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<LibraryDialog?>(null) }
    BackHandler(enabled = !drawerOpen, onBack = vm::openSetup)
    LibraryDialogs(vm, dialog, onExport, onChange = { dialog = it })
    if (menu) {
        DraftSheet(draft, onExport, onDialog = { dialog = it }, onDismiss = { menu = false })
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            RoundIcon(R.drawable.ic_sidebar, R.string.saved_drafts, onOpenDrawer)
            RoundIcon(R.drawable.ic_more, R.string.more_options) { menu = true }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
            Text(
                draft.name,
                Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.rename)) {
                    dialog = LibraryDialog.RenameDraft(draft)
                },
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                "${formatDate(draft.id, appLocale())} · " +
                    stringResource(R.string.words_count, SessionEngine.countWords(draft.text)),
                Modifier.padding(top = 4.dp, bottom = 16.dp),
                style = MaterialTheme.typography.labelMedium,
            )
            SelectionContainer {
                Text(
                    draft.text, Modifier.fillMaxWidth(),
                    fontFamily = FontFamily.Serif, fontSize = 19.sp, lineHeight = 30.sp,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                )
            }
        }
    }
}

@Composable
fun RoundIcon(@DrawableRes icon: Int, label: Int, onClick: () -> Unit) {
    FilledIconButton(
        onClick,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Icon(painterResource(icon), stringResource(label))
    }
}

@Composable
fun appLocale(): Locale = LocalConfiguration.current.locales[0]

private fun formatDate(millis: Long, locale: Locale): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(millis))

fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("Draft", text))
}

fun shareText(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.share)))
}
