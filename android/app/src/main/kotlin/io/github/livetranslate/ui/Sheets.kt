package io.github.livetranslate.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.livetranslate.AppViewModel
import io.github.livetranslate.ModelGroup
import io.github.livetranslate.R
import io.github.livetranslate.SpeechModel
import io.github.livetranslate.formatBytes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            content()
        }
    }
}

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontSize = 14.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(top = 22.dp, bottom = 6.dp), fontSize = 15.sp,
    fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)

@Composable
fun PeopleSheet(vm: AppViewModel, onClose: () -> Unit) = Sheet(stringResource(R.string.people), onClose) {
    if (vm.speakers.isEmpty()) {
        Hint(stringResource(R.string.people_none), Modifier.padding(vertical = 20.dp))
    } else {
        Hint(stringResource(R.string.people_hint), Modifier.padding(top = 2.dp, bottom = 10.dp))
        for (speaker in vm.speakers) key(speaker) {
            Person(vm, speaker)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }

    var value by remember { mutableFloatStateOf(vm.threshold.toFloat()) }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) {
        Heading(stringResource(R.string.matching))
        Hint("%.2f".format(value), Modifier.padding(bottom = 6.dp))
    }
    Slider(value, { value = it }, valueRange = 0.5f..0.95f, onValueChangeFinished = { vm.changeThreshold(value.toDouble()) })
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Hint(stringResource(R.string.matching_low))
        Hint(stringResource(R.string.matching_high))
    }
}

@Composable
private fun Person(vm: AppViewModel, speaker: Int) {
    val name = speakerName(vm, speaker)
    val focus = LocalFocusManager.current
    var text by remember(name) { mutableStateOf(name) }
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Avatar(name, speakerColor(speaker), 36)
        Column(Modifier.weight(1f)) {
            BasicTextField(
                text, { text = it },
                Modifier.fillMaxWidth().onFocusChanged {
                    if (focused && !it.isFocused && text != name) vm.rename(speaker, text)
                    focused = it.isFocused
                },
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            )
            val count = vm.messages.count { it.speaker == speaker }
            Hint(pluralStringResource(R.plurals.messages, count, count))
        }
        if (vm.speakers.size > 1) {
            var open by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { open = true }) { Text(stringResource(R.string.merge)) }
                DropdownMenu(open, { open = false }) {
                    for (other in vm.speakers.filter { it != speaker }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.merge_into, speakerName(vm, other))) },
                            onClick = {
                                open = false
                                vm.merge(speaker, other)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsSheet(vm: AppViewModel, openAppSettings: () -> Unit, onClose: () -> Unit) =
    Sheet(stringResource(R.string.settings), onClose) {
        val context = LocalContext.current
        Heading(stringResource(R.string.engine))
        for (model in SpeechModel.entries) {
            val (title, text) = when (model) {
                SpeechModel.FAST -> R.string.engine_fast to stringResource(R.string.engine_fast_text)
                SpeechModel.ACCURATE -> R.string.engine_accurate to stringResource(R.string.engine_accurate_text)
            }
            val size = formatBytes(context, vm.totalBytes(ModelGroup.WHISPER))
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(shape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                    .selectable(vm.speechModel == model, role = Role.RadioButton) {
                        onClose()
                        vm.chooseModel(model)
                    }
                    .padding(14.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                RadioButton(vm.speechModel == model, onClick = null)
                Column {
                    Text(stringResource(title), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Hint(if (vm.isInstalled(model)) text else stringResource(R.string.engine_download, text.trimEnd('.'), size))
                }
            }
        }

        Heading(stringResource(R.string.network))
        Hint(stringResource(if (vm.networkBlocked) R.string.network_off else R.string.network_on))
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = openAppSettings) { Text(stringResource(R.string.open_settings)) }
    }
