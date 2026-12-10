package app.luna.chess.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.Classification

/** Luna's own palette: moonlit indigo with a warm "moon gold" accent. */
private val Indigo = Color(0xFF4C5FD5)
private val IndigoLight = Color(0xFFB4BEFF)
private val MoonGold = Color(0xFFC9A227)
private val Teal = Color(0xFF2E9C8A)

private val LightColors = lightColorScheme(
    primary = Indigo, onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE1FF), onPrimaryContainer = Color(0xFF0D1859),
    secondary = MoonGold, onSecondary = Color(0xFF241A00),
    secondaryContainer = Color(0xFFFBE7A6), onSecondaryContainer = Color(0xFF241A00),
    tertiary = Teal, onTertiary = Color.White,
    background = Color(0xFFF7F7FB), onBackground = Color(0xFF1A1B22),
    surface = Color(0xFFFBFBFF), onSurface = Color(0xFF1A1B22),
    surfaceVariant = Color(0xFFE3E3EE), onSurfaceVariant = Color(0xFF45465A),
    surfaceContainer = Color(0xFFEEEEF6),
    outline = Color(0xFF767790),
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = IndigoLight, onPrimary = Color(0xFF14207A),
    primaryContainer = Color(0xFF2F3EA0), onPrimaryContainer = Color(0xFFDDE1FF),
    secondary = Color(0xFFE6C55A), onSecondary = Color(0xFF3D2F00),
    secondaryContainer = Color(0xFF574500), onSecondaryContainer = Color(0xFFFBE7A6),
    tertiary = Color(0xFF7FD6C4), onTertiary = Color(0xFF00382F),
    background = Color(0xFF111219), onBackground = Color(0xFFE4E3EC),
    surface = Color(0xFF15161E), onSurface = Color(0xFFE4E3EC),
    surfaceVariant = Color(0xFF2A2B38), onSurfaceVariant = Color(0xFFC6C6D8),
    surfaceContainer = Color(0xFF1E1F29),
    outline = Color(0xFF8F90A8),
    error = Color(0xFFFFB4AB),
)

private val LunaTypography = Typography().let { t ->
    t.copy(
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    )
}

@Composable
fun LunaTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, typography = LunaTypography, content = content)
}

@Immutable
data class BoardColors(val light: Color, val dark: Color, val lastMove: Color, val selected: Color, val highlight: Color, val coordLight: Color, val coordDark: Color)

fun boardColors(theme: BoardTheme): BoardColors = when (theme) {
    BoardTheme.LUNA -> BoardColors(Color(0xFFE4E6F0), Color(0xFF7C86A8), Color(0x66C9A227), Color(0x884C5FD5), Color(0x998E5BD8), Color(0xFF7C86A8), Color(0xFFE4E6F0))
    BoardTheme.GREEN -> BoardColors(Color(0xFFE9EED8), Color(0xFF6E9568), Color(0x66E0C341), Color(0x882E9C8A), Color(0x998E5BD8), Color(0xFF6E9568), Color(0xFFE9EED8))
    BoardTheme.WOOD -> BoardColors(Color(0xFFEAD6B8), Color(0xFFAE7F55), Color(0x66E6C547), Color(0x884C5FD5), Color(0x998E5BD8), Color(0xFFAE7F55), Color(0xFFEAD6B8))
    BoardTheme.BLUE -> BoardColors(Color(0xFFDDE7F3), Color(0xFF6A8CC0), Color(0x66E6C547), Color(0x88C9A227), Color(0x998E5BD8), Color(0xFF6A8CC0), Color(0xFFDDE7F3))
}

object ArrowColors {
    val Best = Color(0xCC3BA55C)
    val Alt = Color(0xCC4A7FD4)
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
    Classification.BLUNDER -> Color(0xFFD64545)
}
