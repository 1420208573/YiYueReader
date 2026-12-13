package com.yiyue.reader.ui.theme

import android.graphics.Typeface as AndroidTypeface
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Typeface as ComposeTypeface
import androidx.compose.ui.unit.sp
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Immutable
data class YiYuePalette(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val onAccent: Color,
    val divider: Color,
    val quoteBar: Color,
    val badgeBg: Color,
    val badgeFg: Color,
    val isDark: Boolean,
    val surfaceContainerLowest: Color = surface,
    val surfaceContainerLow: Color = background,
    val surfaceContainer: Color = surfaceVariant,
    val surfaceContainerHigh: Color = surfaceVariant,
    val surfaceContainerHighest: Color = divider,
)

private val LightPalette = YiYuePalette(
    background = Color(0xFFFAF8F3),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1EDE4),
    textPrimary = Color(0xFF23221F),
    textSecondary = Color(0xFF6B675F),
    accent = Color(0xFF3A4A40),
    onAccent = Color(0xFFFFFFFF),
    divider = Color(0xFFE4DED2),
    quoteBar = Color(0xFFB0563A),
    badgeBg = Color(0xFFF9E5DE),
    badgeFg = Color(0xFF9E442A),
    isDark = false,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F3EB),
    surfaceContainer = Color(0xFFF1EDE4),
    surfaceContainerHigh = Color(0xFFEAE5D9),
    surfaceContainerHighest = Color(0xFFE2DCD0),
)

private val SepiaPalette = YiYuePalette(
    background = Color(0xFFF3EAD6),
    surface = Color(0xFFFAF3E4),
    surfaceVariant = Color(0xFFE8DEC6),
    textPrimary = Color(0xFF2E251C),
    textSecondary = Color(0xFF736252),
    accent = Color(0xFF8C462A),
    onAccent = Color(0xFFFFFFFF),
    divider = Color(0xFFDBCEB4),
    quoteBar = Color(0xFFB0563A),
    badgeBg = Color(0xFFF0D8C9),
    badgeFg = Color(0xFF7D361C),
    isDark = false,
    surfaceContainerLowest = Color(0xFFFDF8EC),
    surfaceContainerLow = Color(0xFFF6EEDA),
    surfaceContainer = Color(0xFFEEE4CC),
    surfaceContainerHigh = Color(0xFFE6DAC0),
    surfaceContainerHighest = Color(0xFFDDCFB2),
)

private val DarkPalette = YiYuePalette(
    background = Color(0xFF17191E),
    surface = Color(0xFF1F2229),
    surfaceVariant = Color(0xFF282C35),
    textPrimary = Color(0xFFD9DEE7),
    textSecondary = Color(0xFF8E96A4),
    accent = Color(0xFF7AA7FF),
    onAccent = Color(0xFF0E1729),
    divider = Color(0xFF2F343F),
    quoteBar = Color(0xFF6A96E8),
    badgeBg = Color(0xFF2B3548),
    badgeFg = Color(0xFFA6C4FF),
    isDark = true,
    surfaceContainerLowest = Color(0xFF121418),
    surfaceContainerLow = Color(0xFF1B1E24),
    surfaceContainer = Color(0xFF21252D),
    surfaceContainerHigh = Color(0xFF292E38),
    surfaceContainerHighest = Color(0xFF333945),
)

private val OledPalette = YiYuePalette(
    background = Color(0xFF000000),
    surface = Color(0xFF0E1014),
    surfaceVariant = Color(0xFF181B21),
    textPrimary = Color(0xFFC5CAD3),
    textSecondary = Color(0xFF767E8B),
    accent = Color(0xFF7AA7FF),
    onAccent = Color(0xFF071020),
    divider = Color(0xFF22262E),
    quoteBar = Color(0xFF5D89DB),
    badgeBg = Color(0xFF1E283B),
    badgeFg = Color(0xFF9BBBFF),
    isDark = true,
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF090B0E),
    surfaceContainer = Color(0xFF101318),
    surfaceContainerHigh = Color(0xFF181B21),
    surfaceContainerHighest = Color(0xFF22262E),
)

