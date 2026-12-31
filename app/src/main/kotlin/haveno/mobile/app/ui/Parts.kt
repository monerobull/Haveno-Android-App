package haveno.mobile.app.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import haveno.mobile.app.R
import haveno.mobile.app.session.Loaded
import haveno.mobile.app.session.Op
import haveno.mobile.app.session.friendly
import haveno.mobile.core.text.tr

@Composable
fun Glyph(@DrawableRes id: Int, label: String?, modifier: Modifier = Modifier, tint: Color = palette.ink, size: Dp = 22.dp) =
    Icon(painterResource(id), label, modifier.size(size), tint)

@Composable
fun IconAction(@DrawableRes id: Int, label: String, tint: Color = palette.ink, onClick: () -> Unit) =
    IconButton(onClick) { Glyph(id, label, tint = tint) }

/** The frame of every screen. [bottom] stays above the keyboard, so the main action is always reachable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    floating: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = palette.ground,
        topBar = {
            TopAppBar(
                title = { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (onBack != null) IconAction(R.drawable.ic_arrow_back, tr("Back"), onClick = onBack) },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.ground, scrolledContainerColor = palette.ground),
            )
        },
        bottomBar = {
            if (bottom != null) Column(
                Modifier.fillMaxWidth().background(palette.ground).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = bottom,
            )
        },
        floatingActionButton = floating,
        content = content,
    )
}

@Composable
fun ScrollPage(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) = Page(title, onBack, actions, bottom) { inner ->
    Column(
        Modifier.padding(inner).fillMaxSize().verticalScroll(scroll).imePadding().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp), content = content,
    )
}

@Composable
fun ListPage(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) = Page(title, onBack, actions, bottom) { inner ->
    LazyColumn(Modifier.padding(inner).fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
fun Panel(modifier: Modifier = Modifier, padding: Dp = 16.dp, color: Color = palette.surface, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) =
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(color)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(padding),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium, color = palette.ink)

@Composable
fun Small(text: String, modifier: Modifier = Modifier, color: Color = palette.soft, align: TextAlign? = null) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall.figures(), color = color, textAlign = align)

@Composable
fun Body(text: String, modifier: Modifier = Modifier, color: Color = palette.ink) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = color)

enum class Mood { Plain, Accent, Good, Warn, Bad }

val Mood.ink: Color @Composable get() = when (this) { Mood.Plain -> palette.soft; Mood.Accent -> palette.accent; Mood.Good -> palette.good; Mood.Warn -> palette.warn; Mood.Bad -> palette.bad }
val Mood.wash: Color @Composable get() = when (this) { Mood.Plain -> palette.raised; Mood.Accent -> palette.accentWash; Mood.Good -> palette.goodWash; Mood.Warn -> palette.warnWash; Mood.Bad -> palette.badWash }

@Composable
fun Tag(text: String, mood: Mood = Mood.Plain, modifier: Modifier = Modifier) =
    Text(text, modifier.clip(RoundedCornerShape(6.dp)).background(mood.wash).padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = mood.ink, maxLines = 1)

@Composable
fun Notice(text: String, mood: Mood = Mood.Plain, title: String? = null, action: String? = null, onAction: () -> Unit = {}) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(mood.wash).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, color = mood.ink)
        Body(text)
        if (action != null) TextButton(onAction, contentPadding = PaddingValues(vertical = 4.dp)) { Text(action, color = mood.ink) }
    }

@Composable
fun MainButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, color: Color = palette.accent, onClick: () -> Unit) =
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled && !busy, shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = palette.onAccent, disabledContainerColor = palette.raised, disabledContentColor = palette.soft)) {
        if (busy) { CircularProgressIndicator(Modifier.size(18.dp), color = palette.soft, strokeWidth = 2.dp); Spacer(Modifier.size(10.dp)) }
        Text(text, textAlign = TextAlign.Center)
    }

@Composable
fun SideButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, mood: Mood = Mood.Accent, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = mood.wash, contentColor = if (mood == Mood.Plain) palette.ink else mood.ink, disabledContainerColor = palette.raised, disabledContentColor = palette.soft)) {
        Text(text, textAlign = TextAlign.Center)
    }

/** A name and its value on one line, or stacked when the value is long. */
@Composable
fun Fact(label: String, value: String, copy: Boolean = false, strong: Boolean = false, mono: Boolean = false, valueColor: Color = palette.ink) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().then(if (copy) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = tr("Copy {0}", label)) { copyText(context, label, value) } else Modifier)
            .heightIn(min = if (copy) 40.dp else 24.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium, color = palette.soft)
        val style = if (strong) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
        Text(value, Modifier.weight(0.58f), style = style.figures().let { if (mono) it.copy(fontFamily = FontFamily.Monospace) else it }, color = valueColor, textAlign = TextAlign.End)
        if (copy) Glyph(R.drawable.ic_copy_outline, null, tint = palette.accent, size = 18.dp)
    }
}

