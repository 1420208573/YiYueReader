package com.yiyue.reader.ui.theme

import android.graphics.Typeface as AndroidTypeface
import android.util.LruCache
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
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
    val palette = remember(readingPrefs.theme, systemDark) {
        resolvePalette(readingPrefs.theme, systemDark)
    }
    val readerFontFamily = rememberReaderFontFamily(readingPrefs.font, readingPrefs.customFontPath)

    val colorScheme = if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.divider,
            outlineVariant = palette.divider,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.textSecondary,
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
