package com.meernasir.githubmanager.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

class Pal(
    val bg: Color, val text: Color,
    val headerBg: Color, val headerText: Color,
    val barBg: Color, val divider: Color,
    val accent: Color, val accentText: Color,
    val row: Color, val rowText: Color,
    val action: Color, val actionText: Color,
    val field: Color, val hint: Color,
    val red: Color
)

val LightPal = Pal(
    bg = Color(255, 255, 255), text = Color(0, 0, 0),
    headerBg = Color(36, 41, 47), headerText = Color(255, 255, 255),
    barBg = Color(243, 245, 247), divider = Color(200, 206, 212),
    accent = Color(31, 111, 235), accentText = Color(255, 255, 255),
    row = Color(227, 242, 253), rowText = Color(0, 0, 0),
    action = Color(207, 216, 220), actionText = Color(0, 0, 0),
    field = Color(238, 238, 238), hint = Color(90, 90, 90),
    red = Color(183, 28, 28)
)

val DarkPal = Pal(
    bg = Color(18, 18, 18), text = Color(255, 255, 255),
    headerBg = Color(28, 33, 40), headerText = Color(255, 255, 255),
    barBg = Color(24, 28, 34), divider = Color(65, 72, 82),
    accent = Color(56, 139, 253), accentText = Color(255, 255, 255),
    row = Color(33, 38, 45), rowText = Color(240, 246, 252),
    action = Color(48, 54, 61), actionText = Color(240, 246, 252),
    field = Color(38, 44, 52), hint = Color(165, 175, 185),
    red = Color(218, 54, 51)
)

val LocalPal = staticCompositionLocalOf { LightPal }

@Composable
fun pal(): Pal = LocalPal.current

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val p = if (dark) DarkPal else LightPal
    val scheme = lightColorScheme(
        primary = p.accent,
        onPrimary = p.accentText,
        background = p.bg,
        onBackground = p.text,
        surface = p.bg,
        onSurface = p.text,
        surfaceVariant = p.field,
        onSurfaceVariant = p.hint,
        secondary = p.accent,
        outline = p.divider
    )
    CompositionLocalProvider(LocalPal provides p) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