fun copyText(context: Context, label: String, value: String, secret: Boolean = false) {
    val clip = ClipData.newPlainText(label, value)
    if (secret) clip.description.extras = PersistableBundle().apply {
        putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, tr("{0} copied", label), Toast.LENGTH_SHORT).show()
}

/** Empties the clipboard unless something else was copied since. */
fun forgetCopied(context: Context, label: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    if (clipboard.primaryClipDescription?.label == label) clipboard.clearPrimaryClip()
}

@Composable
fun Line() = HorizontalDivider(color = palette.line)

/** A list entry that leads somewhere. */
@Composable
fun LinkRow(@DrawableRes icon: Int?, title: String, detail: String? = null, badge: String? = null, mood: Mood = Mood.Accent, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        if (icon != null) Glyph(icon, null, tint = if (mood == Mood.Accent) palette.ink else mood.ink)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (mood == Mood.Accent) palette.ink else mood.ink)
            if (!detail.isNullOrBlank()) Small(detail)
        }
        if (badge != null) Tag(badge, mood)
        Glyph(R.drawable.ic_chevron_forward, null, tint = palette.soft, size = 16.dp)
    }

@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(palette.surface), content = content)

@Composable
fun Empty(title: String, text: String, action: String? = null, onAction: () -> Unit = {}) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 40.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(text, Modifier.widthIn(max = 320.dp), style = MaterialTheme.typography.bodyMedium, color = palette.soft, textAlign = TextAlign.Center)
        if (action != null) { Spacer(Modifier.size(4.dp)); SideButton(action, onClick = onAction) }
    }

/** Says why there is nothing to show yet, or that what is shown is old. Null when all is well. */
@Composable
fun <T> Freshness(loaded: Loaded<T>, connected: Boolean, what: String) {
    when {
        loaded.value == null && !connected -> Empty(tr("{0} will appear here", what), tr("Haveno is still connecting."))
        loaded.value == null && loaded.error != null -> Empty(tr("Could not load {0}", what.replaceFirstChar { it.lowercase() }), loaded.error.friendly())
        loaded.value == null -> Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator(Modifier.semantics { contentDescription = tr("Loading") }) }
        loaded.error != null -> Notice(tr("Could not update: {0}", loaded.error.friendly()), Mood.Warn)
    }
}

@Composable
fun OpNotice(op: Op?, onDismiss: () -> Unit) {
    if (op is Op.Failed) Notice(op.message, if (op.unknown) Mood.Warn else Mood.Bad, if (op.unknown) tr("Result unknown") else tr("That did not work"), tr("Dismiss"), onDismiss)
}

/**
 * Keeps password managers and Android's own autofill away from a field. Pairing codes, seed words and the like must not end up in a password manager,
 * which often syncs to a cloud. The only exception is the page where users choose a password themselves.
 */
fun Modifier.noAutofill() = semantics { contentDataType = ContentDataType.None }

