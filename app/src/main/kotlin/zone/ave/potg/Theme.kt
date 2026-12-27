// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Whether Android can take colors from the wallpaper. */
val WALLPAPER_COLORS = Build.VERSION.SDK_INT >= 31

private val Teal = Color(0xFF1F5F5B)

/** For the job screen while the printer is stuck, and after a job has failed. */
val Amber = Color(0xFF8A4600)
val Red = Color(0xFF93251B)

// background is the desk, surface is what lies on it, and primaryContainer is the printer on the job screen.
private val Light = lightColorScheme(
    primary = Teal, onPrimary = Color.White, primaryContainer = Teal, onPrimaryContainer = Color.White,
    secondaryContainer = Color(0xFFE4EBE9), onSecondaryContainer = Color(0xFF14211F),
    background = Color(0xFFE4EBE9), onBackground = Color(0xFF14211F),
    surface = Color(0xFFF3F7F6), onSurface = Color(0xFF14211F), onSurfaceVariant = Color(0xFF4D5F5C),
    surfaceContainerLow = Color(0xFFF3F7F6), surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF3F7F6), surfaceContainerHighest = Color(0xFFE4EBE9),
    outline = Color(0xFF71857F), outlineVariant = Color(0xFFC9D5D2),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8FD0C9), onPrimary = Color(0xFF0B2422), primaryContainer = Teal, onPrimaryContainer = Color.White,
    secondaryContainer = Color(0xFF2A3A37), onSecondaryContainer = Color(0xFFE6EFED),
    background = Color(0xFF0F1917), onBackground = Color(0xFFE6EFED),
    surface = Color(0xFF1B2826), onSurface = Color(0xFFE6EFED), onSurfaceVariant = Color(0xFFA5B8B4),
    surfaceContainerLow = Color(0xFF1B2826), surfaceContainer = Color(0xFF263532), surfaceContainerHigh = Color(0xFF1B2826), surfaceContainerHighest = Color(0xFF2A3A37),
    outline = Color(0xFF7D918D), outlineVariant = Color(0xFF354643),
)

@OptIn(ExperimentalTextApi::class)
private val Schibsted = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
        Font(R.font.schibsted_grotesk, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

private fun style(size: Int, weight: FontWeight, line: Double = 1.35, spacing: Double = 0.0) =
    TextStyle(fontFamily = Schibsted, fontWeight = weight, fontSize = size.sp, lineHeight = (size * line).sp, letterSpacing = spacing.em)

private val Type = Typography(
    headlineMedium = style(28, FontWeight.Bold, 1.15, -0.01),
    titleLarge = style(24, FontWeight.Bold, 1.2, -0.01),
    titleMedium = style(17, FontWeight.SemiBold),
    titleSmall = style(15, FontWeight.SemiBold),
    bodyLarge = style(16, FontWeight.Normal),
    bodyMedium = style(14, FontWeight.Normal),
    bodySmall = style(13, FontWeight.Normal),
    labelLarge = style(16, FontWeight.SemiBold),
)

@Composable
fun PotgTheme(wallpaperColors: Boolean, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        wallpaperColors && Build.VERSION.SDK_INT >= 31 ->
            (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context))
                .let { it.copy(background = it.surfaceContainerHigh, surface = it.surfaceContainerLow) }
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = colors, typography = Type, content = content)
}
