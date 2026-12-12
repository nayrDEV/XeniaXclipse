package com.xeniaxclipse.emu.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val XclipseDarkColors = darkColorScheme(
    primary = Color(0xFFFF5277),
    onPrimary = Color(0xFF3E0013),
    primaryContainer = Color(0xFF6B0F28),
    onPrimaryContainer = Color(0xFFFFD9DF),
    secondary = Color(0xFF7FD4FF),
    onSecondary = Color(0xFF003549),
    secondaryContainer = Color(0xFF104B63),
    onSecondaryContainer = Color(0xFFC5E8FF),
    background = Color(0xFF0E1014),
    onBackground = Color(0xFFE7EAF0),
    surface = Color(0xFF14171D),
    onSurface = Color(0xFFE7EAF0),
    surfaceVariant = Color(0xFF1F242E),
    onSurfaceVariant = Color(0xFFA7B0BE),
    outline = Color(0xFF3A4150),
)

private val XclipseLightColors = lightColorScheme(
    primary = Color(0xFFB71C40),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFD9DF),
    onPrimaryContainer = Color(0xFF3E0013),
    secondary = Color(0xFF006488),
    onSecondary = Color.White,
    background = Color(0xFFF6F7FA),
    onBackground = Color(0xFF16191F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF16191F),
    surfaceVariant = Color(0xFFE8ECF2),
    onSurfaceVariant = Color(0xFF47505E),
)

@Composable
fun XeniaXclipseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> XclipseDarkColors
        else -> XclipseLightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