@Composable
fun Entry(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, hint: String? = null, error: String? = null,
    keyboard: KeyboardType = KeyboardType.Text, lines: Int = 1, most: Int = Int.MAX_VALUE, suffix: String? = null, style: TextStyle = MaterialTheme.typography.bodyLarge,
    keyboardOptions: KeyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
    trailing: (@Composable () -> Unit)? = null, enabled: Boolean = true, forPasswordManager: Boolean = false,
) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth().then(if (forPasswordManager) Modifier.semantics { contentType = ContentType.Password + ContentType.NewPassword } else Modifier.noAutofill()), label = { Text(label) }, isError = error != null, enabled = enabled,
    supportingText = (error ?: hint)?.let { { Text(it) } }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else most, textStyle = style.figures(),
    suffix = suffix?.let { { Text(it, color = palette.soft) } }, keyboardOptions = keyboardOptions, trailingIcon = trailing, shape = RoundedCornerShape(12.dp),
)

@Composable
fun <T> Choice(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onSelect: (T) -> Unit) =
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(palette.track).padding(3.dp)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) palette.thumb else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onSelect(value) }.heightIn(min = 42.dp).padding(horizontal = 4.dp),
                Alignment.Center,
            ) { Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) palette.ink else palette.soft, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }

@Composable
fun Chip(text: String, on: Boolean, arrow: Boolean = false, onPanel: Boolean = false, onClick: () -> Unit) =
    Row(
        Modifier.clip(CircleShape).background(if (on) palette.accentWash else if (onPanel) palette.raised else palette.surface).selectable(on, role = Role.Button, onClick = onClick)
            .heightIn(min = 38.dp).padding(horizontal = 14.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (on) palette.accent else palette.ink, maxLines = 1)
        if (arrow) Glyph(R.drawable.ic_chevron_down, null, tint = if (on) palette.accent else palette.soft, size = 14.dp)
    }

data class Option<T>(val value: T, val title: String, val detail: String? = null)

/** A searchable list to pick one from. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Picker(title: String, options: List<Option<T>>, selected: T?, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = options.size > 8), containerColor = palette.surface) {
        var query by rememberSaveable { mutableStateOf("") }
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (options.size > 8) Entry(query, { query = it }, tr("Search"), Modifier.padding(top = 8.dp))
        }
        val shown = options.filter { query.isBlank() || it.title.contains(query.trim(), true) || it.detail.orEmpty().contains(query.trim(), true) }
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp, top = 8.dp)) {
            items(shown) { option ->
                Row(Modifier.fillMaxWidth().selectable(option.value == selected) { onPick(option.value); onDismiss() }.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(option.title, style = MaterialTheme.typography.bodyLarge)
                        if (option.detail != null) Small(option.detail)
                    }
                    if (option.value == selected) Glyph(R.drawable.ic_checkmark, tr("Selected"), tint = palette.accent)
                }
            }
            if (shown.isEmpty()) item { Body(tr("Nothing matches."), Modifier.padding(20.dp), palette.soft) }
        }
    }
}

/** Asks before something that cannot be taken back. With [check], the user has to tick that it is true first. */
@Composable
fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, check: String? = null, danger: Boolean = false, onConfirm: () -> Unit) {
    var checked by remember { mutableStateOf(check == null) }
    AlertDialog(
        onDismiss, containerColor = palette.surface, title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                if (check != null) CheckRow(check, checked) { checked = it }
            }
        },
        confirmButton = { TextButton({ onDismiss(); onConfirm() }, enabled = checked) { Text(action, color = if (!checked) palette.soft else if (danger) palette.bad else palette.accent) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Not now"), color = palette.soft) } },
    )
}

@Composable
fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).selectable(checked, role = Role.Checkbox) { onChange(!checked) }.padding(vertical = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Checkbox(checked, null, Modifier.padding(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }

@Composable
fun Progress(value: Float?, modifier: Modifier = Modifier) =
    if (value == null) LinearProgressIndicator(modifier.fillMaxWidth(), color = palette.accent, trackColor = palette.raised)
    else LinearProgressIndicator({ value }, modifier.fillMaxWidth(), color = palette.accent, trackColor = palette.raised, drawStopIndicator = {})
