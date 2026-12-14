package dev.folio.scanner.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun MovePageDialog(
    current: Int,
    count: Int,
    dismiss: () -> Unit,
    move: (Int) -> Unit
) {
    var input by rememberSaveable { mutableStateOf("") }
    val destination = input.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        ?.map { it.digitToInt() }?.joinToString("")?.toIntOrNull()?.takeIf { it in 1..count }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        val position = destination ?: return
        keyboard?.hide()
        if (position == current) dismiss() else move(position)
    }

    FolioDialog(
        onDismissRequest = dismiss,
        title = { Text("Move page to") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Current position: $current of $count")
                OutlinedTextField(
                    value = input, onValueChange = { input = it.take(12) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    label = { Text("Page position") }, singleLine = true,
                    supportingText = {
                        Text(if (input.isNotEmpty() && destination == null) "Enter a whole number from 1 to $count."
                            else "Enter a position from 1 to $count.")
                    },
                    isError = input.isNotEmpty() && destination == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() })
                )
                val dialogKeyboard = LocalSoftwareKeyboardController.current
                LaunchedEffect(focus) {
                    focus.requestFocus()
                    withFrameNanos { }
                    dialogKeyboard?.show()
                }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = destination != null) { Text("Move") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
}
