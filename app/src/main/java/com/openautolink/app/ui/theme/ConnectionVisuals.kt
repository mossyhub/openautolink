package com.openautolink.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

/** Opt-in colors for connection/setup surfaces; not the app-wide Material theme. */
internal object ConnectionVisuals {
    val Surface = Color(0xFF131F31)
    val Text = Color(0xFFF0F5FC)
    val Muted = Color(0xFFB8C8DD)
    val Action = Color(0xFFBCD7FF)
    val OnAction = Color(0xFF112945)
    val Selection = Color(0xFF2A4263)
    val Outline = Color(0xFF8299B4)
    val Divider = Color(0xFF344A65)
    val Attention = Color(0xFFFFCF8F)

    val Scheme = darkColorScheme(
        primary = Action,
        onPrimary = OnAction,
        primaryContainer = Selection,
        onPrimaryContainer = Text,
        secondary = Action,
        secondaryContainer = Selection,
        onSecondaryContainer = Text,
        background = Surface,
        onBackground = Text,
        surface = Surface,
        onSurface = Text,
        surfaceVariant = Selection,
        onSurfaceVariant = Muted,
        surfaceContainer = Color(0xFF1E3049),
        surfaceContainerHigh = Color(0xFF243853),
        outline = Outline,
        outlineVariant = Divider,
        error = Attention,
        onError = Color(0xFF3B260F),
    )
}
