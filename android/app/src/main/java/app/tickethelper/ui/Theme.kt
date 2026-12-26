/** 颜色和字体，和电脑版一致。 */
package app.tickethelper.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.tickethelper.core.Kind

private val LIGHT = lightColorScheme(
    primary = Color(0xFF0B5DA5), secondary = Color(0xFF0B5DA5), onPrimary = Color.White,
    primaryContainer = Color(0xFFD5E6F4), onPrimaryContainer = Color(0xFF0A3558),
    secondaryContainer = Color(0xFFD5E6F4), onSecondaryContainer = Color(0xFF0A3558),
    background = Color(0xFFEBF0F3), onBackground = Color(0xFF17242E),
    surface = Color.White, onSurface = Color(0xFF17242E), onSurfaceVariant = Color(0xFF586B78),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE3EAEE),
    outline = Color(0xFF9DB0BC), outlineVariant = Color(0xFFD2DCE3),
    error = Color(0xFFBD2A1F), tertiaryContainer = Color(0xFFFFF3D6), onTertiaryContainer = Color(0xFF4A3500),
)

private val DARK = darkColorScheme(
    primary = Color(0xFF69B4F2), secondary = Color(0xFF69B4F2), onPrimary = Color(0xFF07131C),
    primaryContainer = Color(0xFF123C5C), onPrimaryContainer = Color(0xFFCFE6F8),
    secondaryContainer = Color(0xFF123C5C), onSecondaryContainer = Color(0xFFCFE6F8),
    background = Color(0xFF0E151A), onBackground = Color(0xFFE3EBF0),
    surface = Color(0xFF172027), onSurface = Color(0xFFE3EBF0), onSurfaceVariant = Color(0xFF97A9B5),
    surfaceContainerLowest = Color(0xFF172027), surfaceContainerLow = Color(0xFF172027), surfaceContainer = Color(0xFF172027),
    surfaceContainerHigh = Color(0xFF1D2830), surfaceContainerHighest = Color(0xFF2B3842),
    outline = Color(0xFF5A6D79), outlineVariant = Color(0xFF2B3842),
    error = Color(0xFFFF8274), tertiaryContainer = Color(0xFF3A2F12), onTertiaryContainer = Color(0xFFF7E3B0),
)

/** 默认字体给英文字母留了间距，汉字用不着。 */
private val TYPE = Typography().run {
    fun TextStyle.tight() = copy(letterSpacing = 0.sp)
    copy(
        titleMedium = titleMedium.tight(), bodyLarge = bodyLarge.tight(), bodyMedium = bodyMedium.tight(),
        bodySmall = bodySmall.tight(), labelLarge = labelLarge.tight(), labelMedium = labelMedium.tight(),
    )
}

@Composable
fun AppTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) = MaterialTheme(if (dark) DARK else LIGHT, typography = TYPE) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, content = content)
}

/** 票面用的纸，每类票一种颜色，深色模式下也不变。 */
class Paper(top: Long, bottom: Long, ink: Long, muted: Long, line: Long, field: Long, accent: Long) {
    val top = Color(top)
    val bottom = Color(bottom)
    val ink = Color(ink)

    val scheme = lightColorScheme(
        primary = Color(accent), onPrimary = Color.White,
        primaryContainer = Color(accent), onPrimaryContainer = Color.White,
        secondaryContainer = Color(bottom), onSecondaryContainer = Color(ink),
        background = Color(top), onBackground = Color(ink),
        surface = Color(field), onSurface = Color(ink), onSurfaceVariant = Color(muted),
        surfaceContainerLowest = Color(field), surfaceContainerLow = Color(field), surfaceContainer = Color(field),
        surfaceContainerHigh = Color(field), surfaceContainerHighest = Color(top),
        outline = Color(line), outlineVariant = Color(line), error = Color(0xFFA8231A),
    )
}

val Kind.paper
    get() = when (this) {
        Kind.SHOW -> SHOW_PAPER
        Kind.PLACE -> PLACE_PAPER
        Kind.RAIL -> RAIL_PAPER
    }
private val SHOW_PAPER = Paper(0xFFFBE7DC, 0xFFF5CFBC, 0xFF35170F, 0xFF774231, 0xFFD9A18B, 0xFFFFF9F5, 0xFFA93214)
private val PLACE_PAPER = Paper(0xFFE6F0DF, 0xFFCDE0C3, 0xFF1A2915, 0xFF47603C, 0xFF9DBB8F, 0xFFF8FBF5, 0xFF2F6B2A)
private val RAIL_PAPER = Paper(0xFFDCECF5, 0xFFC6DEEB, 0xFF13232F, 0xFF435D6D, 0xFF93B8CD, 0xFFF3F9FC, 0xFF0B5DA5)

@Composable
fun PaperTheme(paper: Paper, content: @Composable () -> Unit) = MaterialTheme(paper.scheme) {
    CompositionLocalProvider(LocalContentColor provides paper.ink, content = content)
}

/** 车站大屏的颜色。 */
object Led {
    val back = Color(0xFF101816)
    val line = Color(0xFF25332E)
    val text = Color(0xFFDDE8E2)
    val dim = Color(0xFF8C9E97)
    val green = Color(0xFF62E095)
    val amber = Color(0xFFF7BB45)
}

/** 数字等宽，跳动时不会左右晃。 */
val DIGITS = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp)
