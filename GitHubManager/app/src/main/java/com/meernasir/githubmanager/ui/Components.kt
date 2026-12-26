package com.meernasir.githubmanager.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meernasir.githubmanager.AppDialog
import com.meernasir.githubmanager.AppVM

enum class BtnStyle { Normal, Primary, Danger, Row }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: BtnStyle = BtnStyle.Normal,
    onLong: (() -> Unit)? = null,
    desc: String? = null,
    textSize: Int = 16,
    minHeight: Int = 52
) {
    val p = pal()
    val bg = when (style) {
        BtnStyle.Primary -> p.accent
        BtnStyle.Danger -> p.red
        BtnStyle.Row -> p.row
        BtnStyle.Normal -> p.action
    }
    val fg = when (style) {
        BtnStyle.Primary, BtnStyle.Danger -> p.accentText
        BtnStyle.Row -> p.rowText
        BtnStyle.Normal -> p.actionText
    }
    Box(
        modifier = modifier
            .heightIn(min = minHeight.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .semantics { if (desc != null) contentDescription = desc }
            .combinedClickable(onClick = onClick, onLongClick = onLong, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = if (style == BtnStyle.Row) Alignment.CenterStart else Alignment.Center
    ) {
        Text(
            text,
            color = fg,
            fontSize = textSize.sp,
            textAlign = if (style == BtnStyle.Row) TextAlign.Start else TextAlign.Center
        )
    }
}

/** Full-width list button. */
@Composable
fun RowBtn(text: String, onClick: () -> Unit, onLong: (() -> Unit)? = null, desc: String? = null) {
    AppButton(
        text, onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        style = BtnStyle.Row, onLong = onLong, desc = desc
    )
}

@Composable
fun FullBtn(text: String, onClick: () -> Unit, style: BtnStyle = BtnStyle.Normal, desc: String? = null) {
    AppButton(text, onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), style = style, desc = desc)
}

/** Equal-width button for bottom bars and button rows. */
@Composable
fun RowScope.BarBtn(text: String, onClick: () -> Unit, style: BtnStyle = BtnStyle.Normal, desc: String? = null) {
    AppButton(
        text, onClick,
        modifier = Modifier.weight(1f).padding(horizontal = 2.dp, vertical = 2.dp),
        style = style, desc = desc ?: text, textSize = 13, minHeight = 50
    )
}

@Composable
fun Label(text: String, size: Int = 16, bold: Boolean = false) {
    val p = pal()
    Text(
        text,
        color = p.text,
        fontSize = size.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)
    )
}

@Composable
fun Heading(text: String) {
    val p = pal()
    Text(
        text,
        color = p.text,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)
            .semantics { heading() }
    )
}

@Composable
fun BigText(text: String) {
    val p = pal()
    SelectionContainer {
        Text(text, color = p.text, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp))
    }
}

enum class FieldKind { Plain, Pass, Multi }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    kind: FieldKind = FieldKind.Plain,
    showPassword: Boolean = false
) {
    val p = pal()
    TextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        singleLine = kind != FieldKind.Multi,
        minLines = if (kind == FieldKind.Multi) 8 else 1,
        visualTransformation = if (kind == FieldKind.Pass && !showPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = if (kind == FieldKind.Pass) KeyboardType.Password else KeyboardType.Text
        ),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = p.field,
            unfocusedContainerColor = p.field,
            focusedTextColor = p.text,
            unfocusedTextColor = p.text,
            cursorColor = p.accent,
            focusedLabelColor = p.hint,
            unfocusedLabelColor = p.hint,
            focusedIndicatorColor = p.accent,
            unfocusedIndicatorColor = p.divider
        )
    )
}

@Composable
fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val p = pal()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked, onCheckedChange = onChange,
            colors = CheckboxDefaults.colors(checkedColor = p.accent, uncheckedColor = p.hint, checkmarkColor = p.accentText)
        )
        Text(text, color = p.text, fontSize = 16.sp)
    }
}

/** Standard screen: header, scrolling body, bottom bar (footer buttons + Back). */
@Composable
fun AppScreen(
    vm: AppVM,
    title: String,
    noBack: Boolean = false,
    scroll: Boolean = true,
    footer: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    val p = pal()
    val scrollState = rememberScrollState()
    Column(Modifier.fillMaxSize().background(p.bg).semantics { paneTitle = title }) {
        Text(
            title,
            color = p.headerText,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().background(p.headerBg).padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics { heading() }
        )
        Column(
            (if (scroll) Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState) else Modifier.weight(1f).fillMaxWidth())
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
            content = content
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))
        Row(Modifier.fillMaxWidth().background(p.barBg).padding(horizontal = 4.dp, vertical = 6.dp)) {
            footer()
            if (!noBack) BarBtn("Back", { vm.onBack() }, desc = "Go back")
        }
    }
}

