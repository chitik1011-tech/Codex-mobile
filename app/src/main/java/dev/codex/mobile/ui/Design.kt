package dev.codex.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val palette @Composable get() = MaterialTheme.colorScheme
internal val compact = RoundedCornerShape(9.dp)
internal val trayShape = RoundedCornerShape(18.dp)
internal val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp)

@Composable internal fun ClientTheme(theme: Theme, content: @Composable () -> Unit) {
    val dark = theme == Theme.DARK || (theme == Theme.SYSTEM && isSystemInDarkTheme())
    val ink = if (dark) Color(0xfff3f3f3) else Color(0xff171717)
    val background = if (dark) Color(0xff101010) else Color(0xfffbfbfb)
    val sidebar = if (dark) Color(0xff171717) else Color(0xfff4f4f3)
    val tray = if (dark) Color(0xff242424) else Color.White
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = ink, onPrimary = background, surface = background, background = background,
        surfaceTint = Color.Transparent, onSurface = ink, onBackground = ink,
        secondary = if (dark) Color(0xffa7a7a7) else Color(0xff666666),
        onSurfaceVariant = if (dark) Color(0xffdedede) else Color(0xff313131),
        surfaceVariant = sidebar, surfaceContainer = if (dark) Color(0xff0b0b0b) else Color(0xffededeb),
        surfaceContainerHigh = tray, primaryContainer = if (dark) Color(0xff2a2a2a) else Color(0xffe9e9e7),
        secondaryContainer = if (dark) Color(0xff303030) else Color(0xffe8e8e6),
        outline = ink.copy(alpha = .22f), outlineVariant = ink.copy(alpha = .10f)
    )
    MaterialTheme(colorScheme = scheme, typography = Typography(
        titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
        bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
        labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
    ), content = content)
}

@Composable internal fun Glyph(icon: ImageVector, label: String, selected: Boolean = false, onClick: () -> Unit) {
    val modifier = Modifier.size(40.dp).clip(compact).background(if (selected) palette.primaryContainer else Color.Transparent)
        .semantics { contentDescription = label; if (selected) stateDescription = "Selected" }
    IconButton(onClick, modifier) { Icon(icon, null, Modifier.size(20.dp), tint = if (selected) palette.primary else palette.secondary) }
}

@Composable internal fun Label(text: String, modifier: Modifier = Modifier) = Text(text, modifier, color = palette.secondary, style = MaterialTheme.typography.bodySmall)

@Composable internal fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable internal fun Option(text: String, selected: Boolean = false, icon: ImageVector? = null, detail: String = "", click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(compact).background(if (selected) palette.primaryContainer else Color.Transparent).clickable(onClick = click)
        .heightIn(min = 40.dp).padding(horizontal = 9.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.size(18.dp), tint = if (selected) palette.primary else palette.secondary) }
        Text(text, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceVariant)
        if (detail.isNotBlank()) Label(detail)
    }
}

@Composable internal fun Choice(value: String, options: List<String>, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(compact).clickable { expanded = true }.heightIn(min = 40.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(value, Modifier.widthIn(max = 176.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp), tint = palette.secondary)
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.width(240.dp).heightIn(max = 380.dp),
            shape = RoundedCornerShape(14.dp), containerColor = palette.surfaceContainerHigh,
            border = BorderStroke(1.dp, palette.outlineVariant), shadowElevation = 8.dp) {
            options.distinct().forEach { name ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp).clip(compact)
                    .clickable { expanded = false; onPick(name) }.heightIn(min = 40.dp).padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), fontSize = 14.sp)
                    if (value == name) Icon(Icons.Outlined.Check, "Selected", Modifier.size(17.dp))
                }
            }
        }
    }
}

@Composable internal fun Field(label: String, value: String, modifier: Modifier = Modifier, secret: Boolean = false, lines: Int = 1, update: (String) -> Unit) {
    OutlinedTextField(value, update, modifier.fillMaxWidth(), label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }, textStyle = MaterialTheme.typography.bodyMedium,
        shape = compact, singleLine = lines == 1, maxLines = lines, visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = false))
}

@Composable internal fun Turn(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(compact).clickable { change(!enabled) }.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(enabled, change)
    }
}

@Composable internal fun Verify(title: String, body: String, accept: String, cancel: () -> Unit, confirmed: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Heading(title) }, text = { SelectionContainer { Text(body, Modifier.verticalScroll(rememberScrollState()), style = mono) } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } }, confirmButton = { Button(confirmed) { Text(accept) } })
}

@Composable internal fun Prompt(title: String, label: String, initial: String = "", cancel: () -> Unit, submit: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = cancel, title = { Heading(title) }, text = { Field(label, value) { value = it } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } }, confirmButton = { Button({ submit(value.trim()) }, enabled = value.isNotBlank()) { Text("Continue") } })
}

@Composable internal fun Code(text: String) { SelectionContainer { Text(text, Modifier.fillMaxWidth().background(palette.primaryContainer, compact).padding(12.dp), style = mono) } }