val LocalYiYuePalette = staticCompositionLocalOf { LightPalette }
val LocalReaderFontFamily = staticCompositionLocalOf<FontFamily> { FontFamily.Serif }

fun resolvePalette(mode: ReaderThemeMode, systemDark: Boolean): YiYuePalette = when (mode) {
    ReaderThemeMode.AUTO -> if (systemDark) DarkPalette else LightPalette
    ReaderThemeMode.LIGHT -> LightPalette
    ReaderThemeMode.SEPIA -> SepiaPalette
    ReaderThemeMode.DARK -> DarkPalette
    ReaderThemeMode.OLED -> OledPalette
}

private val customFontCache = LruCache<String, FontFamily>(4)

@Composable
fun rememberReaderFontFamily(font: ReaderFont, customFontPath: String?): FontFamily {
    if (font == ReaderFont.SANS) return FontFamily.SansSerif
    if (font == ReaderFont.SERIF) return FontFamily.Serif

    val path = customFontPath?.takeIf { it.isNotBlank() } ?: return FontFamily.Serif
    customFontCache.get(path)?.let { return it }

    val loaded = produceState<FontFamily>(
        initialValue = FontFamily.Serif,
        key1 = font,
        key2 = customFontPath,
    ) {
        val resolved = withContext(Dispatchers.IO) {
            val file = File(path)
            if (!file.exists() || !file.isFile) {
                null
            } else {
                runCatching {
                    val tf = AndroidTypeface.createFromFile(file)
                    FontFamily(ComposeTypeface(tf))
                }.getOrNull()
            }
        }
        if (resolved != null) {
            customFontCache.put(path, resolved)
            value = resolved
        } else {
            value = FontFamily.Serif
        }
    }
    return loaded.value
}

private val YiYueTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 30.sp),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun YiYueTheme(
    readingPrefs: ReadingPrefs,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val basePalette = remember(readingPrefs.theme, systemDark) {
        resolvePalette(readingPrefs.theme, systemDark)
    }
    // 启用 Material You 动态取色时，仅融合系统壁纸强调色与角标色，阅读画布仍保持温润纸感与高对比护眼
    val palette = remember(basePalette, readingPrefs.dynamicColor, context) {
        if (readingPrefs.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val dyn = if (basePalette.isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            basePalette.copy(
                accent = dyn.primary,
                onAccent = dyn.onPrimary,
                badgeBg = dyn.primaryContainer,
                badgeFg = dyn.onPrimaryContainer,
            )
        } else {
            basePalette
        }
    }
    val readerFontFamily = rememberReaderFontFamily(readingPrefs.font, readingPrefs.customFontPath)

    val colorScheme = if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.badgeBg,
            onPrimaryContainer = palette.badgeFg,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainerLowest = palette.surfaceContainerLowest,
            surfaceContainerLow = palette.surfaceContainerLow,
            surfaceContainer = palette.surfaceContainer,
            surfaceContainerHigh = palette.surfaceContainerHigh,
            surfaceContainerHighest = palette.surfaceContainerHighest,
            outline = palette.divider,
            outlineVariant = palette.divider,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.badgeBg,
            onPrimaryContainer = palette.badgeFg,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainerLowest = palette.surfaceContainerLowest,
            surfaceContainerLow = palette.surfaceContainerLow,
            surfaceContainer = palette.surfaceContainer,
            surfaceContainerHigh = palette.surfaceContainerHigh,
            surfaceContainerHighest = palette.surfaceContainerHighest,
            outline = palette.divider,
            outlineVariant = palette.divider,
        )
    }

    CompositionLocalProvider(
        LocalYiYuePalette provides palette,
        LocalReaderFontFamily provides readerFontFamily,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = YiYueTypography,
            content = content,
        )
    }
}
