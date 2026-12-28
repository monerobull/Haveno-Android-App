package haveno.mobile.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import haveno.mobile.app.data.Language
import haveno.mobile.app.data.Tongue

/** One accent for actions. Green and red only ever mean buying and selling, or good and bad. */
@Immutable
data class Palette(
    val ground: Color, val surface: Color, val raised: Color, val line: Color,
    val ink: Color, val soft: Color,
    val accent: Color, val onAccent: Color, val accentWash: Color,
    val good: Color, val goodWash: Color,
    val bad: Color, val badWash: Color,
    val warn: Color, val warnWash: Color,
    /** Segmented control: the selected part is always the lighter one. */
    val track: Color, val thumb: Color,
)

private val Light = Palette(
    ground = Color(0xFFF6F6F8), surface = Color(0xFFFFFFFF), raised = Color(0xFFEEEEF2), line = Color(0xFFE2E2E8),
    ink = Color(0xFF17171C), soft = Color(0xFF5C5C68),
    accent = Color(0xFF3D3AA8), onAccent = Color(0xFFFFFFFF), accentWash = Color(0xFFE9E8F8),
    good = Color(0xFF1A7747), goodWash = Color(0xFFE2F3EA),
    bad = Color(0xFFB93425), badWash = Color(0xFFFBE8E5),
    warn = Color(0xFF875700), warnWash = Color(0xFFFBF0D9),
    track = Color(0xFFEAEAEF), thumb = Color(0xFFFFFFFF),
)

private val Dark = Palette(
    ground = Color(0xFF111114), surface = Color(0xFF1B1B20), raised = Color(0xFF27272E), line = Color(0xFF2F2F38),
    ink = Color(0xFFECECF1), soft = Color(0xFFA3A3B0),
    accent = Color(0xFFAAA7F7), onAccent = Color(0xFF17164A), accentWash = Color(0xFF2B2A52),
    good = Color(0xFF63CC93), goodWash = Color(0xFF173221),
    bad = Color(0xFFF28B7D), badWash = Color(0xFF3B1F1C),
    warn = Color(0xFFE8B95C), warnWash = Color(0xFF362A13),
    track = Color(0xFF1F1F25), thumb = Color(0xFF3A3A45),
)

val LocalPalette = staticCompositionLocalOf { Light }
val palette: Palette @Composable get() = LocalPalette.current

/** Digits of equal width, so amounts line up in lists and do not jitter when they change. */
fun TextStyle.figures() = copy(fontFeatureSettings = "tnum")

/** The same character can look different in Chinese and Japanese, so the font has to know the [language]. */
private fun type(language: Language) = Typography().run {
    fun TextStyle.copy(fontSize: TextUnit, lineHeight: TextUnit = this.lineHeight, fontWeight: FontWeight? = this.fontWeight, letterSpacing: TextUnit = this.letterSpacing) =
        this.copy(fontSize = fontSize, lineHeight = lineHeight, fontWeight = fontWeight, letterSpacing = letterSpacing, localeList = LocaleList(language.tag))
    copy(
        headlineMedium = headlineMedium.copy(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        titleLarge = titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.sp, letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(fontSize = 12.5.sp, lineHeight = 17.sp, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(fontSize = 12.5.sp, letterSpacing = 0.sp),
    )
}

@Composable
fun HavenoTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (dark) Dark else Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = p.accent, onPrimary = p.onAccent, primaryContainer = p.accentWash, onPrimaryContainer = p.accent,
        secondary = p.accent, onSecondary = p.onAccent, secondaryContainer = p.accentWash, onSecondaryContainer = p.accent,
        background = p.ground, onBackground = p.ink, surface = p.ground, onSurface = p.ink,
        surfaceVariant = p.raised, onSurfaceVariant = p.soft, surfaceTint = Color.Transparent,
        surfaceContainerLowest = p.surface, surfaceContainerLow = p.surface, surfaceContainer = p.surface,
        surfaceContainerHigh = p.surface, surfaceContainerHighest = p.raised,
        outline = p.soft.copy(alpha = 0.6f), outlineVariant = p.line,
        error = p.bad, onError = if (dark) Color(0xFF3B0F09) else Color.White, errorContainer = p.badWash, onErrorContainer = p.bad,
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(
            colorScheme = scheme, typography = type(Tongue.now),
            shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(18.dp)),
            content = content,
        )
    }
}
