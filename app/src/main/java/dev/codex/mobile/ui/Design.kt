package dev.codex.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val palette @Composable get() = MaterialTheme.colorScheme
internal val compact = RoundedCornerShape(8.dp)
internal val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp)

@Composable internal fun ClientTheme(theme: Theme, content: @Composable () -> Unit) {
    val dark = theme == Theme.DARK || theme == Theme.SYSTEM && isSystemInDarkTheme()
    val ink = if (dark) Color(0xffededed) else Color(0xff0d0d0d)
    val paper = if (dark) Color(0xff212121) else Color.White
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = ink, onPrimary = paper, surface = paper, background = paper, surfaceTint = Color.Transparent,
        onSurface = ink, onBackground = ink,
        secondary = if (dark) Color(0xffb8b8b8) else Color(0xff5f6368),
        onSurfaceVariant = if (dark) Color(0xffdedede) else Color(0xff303030),
        surfaceVariant = if (dark) Color(0xff181818) else Color(0xfffcfcfc),
        surfaceContainer = if (dark) Color.Black else Color(0xfff6f6f6),
        surfaceContainerHigh = if (dark) Color(0xff282828) else Color.White,
        primaryContainer = ink.copy(alpha = if (dark) .08f else .055f),
        outline = ink.copy(alpha = .24f), outlineVariant = ink.copy(alpha = .10f)
    )
    MaterialTheme(colorScheme = scheme, typography = Typography(
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
        bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    ), content = content)
}

@Composable internal fun Glyph(icon: ImageVector, label: String, selected: Boolean = false, onClick: () -> Unit) {
    val modifier = Modifier.size(40.dp).clip(compact)
        .background(if (selected) palette.primaryContainer else Color.Transparent)
        .semantics { if (selected) stateDescription = "Selected" }
    IconButton(onClick, modifier) {
        Icon(icon, label, Modifier.size(20.dp), tint = if (selected) palette.primary else palette.secondary)
    }
}

@Composable internal fun Label(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = palette.secondary, style = MaterialTheme.typography.bodySmall)
}

@Composable internal fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable internal fun Option(text: String, selected: Boolean = false, icon: ImageVector? = null, detail: String = "", click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(compact).background(if (selected) palette.primaryContainer else Color.Transparent)
        .clickable(onClick = click).heightIn(min = 40.dp).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.size(19.dp), tint = palette.secondary) }
        Text(text, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceVariant)
        if (detail.isNotBlank()) Label(detail)
    }
}

@Composable internal fun Choice(value: String, options: List<String>, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(compact).clickable { expanded = true }.heightIn(min = 40.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(value, Modifier.widthIn(max = 156.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp), tint = palette.secondary)
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            options.forEach { name -> DropdownMenuItem(text = { Text(name, fontSize = 14.sp) }, onClick = { expanded = false; onPick(name) }) }
        }
    }
}

@Composable internal fun Field(label: String, value: String, modifier: Modifier = Modifier, secret: Boolean = false, lines: Int = 1, update: (String) -> Unit) {
    OutlinedTextField(value, update, modifier.fillMaxWidth(), label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        textStyle = MaterialTheme.typography.bodyMedium, shape = compact, singleLine = lines == 1, maxLines = lines,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = false))
}

@Composable internal fun Turn(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!enabled) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(enabled, change)
    }
}

@Composable internal fun Verify(title: String, body: String, accept: String, cancel: () -> Unit, confirmed: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Heading(title) },
        text = { SelectionContainer { Text(body, Modifier.verticalScroll(rememberScrollState()), style = mono) } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } }, confirmButton = { Button(confirmed) { Text(accept) } })
}

@Composable internal fun Prompt(title: String, label: String, initial: String = "", cancel: () -> Unit, submit: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = cancel, title = { Heading(title) }, text = { Field(label, value) { value = it } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } },
        confirmButton = { Button({ submit(value.trim()) }, enabled = value.isNotBlank()) { Text("Continue") } })
}

@Composable internal fun Code(text: String) {
    SelectionContainer {
        Text(text, Modifier.fillMaxWidth().background(palette.primaryContainer, compact).padding(12.dp), style = mono)
    }
}