@Composable
fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), content = content)
}

/** A main list button with a small Menu button beside it. */
@Composable
fun ActionRow(main: String, onMain: () -> Unit, onLong: (() -> Unit)?, menuDesc: String, onMenu: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        AppButton(main, onMain, modifier = Modifier.weight(1f).padding(end = 4.dp), style = BtnStyle.Row, onLong = onLong)
        AppButton("Menu", onMenu, modifier = Modifier.widthIn(min = 72.dp), desc = menuDesc)
    }
}

/** All app-wide dialogs and the busy / progress dialog. */
@Composable
fun GlobalDialogs(vm: AppVM) {
    val p = pal()
    val d = vm.dialog
    val busy = vm.busy

    if (d != null) {
        when (d) {
            is AppDialog.Chooser -> {
                AlertDialog(
                    onDismissRequest = { vm.dialog = null },
                    containerColor = p.bg,
                    title = { Text(d.title, color = p.text) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            d.labels.forEachIndexed { i, t ->
                                RowBtn(t, { vm.dialog = null; d.onPick(i + 1) })
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { TextButton(onClick = { vm.dialog = null }) { Text("Cancel", color = p.accent) } }
                )
            }
            is AppDialog.Confirm -> {
                AlertDialog(
                    onDismissRequest = { vm.dialog = null },
                    containerColor = p.bg,
                    title = { Text(d.title, color = p.text) },
                    text = { Text(d.message, color = p.text) },
                    confirmButton = { TextButton(onClick = { vm.dialog = null; d.onYes() }) { Text(d.yes, color = p.accent) } },
                    dismissButton = { TextButton(onClick = { vm.dialog = null }) { Text("Cancel", color = p.accent) } }
                )
            }
            is AppDialog.Ask -> {
                var v by remember(d) { mutableStateOf(d.value) }
                AlertDialog(
                    onDismissRequest = { vm.dialog = null },
                    containerColor = p.bg,
                    title = { Text(d.title, color = p.text) },
                    text = { Field(d.hint, v, { v = it }, if (d.isPass) FieldKind.Pass else FieldKind.Plain) },
                    confirmButton = { TextButton(onClick = { vm.dialog = null; d.onOk(v) }) { Text("OK", color = p.accent) } },
                    dismissButton = { TextButton(onClick = { vm.dialog = null }) { Text("Cancel", color = p.accent) } }
                )
            }
            is AppDialog.Info -> {
                AlertDialog(
                    onDismissRequest = { if (d.cancelable) vm.dialog = null },
                    containerColor = p.bg,
                    title = { Text(d.title, color = p.text) },
                    text = { SelectionContainer { Text(d.message, color = p.text, modifier = Modifier.verticalScroll(rememberScrollState())) } },
                    confirmButton = { TextButton(onClick = { vm.dialog = null; d.onPositive() }) { Text(d.positive, color = p.accent) } },
                    dismissButton = {
                        if (d.negative != null) {
                            TextButton(onClick = { vm.dialog = null; d.onNegative?.invoke() }) { Text(d.negative, color = p.accent) }
                        }
                    }
                )
            }
        }
    }

    if (busy != null) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = p.bg,
            title = null,
            text = {
                Column(Modifier.padding(top = 8.dp)) {
                    Text(busy.message, color = p.text, fontSize = 18.sp)
                    if (busy.progress != null) {
                        Box(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { busy.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(10.dp),
                            color = p.accent,
                            trackColor = p.field
                        )
                        Text(
                            "${(busy.progress * 100).toInt()}%",
                            color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                    if (busy.detail.isNotEmpty()) {
                        Text(busy.detail, color = p.hint, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            },
            confirmButton = {
                if (busy.extraLabel != null) {
                    TextButton(onClick = { busy.onExtra?.invoke() }) { Text(busy.extraLabel, color = p.red) }
                }
            },
            dismissButton = {
                TextButton(onClick = { if (busy.onStop != null) busy.onStop.invoke() else vm.busy = null }) {
                    Text(busy.stopLabel, color = p.accent)
                }
            }
        )
    }
}
