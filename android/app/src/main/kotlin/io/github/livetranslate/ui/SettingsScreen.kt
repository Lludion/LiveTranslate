package io.github.livetranslate.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.livetranslate.AppViewModel
import io.github.livetranslate.FixedModel
import io.github.livetranslate.MicMode
import io.github.livetranslate.R
import io.github.livetranslate.SpeechModel
import io.github.livetranslate.Tuning
import io.github.livetranslate.core.Settings
import io.github.livetranslate.formatBytes
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(vm: AppViewModel, openAppSettings: () -> Unit) {
    BackHandler(onBack = vm::closeSettings)
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(stringResource(R.string.settings), fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground)
                TextButton(onClick = vm::closeSettings) { Text(stringResource(R.string.settings_done)) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                Hint(stringResource(R.string.settings_live))

                Models(vm)

                Heading(R.string.mic_mode)
                for (mode in MicMode.entries) {
                    Choice(stringResource(mode.title), stringResource(mode.hint), vm.micMode == mode) { vm.chooseMicMode(mode) }
                }

                Heading(R.string.tune_listening)
                Tuning.LISTENING.forEach { TuningSlider(vm, it) }
                Heading(R.string.tune_text)
                Tuning.TEXT.forEach { TuningSlider(vm, it) }
                Heading(R.string.people)
                Tuning.SPEAKERS.forEach { TuningSlider(vm, it) }

                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { vm.changeSettings(Settings()) }, enabled = vm.settings != Settings()) {
                    Text(stringResource(R.string.tune_reset))
                }

                Heading(R.string.network)
                Hint(stringResource(if (vm.networkBlocked) R.string.network_off else R.string.network_on))
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = openAppSettings) { Text(stringResource(R.string.open_settings)) }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
private fun Heading(@StringRes text: Int) = Text(stringResource(text), Modifier.padding(top = 28.dp, bottom = 8.dp),
    fontSize = 17.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)

@Composable
private fun Choice(title: String, hint: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(14.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Column {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Hint(hint)
        }
    }
}

/** What works behind the scenes: the speech models, to choose from, and the fixed ones. */
@Composable
private fun Models(vm: AppViewModel) {
    val context = LocalContext.current
    vm.storeVersion // redraws when files come or go
    for ((language, title) in listOf("fr" to R.string.models_french, "hu" to R.string.models_hungarian)) {
        Heading(title)
        for (model in SpeechModel.of(language)) {
            val used = model == vm.models.french || model == vm.models.hungarian
            val size = vm.size(listOf(model.folder))
            if (size == 0L) continue // the build took it off the list: models/check_direct.py
            val present = vm.present(listOf(model.folder))
            val state = when {
                used -> stringResource(R.string.model_used, formatBytes(context, size))
                present == size -> stringResource(R.string.model_ready, formatBytes(context, size))
                present > 0 -> stringResource(R.string.model_partial, formatBytes(context, present), formatBytes(context, size))
                else -> stringResource(R.string.model_missing, formatBytes(context, size))
            }
            Choice(stringResource(model.title), stringResource(model.hint) + "\n" + state, used) { vm.chooseModel(model) }
            if (present > 0 && model.folder !in vm.models.folders) {
                TextButton(onClick = { vm.deleteModel(model) }) { Text(stringResource(R.string.model_delete, stringResource(model.title))) }
            }
        }
    }
    Heading(R.string.models_fixed)
    for (model in FixedModel.entries) {
        Column(Modifier.padding(vertical = 5.dp)) {
            Text(stringResource(model.job), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground)
            Hint(stringResource(model.title) + if (model.files.isEmpty()) "" else " · " + formatBytes(context, vm.size(model.files)))
        }
    }
}

@Composable
fun TuningSlider(vm: AppViewModel, tuning: Tuning, showHint: Boolean = true) {
    val saved = tuning.get(vm.settings)
    val default = tuning.get(Settings())
    var value by remember(saved) { mutableFloatStateOf(saved.toFloat()) }
    val title = stringResource(tuning.title)
    val off = stringResource(R.string.tune_off)
    fun format(v: Double) = when {
        v == 0.0 -> off
        tuning.step >= 1 -> "%.0f".format(v)
        tuning.step < 0.1 -> "%.2f".format(v)
        else -> "%.1f".format(v)
    } + if (tuning.unit.isEmpty() || v == 0.0) "" else " ${tuning.unit}"

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground)
            Text(
                format(value.toDouble()) + if (saved == default) "" else stringResource(R.string.tune_default, format(default)),
                fontSize = 15.sp,
                color = if (saved == default) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
            )
        }
        if (showHint) Hint(stringResource(tuning.hint))
        Slider(
            value, { value = (it / tuning.step).roundToInt() * tuning.step.toFloat() },
            Modifier.semantics { contentDescription = title },
            valueRange = tuning.range.start.toFloat()..tuning.range.endInclusive.toFloat(),
            onValueChangeFinished = {
                // Back from Float to the exact decimal, so that the default is recognised as such.
                val exact = (value / tuning.step).roundToInt() * tuning.step
                vm.changeSettings(tuning.set(vm.settings, "%.2f".format(java.util.Locale.ROOT, exact).toDouble()))
            },
        )
    }
}
