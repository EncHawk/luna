package app.luna.chess.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.Classification

/** The desktop's palette (web/styles/tokens.css). */
private val LightColors = lightColorScheme(
    primary = Color(0xFF5E00FF), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCD4FF), onPrimaryContainer = Color(0xFF24212E),
    secondary = Color(0xFF5200E0), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E0FF), onSecondaryContainer = Color(0xFF24212E),
    tertiary = Color(0xFF00756F), onTertiary = Color.White,
    background = Color(0xFFEDEDF0), onBackground = Color(0xFF24212E),
    surface = Color(0xFFF7F6FB), onSurface = Color(0xFF24212E),
    surfaceVariant = Color(0xFFE9E5F8), onSurfaceVariant = Color(0xFF5D596C),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF4F2FB), surfaceContainerHighest = Color.White,
    outline = Color(0xFF8A859C), outlineVariant = Color(0xFFD6D3E2),
    error = Color(0xFFB3123F),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB5A3FF), onPrimary = Color(0xFF1A0059),
    primaryContainer = Color(0xFF6B3DFF), onPrimaryContainer = Color.White,
    secondary = Color(0xFFB5A3FF), onSecondary = Color(0xFF1A0059),
    secondaryContainer = Color(0xFF3A2B80), onSecondaryContainer = Color(0xFFF4F3FA),
    tertiary = Color(0xFF4FD8CF), onTertiary = Color(0xFF00201E),
    background = Color(0xFF0F0F12), onBackground = Color(0xFFF4F3FA),
    surface = Color(0xFF0F0F12), onSurface = Color(0xFFF4F3FA),
    surfaceVariant = Color(0xFF302E3A), onSurfaceVariant = Color(0xFFAEABBD),
    surfaceContainerLowest = Color(0xFF0F0F12), surfaceContainerLow = Color(0xFF1A1A1F), surfaceContainer = Color(0xFF1A1A1F),
    surfaceContainerHigh = Color(0xFF26252D), surfaceContainerHighest = Color(0xFF26252D),
    outline = Color(0xFF7D798E), outlineVariant = Color(0xFF34323F),
    error = Color(0xFFFF9DB3),
)

private val LunaShapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(22.dp))

private val LunaTypography = Typography().let { t ->
    t.copy(
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    )
}

@Composable
fun isDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun LunaTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isDark(mode)) DarkColors else LightColors, typography = LunaTypography, shapes = LunaShapes, content = content)
}

@Immutable
data class BoardColors(val light: Color, val dark: Color, val lastMove: Color, val selected: Color, val highlight: Color, val coordLight: Color, val coordDark: Color)

fun boardColors(theme: BoardTheme): BoardColors {
    val light = Color(0xFF000000 or theme.light.toLong())
    val dark = Color(0xFF000000 or theme.dark.toLong())
    val mark = Color(0xFF000000 or theme.lastMove.toLong())
    return BoardColors(light, dark, mark.copy(alpha = 0.62f), mark.copy(alpha = 0.85f), Color(0x998E5BD8), coordLight = dark, coordDark = light)
}

object ArrowColors {
    /** Whatever Stockfish suggests is light blue everywhere: its best move, its other lines and their rows. */
    val Engine = Color(0xFF5CC3FF)
    val Best = Engine.copy(alpha = 0.9f)
    val Alt = Best
    val Threat = Color(0xCCD64545)
    val Claim = Color(0xCC8E5BD8)
    val Human = Color(0xCCE38B2C)
    val Guess = Color(0xCC4C5FD5)
}

fun classificationColor(c: Classification): Color = when (c) {
    Classification.BEST, Classification.ONLY_MOVE -> Color(0xFF3BA55C)
    Classification.GOOD -> Color(0xFF7DA34F)
    Classification.INACCURACY -> Color(0xFFE0B43A)
    Classification.MISTAKE -> Color(0xFFE3812C)
    Classification.BLUNDER -> Color(0xFFE0406B)
}
