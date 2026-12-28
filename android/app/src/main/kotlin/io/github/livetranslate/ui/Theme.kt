package io.github.livetranslate.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView

/** Same palette as desktop/ui/index.html. */
private val Accent = Color(0xFF4F8CFF)
private val Recording = Color(0xFFFF4D5E)

val Warning = Color(0xFFF5B942)
val ReadyGreen = Color(0xFF3ECF8E)
val LogoGradient = Brush.linearGradient(listOf(Accent, Color(0xFF8A5CFF)))

private val SpeakerColors = listOf(
    0xFF4F8CFF, 0xFFFF7A59, 0xFF2FBF71, 0xFFC46BFF, 0xFFF2B41C, 0xFF14B8C4, 0xFFFF5C8A, 0xFF8F9BFF,
).map(::Color)

fun speakerColor(speaker: Int) = SpeakerColors[(speaker - 1).mod(SpeakerColors.size)]

private val Dark = darkColorScheme(
    primary = Accent, onPrimary = Color.White, error = Recording, onError = Color.White,
    background = Color(0xFF0D0F13), onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF161920), onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF1E222B), onSurfaceVariant = Color(0xFF9AA0AB),
    outlineVariant = Color(0xFF2A2F3A), outline = Color(0xFF4A5160),
    surfaceContainer = Color(0xFF1E222B),
)

private val Light = lightColorScheme(
    primary = Color(0xFF2F6FED), onPrimary = Color.White, error = Color(0xFFD9304A), onError = Color.White,
    background = Color(0xFFF4F5F8), onBackground = Color(0xFF14161A),
    surface = Color.White, onSurface = Color(0xFF14161A),
    surfaceVariant = Color(0xFFECEEF3), onSurfaceVariant = Color(0xFF5C6370),
    outlineVariant = Color(0xFFDFE2E8), outline = Color(0xFFB4BAC5),
    surfaceContainer = Color(0xFFECEEF3),
)

@Composable
fun LiveTranslateTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)

@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}
