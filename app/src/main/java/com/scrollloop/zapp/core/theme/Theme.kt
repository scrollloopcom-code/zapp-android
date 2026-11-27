package com.scrollloop.zapp.core.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ZappEmerald = Color(0xFF00A884)
val ZappDarkBg = Color(0xFF111B21)
val ZappDarkSurface = Color(0xFF202C33)
val ZappOutgoingBubbleDark = Color(0xFF005C4B)

val ZappLightBg = Color(0xFFFFFFFF)
val ZappLightSurface = Color(0xFFF0F2F5)
val ZappOutgoingBubbleLight = Color(0xFFD9FDD3)
val ZappOnDark = Color(0xFFE9EDEF)
val ZappOnDarkMuted = Color(0xFF8696A0)
val ZappOnLight = Color(0xFF111B21)
val ZappOnLightMuted = Color(0xFF667781)

private val DarkColorScheme = darkColorScheme(
    primary = ZappEmerald,
    onPrimary = Color.White,
    primaryContainer = ZappOutgoingBubbleDark,
    onPrimaryContainer = ZappOnDark,
    secondary = ZappEmerald,
    onSecondary = Color.White,
    background = ZappDarkBg,
    onBackground = ZappOnDark,
    surface = ZappDarkSurface,
    onSurface = ZappOnDark,
    surfaceVariant = ZappDarkSurface,
    onSurfaceVariant = ZappOnDarkMuted
)

private val LightColorScheme = lightColorScheme(
    primary = ZappEmerald,
    onPrimary = Color.White,
    primaryContainer = ZappOutgoingBubbleLight,
    onPrimaryContainer = ZappOnLight,
    secondary = ZappEmerald,
    onSecondary = Color.White,
    background = ZappLightBg,
    onBackground = ZappOnLight,
    surface = ZappLightSurface,
    onSurface = ZappOnLight,
    surfaceVariant = ZappLightSurface,
    onSurfaceVariant = ZappOnLightMuted
)

@Composable
fun ZappTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
