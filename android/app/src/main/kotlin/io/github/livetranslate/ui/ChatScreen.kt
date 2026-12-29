package io.github.livetranslate.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.livetranslate.AppViewModel
import io.github.livetranslate.EngineState
import io.github.livetranslate.Message
import io.github.livetranslate.R
import io.github.livetranslate.core.Unwritten
import io.github.livetranslate.core.Utterance
import kotlin.math.roundToInt

@Composable
fun speakerName(vm: AppViewModel, speaker: Int) = vm.names[speaker] ?: stringResource(R.string.speaker_name, speaker)

@Composable
fun ChatScreen(vm: AppViewModel, toggleMicrophone: () -> Unit) {
    var showPeople by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val notice = vm.notice?.string()
    LaunchedEffect(notice) {
        if (notice != null) {
            snackbar.showSnackbar(notice)
            vm.notice = null
        }
    }

    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            Header(vm)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (vm.messages.isEmpty() && !vm.busy && vm.unwritten == null) Empty(vm) else Conversation(vm)
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
            LanguageSwitch(vm)
            Controls(vm, toggleMicrophone) { showPeople = true }
        }
    }

    if (showPeople) PeopleSheet(vm) { showPeople = false }
}

@Composable
private fun Header(vm: AppViewModel) {
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Logo(38)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.app_name), fontSize = 19.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val (label, dot) = when {
                vm.listening -> R.string.status_listening to MaterialTheme.colorScheme.error
                vm.engineState is EngineState.Ready -> R.string.status_ready to ReadyGreen
                vm.engineState is EngineState.Failed -> R.string.status_error to MaterialTheme.colorScheme.error
                else -> R.string.status_loading to muted
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(dot, CircleShape))
                Text(stringResource(label), fontSize = 13.sp, color = muted)
            }
        }
        RoundButton(R.drawable.ic_settings, stringResource(R.string.settings), vm::openSettings, plain = true)
    }
}

@Composable
private fun Empty(vm: AppViewModel) {
    Column(Modifier.fillMaxSize().padding(horizontal = 36.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        val failed = vm.engineState as? EngineState.Failed
        Text(
            stringResource(if (failed != null) R.string.status_error else R.string.empty_title),
            fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(6.dp))
        Text(failed?.reason ?: stringResource(R.string.empty_text), fontSize = 15.sp, lineHeight = 21.sp,
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (failed != null) TextButton(onClick = vm::loadEngine) { Text(stringResource(R.string.retry)) }
    }
}

/** An offset past the end of any bubble, to scroll to its bottom rather than its top. */
private const val FAR_BELOW = 1_000_000

@Composable
private fun Conversation(vm: AppViewModel) {
    val list = rememberLazyListState()
    // Follow the conversation, until the user scrolls up to read; reaching the end follows again.
    var follow by remember { mutableStateOf(true) }
    val dragged by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) follow = false }
    LaunchedEffect(list) { snapshotFlow { list.canScrollForward }.collect { if (!it) follow = true } }
    val busy = vm.busy
    val unwritten = vm.unwritten
    LaunchedEffect(vm.messages.size, busy, unwritten) {
        val last = vm.messages.size - 1 + (if (busy) 1 else 0) + (if (unwritten != null) 1 else 0)
        if (follow && last >= 0) list.animateScrollToItem(last, FAR_BELOW)
    }
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            items(vm.messages, key = { it.id }) { Bubble(vm, it) }
            if (unwritten != null) item(key = "unwritten") { UnwrittenNote(unwritten) }
            if (busy) item(key = "busy") { BusyBubble() }
        }
    }
}

/** As wide as the text needs, leaving a margin on the other side. */
private fun Modifier.bubbleWidth(u: Utterance) =
    (if (u.isRight()) padding(start = 48.dp) else padding(end = 48.dp)).widthIn(max = 480.dp).width(IntrinsicSize.Max)

/** French speakers sit on the right, Hungarian speakers on the left. */
private fun Utterance.isRight() = src == "fr"

