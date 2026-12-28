package io.github.livetranslate.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.livetranslate.AppViewModel
import io.github.livetranslate.R
import io.github.livetranslate.SpeechModel
import io.github.livetranslate.UiText
import io.github.livetranslate.formatBytes

@Composable
fun UiText.string(): String = stringResource(id, *args)

@Composable
private fun Page(title: String, text: String, content: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
        ) {
            Logo(56)
            Spacer(Modifier.height(24.dp))
            Text(title, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.height(12.dp))
            Body(text)
            Spacer(Modifier.height(28.dp))
            content()
        }
    }
}

@Composable
private fun Body(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, fontSize = 16.sp, lineHeight = 23.sp, color = color)

@Composable
fun SetupScreen(vm: AppViewModel, model: SpeechModel, openAppSettings: () -> Unit) {
    val context = LocalContext.current
    val total = vm.totalBytes(model)
    val download = vm.download
    if (vm.canTalk) BackHandler { vm.leaveSetup() }

    val missing = vm.missingBytes(model)
    Page(
        stringResource(if (vm.canTalk) R.string.setup_more_title else R.string.setup_title),
        if (vm.canTalk) stringResource(R.string.setup_more_text, stringResource(model.title), stringResource(model.hint), formatBytes(context, missing))
        else stringResource(R.string.setup_text, formatBytes(context, total)),
    ) {
        if (download.running || download.doneBytes > 0) {
            LinearProgressIndicator(
                progress = { (download.doneBytes.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(10.dp))
            Body(
                if (download.checking) stringResource(R.string.setup_checking)
                else stringResource(R.string.setup_progress, formatBytes(context, download.doneBytes), formatBytes(context, total)),
            )
            Spacer(Modifier.height(16.dp))
        }
        download.error?.let {
            Body(it.string(), MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(16.dp))
        }
        when {
            download.running -> {
                Body(stringResource(R.string.setup_keep_open))
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = { vm.pauseDownload(model) }) { Text(stringResource(R.string.setup_cancel)) }
            }
            vm.networkBlocked -> {
                Body(stringResource(R.string.setup_blocked))
                Spacer(Modifier.height(16.dp))
                WideButton(stringResource(R.string.open_settings), openAppSettings)
            }
            else -> WideButton(
                if (vm.unfinished == model) stringResource(R.string.setup_resume)
                else stringResource(R.string.setup_start, formatBytes(context, missing)),
            ) { vm.startDownload(model) }
        }
        if (vm.canTalk) {
            TextButton(onClick = vm::leaveSetup, Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_back)) }
            if (vm.unfinished == model) {
                TextButton(onClick = { vm.cancelDownload(model) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.setup_discard), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
fun LockNetworkScreen(vm: AppViewModel, openAppSettings: () -> Unit) {
    var noSwitch by rememberSaveable { mutableStateOf(false) }
    Page(stringResource(R.string.lock_title), stringResource(R.string.lock_text)) {
        listOf(R.string.lock_step_1, R.string.lock_step_2, R.string.lock_step_3).forEachIndexed { i, step ->
            Row(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Text("${i + 1}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                }
                Body(stringResource(step), MaterialTheme.colorScheme.onBackground)
            }
        }
        Spacer(Modifier.height(6.dp))
        Body(stringResource(R.string.lock_waiting))
        Spacer(Modifier.height(20.dp))
        WideButton(stringResource(R.string.open_settings), openAppSettings)
        Spacer(Modifier.height(8.dp))
        if (!noSwitch) {
            TextButton(onClick = { noSwitch = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.lock_no_switch)) }
        } else {
            Spacer(Modifier.height(12.dp))
            Body(stringResource(R.string.lock_no_switch_text))
            TextButton(onClick = vm::keepNetwork, Modifier.fillMaxWidth()) { Text(stringResource(R.string.lock_continue)) }
        }
    }
}

@Composable
fun WideButton(text: String, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Logo(size: Int) {
    Box(Modifier.size(size.dp).background(LogoGradient, RoundedCornerShape((size * 0.32f).dp)),
        contentAlignment = Alignment.Center) {
        Text("LT", fontSize = (size * 0.37f).sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}
