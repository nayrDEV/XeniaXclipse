package com.xeniaxclipse.emu.ui.emulation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import xendroid.compose.Emulator

/** Pure UTF-16 validation rules for XamShowKeyboardUI prompts (unit-tested). */
object XboxTextInputRules {
    const val DEFAULT_MAX_LENGTH = 64
    const val HARD_MAX_LENGTH = 512

    fun resolveMaxLength(rawMaxLength: Int): Int =
        if (rawMaxLength <= 0) DEFAULT_MAX_LENGTH else rawMaxLength.coerceAtMost(HARD_MAX_LENGTH)

    /** Clamps to UTF-16 code units without splitting a trailing high surrogate. */
    fun clampUtf16(text: String, maxLength: Int): String {
        val limit = resolveMaxLength(maxLength)
        if (text.length <= limit) return text
        val cut = if (limit > 0 && Character.isHighSurrogate(text[limit - 1])) limit - 1 else limit
        return text.substring(0, cut)
    }
}

@Composable
fun XboxKeyboardDialog(
    request: Emulator.KeyboardRequest,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val maxLen = remember(request.id, request.maxLength) {
        XboxTextInputRules.resolveMaxLength(request.maxLength)
    }
    val initial = remember(request.id, request.defaultText, maxLen) {
        XboxTextInputRules.clampUtf16(request.defaultText.orEmpty(), maxLen)
    }
    var fieldValue by remember(request.id) {
        mutableStateOf(TextFieldValue(text = initial, selection = TextRange(initial.length)))
    }
    val focusRequester = remember(request.id) { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(request.id) {
        delay(80)
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    val titleText = request.title?.trim().orEmpty().ifBlank { "Teclado Xbox 360" }
    val descText = request.description?.trim().orEmpty()

    AlertDialog(
        onDismissRequest = {
            keyboardController?.hide()
            onCancel()
        },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = true,
        ),
        title = {
            Text(text = titleText, style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().widthIn(min = 280.dp)) {
                if (descText.isNotEmpty()) {
                    Text(
                        text = descText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = fieldValue,
                    onValueChange = { incoming ->
                        val clamped = XboxTextInputRules.clampUtf16(incoming.text, maxLen)
                        val clampedSelection = TextRange(
                            incoming.selection.start.coerceAtMost(clamped.length),
                            incoming.selection.end.coerceAtMost(clamped.length),
                        )
                        fieldValue = incoming.copy(text = clamped, selection = clampedSelection)
                    },
                    singleLine = true,
                    placeholder = { Text("Digite aqui...") },
                    supportingText = { Text("${fieldValue.text.length} / $maxLen") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            keyboardController?.hide()
                            onSubmit(fieldValue.text)
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    keyboardController?.hide()
                    onSubmit(fieldValue.text)
                },
            ) {
                Text("Confirmar")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    keyboardController?.hide()
                    onCancel()
                },
            ) {
                Text("Cancelar")
            }
        },
    )
}

@Composable
fun XboxMessageBoxDialog(
    request: Emulator.MessageBoxRequest,
    onSelectButton: (Int) -> Unit,
) {
    val buttons = remember(request.id, request.buttons) {
        request.buttons?.map { it.orEmpty().ifBlank { "OK" } }?.takeIf { it.isNotEmpty() }
            ?: listOf("OK")
    }
    val activeIdx = request.activeButton.coerceIn(0, buttons.lastIndex)
    val titleText = request.title?.trim().orEmpty().ifBlank { "Mensagem Xbox 360" }
    val bodyText = request.text?.trim().orEmpty()

    AlertDialog(
        onDismissRequest = { onSelectButton(activeIdx) },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
        title = { Text(text = titleText, style = MaterialTheme.typography.titleMedium) },
        text = {
            if (bodyText.isNotEmpty()) {
                Text(text = bodyText, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons.forEachIndexed { idx, label ->
                    if (idx == activeIdx) {
                        Button(onClick = { onSelectButton(idx) }) { Text(label) }
                    } else {
                        OutlinedButton(onClick = { onSelectButton(idx) }) { Text(label) }
                    }
                }
            }
        },
    )
}

@Composable
fun XboxDiscSwapDialog(
    request: Emulator.DiscSwapRequest,
    onSelectDisc: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val labels = request.discLabels.orEmpty()
    val paths = request.discPaths.orEmpty()
    val count = minOf(labels.size, paths.size)
    val message = request.message?.trim().orEmpty()
        .ifBlank { "Insira o Disco ${request.discNumber} para continuar." }

    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
        title = {
            Text(
                text = "Trocar Disco (Disco ${request.discNumber})",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (request.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                for (i in 0 until count) {
                    val label = labels[i].orEmpty().ifBlank { "Disco ${i + 1}" }
                    val path = paths[i].orEmpty()
                    if (path.isNotBlank()) {
                        Button(
                            onClick = { onSelectDisc(path) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(label)
                        }
                    }
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onCancel) { Text("Cancelar") }
        },
    )
}