@Composable
private fun Bubble(vm: AppViewModel, message: Message) {
    val u = message.utterance
    val color = speakerColor(message.speaker)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (u.isRight()) Alignment.End else Alignment.Start) {
        val name = speakerName(vm, message.speaker)
        Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Avatar(name, color, 20)
            Text(name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = readable(color))
        }
        Spacer(Modifier.height(5.dp))
        val shape = RoundedCornerShape(
            topStart = if (u.isRight()) 20.dp else 6.dp, topEnd = if (u.isRight()) 6.dp else 20.dp,
            bottomStart = 20.dp, bottomEnd = 20.dp,
        )
        Column(
            Modifier.bubbleWidth(u)
                .background(lerp(MaterialTheme.colorScheme.surface, color, 0.16f), shape)
                .border(1.dp, color.copy(alpha = 0.28f), shape)
                .padding(horizontal = 14.dp, vertical = 11.dp),
        ) {
            Text(u.translation, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface)
            HorizontalDivider(Modifier.padding(vertical = 7.dp), color = color.copy(alpha = 0.2f))
            Text(u.text, fontSize = 14.5.sp, lineHeight = 20.sp, color = muted)
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(6.dp)) {
            Text("${u.src.uppercase()} → ${u.tgt.uppercase()} · %.1f s".format(u.latencySeconds), fontSize = 12.sp, color = muted)
            if (u.uncertain) Text(stringResource(R.string.unsure), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = readable(Warning))
        }
        if (message.audio != null) {
            Text(
                stringResource(if (u.src == "fr") R.string.redo_hungarian else R.string.redo_french),
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { vm.redo(message) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Says that something was heard but not written, instead of ignoring it silently. */
@Composable
private fun UnwrittenNote(what: Unwritten) {
    val language = stringResource(if (what.language == "fr") R.string.french else R.string.hungarian)
    Text(stringResource(R.string.unwritten, language, (what.certainty * 100).roundToInt()), Modifier.padding(horizontal = 6.dp),
        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Which language to listen for. */
@Composable
private fun LanguageSwitch(vm: AppViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 26.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        for ((language, label) in listOf("fr" to R.string.french, null to R.string.language_auto, "hu" to R.string.hungarian)) {
            val selected = vm.language == language
            val colors = MaterialTheme.colorScheme
            Text(
                stringResource(label),
                Modifier.clip(CircleShape).background(if (selected) colors.primary else colors.surface)
                    .border(1.dp, if (selected) colors.primary else colors.outlineVariant, CircleShape)
                    .selectable(selected, role = Role.RadioButton) { vm.chooseLanguage(language) }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (selected) colors.onPrimary else colors.onSurface,
            )
        }
    }
}

/** Three dots: somebody is speaking, or their sentence is being written. */
@Composable
private fun BusyBubble() {
    val phase by rememberInfiniteTransition(label = "busy")
        .animateFloat(0f, 3f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "busy")
    val label = stringResource(R.string.busy)
    Row(
        Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp).semantics { contentDescription = label },
        Arrangement.spacedBy(6.dp),
    ) {
        repeat(3) {
            val alpha = if (phase.toInt() == it) 1f else 0.35f
            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha), CircleShape))
        }
    }
}

/** Speaker colours are made for dark backgrounds: darken them a little when used for text on light. */
@Composable
fun readable(color: Color): Color =
    if (MaterialTheme.colorScheme.background.red > 0.5f) lerp(color, Color.Black, 0.35f) else color

@Composable
fun Avatar(name: String, color: Color, size: Int) {
    Box(Modifier.size(size.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase(), fontSize = (size * 0.5f).sp, lineHeight = (size * 0.6f).sp,
            fontWeight = FontWeight.Bold, color = Color.White)
    }
}

@Composable
private fun Controls(vm: AppViewModel, toggleMicrophone: () -> Unit, openPeople: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 16.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        RoundButton(R.drawable.ic_new, stringResource(R.string.new_conversation), vm::newConversation)
        MicrophoneButton(vm, toggleMicrophone)
        Box {
            RoundButton(R.drawable.ic_people, stringResource(R.string.people), openPeople)
            if (vm.speakers.isNotEmpty()) {
                Box(
                    Modifier.align(Alignment.TopEnd).offset(3.dp, (-3).dp).size(20.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${vm.speakers.size}", fontSize = 11.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    }
}

@Composable
private fun MicrophoneButton(vm: AppViewModel, onClick: () -> Unit) {
    val ready = vm.engineState is EngineState.Ready
    val color = when {
        vm.listening -> MaterialTheme.colorScheme.error
        ready -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
        if (vm.listening) {
            val pulse by rememberInfiniteTransition(label = "pulse")
                .animateFloat(0f, 1f, infiniteRepeatable(tween(1600), RepeatMode.Restart), label = "pulse")
            Box(Modifier.size((76 + 20 * pulse).dp).border(2.dp, color.copy(alpha = 1 - pulse), CircleShape))
        }
        if (vm.engineState is EngineState.Loading) CircularProgressIndicator(Modifier.size(84.dp), strokeWidth = 3.dp)
        Box(
            Modifier.size(76.dp).clip(CircleShape).background(color).clickable(ready, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (vm.listening) R.drawable.ic_stop else R.drawable.ic_mic),
                stringResource(if (vm.listening) R.string.mic_stop else R.string.mic_start),
                Modifier.size(30.dp),
                tint = if (ready) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RoundButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, plain: Boolean = false) {
    val background = if (plain) Color.Transparent else MaterialTheme.colorScheme.surface
    val border = if (plain) Color.Transparent else MaterialTheme.colorScheme.outlineVariant
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(background).border(1.dp, border, CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), label, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onBackground)
    }
}
