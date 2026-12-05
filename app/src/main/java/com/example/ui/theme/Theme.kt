package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.data.prefs.ThemeMode

@Immutable
data class GnExtendedColors(
    val success: Color = TelemetryEmerald,
    val warning: Color = TelemetryAmber,
    val danger: Color = TelemetryCoral,
    val borderSubtle: Color = HairlineSteel,
    val elevatedSurface: Color = ElevatedSteel,
    val cyanMuted: Color = CyanMuted,
    val glassSurface: Color = GlassDarkSurface,
    val glassElevated: Color = GlassDarkElevated,
    val glassSheetSurface: Color = GlassDarkSheetSurface,
    val glassPlayerHud: Color = GlassDarkPlayerHud,
    val glassBorderTop: Color = Color.White.copy(alpha = 0.24f),
    val glassBorderBottom: Color = ElectricCyan.copy(alpha = 0.34f),
    val glassInnerHighlight: Color = Color.White.copy(alpha = 0.14f),
    val accentGradientStart: Color = ElectricCyan,
    val accentGradientEnd: Color = CyanAzureEndDark,
    val ambientGlowTop: Color = AmbientGlowDarkTop,
    val ambientGlowMid: Color = AmbientGlowDarkMid,
    val ambientGlowBottom: Color = AmbientGlowDarkBottom
)

val LocalGnColors = staticCompositionLocalOf { GnExtendedColors() }

private val GnDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = OnCyanInk,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = ElectricCyan,
    secondary = CyanMuted,
    onSecondary = OnCyanInk,
    secondaryContainer = ElevatedSteel,
    onSecondaryContainer = IceWhite,
    tertiary = TelemetryEmerald,
    onTertiary = ObsidianCanvas,
    background = ObsidianCanvas,
    onBackground = IceWhite,
    surface = CarbonPanel,
    onSurface = IceWhite,
    surfaceVariant = ElevatedSteel,
    onSurfaceVariant = CoolSlate,
    outline = HairlineSteel,
    outlineVariant = DimSlate,
    error = TelemetryCoral,
    onError = IceWhite
)

private val GnLightColorScheme = lightColorScheme(
    primary = LightPrimaryCyan,
    onPrimary = LightOnPrimary,
    primaryContainer = LightCyanContainer,
    onPrimaryContainer = LightPrimaryCyan,
    secondary = LightSecondaryCyan,
    onSecondary = LightOnPrimary,
    secondaryContainer = LightElevated,
    onSecondaryContainer = DarkInk,
    tertiary = LightEmerald,
    onTertiary = LightOnPrimary,
    background = LightCanvas,
    onBackground = DarkInk,
    surface = LightPanel,
    onSurface = DarkInk,
    surfaceVariant = LightElevated,
    onSurfaceVariant = SlateInk,
    outline = LightBorder,
    outlineVariant = MutedSlateInk,
    error = LightCoral,
    onError = LightOnPrimary
)

private val GnShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

@Composable
fun GnDownloaderTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> GnDarkColorScheme
        else -> GnLightColorScheme
    }

    val extendedColors = if (isDark) {
        GnExtendedColors(
            success = TelemetryEmerald,
            warning = TelemetryAmber,
            danger = TelemetryCoral,
            borderSubtle = HairlineSteel,
            elevatedSurface = ElevatedSteel,
            cyanMuted = CyanMuted,
            glassSurface = GlassDarkSurface,
            glassElevated = GlassDarkElevated,
            glassSheetSurface = GlassDarkSheetSurface,
            glassPlayerHud = GlassDarkPlayerHud,
            glassBorderTop = Color.White.copy(alpha = 0.24f),
            glassBorderBottom = colorScheme.primary.copy(alpha = 0.34f),
            glassInnerHighlight = Color.White.copy(alpha = 0.14f),
            accentGradientStart = colorScheme.primary,
            accentGradientEnd = CyanAzureEndDark,
            ambientGlowTop = if (dynamicColor) colorScheme.primary.copy(alpha = 0.24f) else AmbientGlowDarkTop,
            ambientGlowMid = if (dynamicColor) colorScheme.secondary.copy(alpha = 0.18f) else AmbientGlowDarkMid,
            ambientGlowBottom = if (dynamicColor) colorScheme.tertiary.copy(alpha = 0.18f) else AmbientGlowDarkBottom
        )
    } else {
        GnExtendedColors(
            success = LightEmerald,
            warning = LightAmber,
            danger = LightCoral,
            borderSubtle = LightBorder,
            elevatedSurface = LightElevated,
            cyanMuted = LightSecondaryCyan,
            glassSurface = GlassLightSurface,
            glassElevated = GlassLightElevated,
            glassSheetSurface = GlassLightSheetSurface,
            glassPlayerHud = GlassLightPlayerHud,
            glassBorderTop = Color.White.copy(alpha = 0.94f),
            glassBorderBottom = colorScheme.primary.copy(alpha = 0.28f),
            glassInnerHighlight = Color.White.copy(alpha = 0.72f),
            accentGradientStart = colorScheme.primary,
            accentGradientEnd = CyanAzureEndLight,
            ambientGlowTop = if (dynamicColor) colorScheme.primary.copy(alpha = 0.15f) else AmbientGlowLightTop,
            ambientGlowMid = if (dynamicColor) colorScheme.secondary.copy(alpha = 0.12f) else AmbientGlowLightMid,
            ambientGlowBottom = if (dynamicColor) colorScheme.tertiary.copy(alpha = 0.12f) else AmbientGlowLightBottom
        )
    }

    CompositionLocalProvider(LocalGnColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = GnShapes,
            content = content
        )
    }
}

val MaterialTheme.gnColors: GnExtendedColors
    @Composable
    get() = LocalGnColors.current
