package com.kiran.nixdeck.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DeckColors = darkColorScheme(
    primary = DeckViolet,
    onPrimary = DeckBackground,
    primaryContainer = DeckViolet,
    onPrimaryContainer = DeckBackground,
    secondary = DeckCyan,
    onSecondary = DeckBackground,
    secondaryContainer = DeckRaised,
    onSecondaryContainer = DeckCyan,
    tertiary = DeckCoral,
    background = DeckBackground,
    onBackground = DeckInk,
    surface = DeckSurface,
    onSurface = DeckInk,
    surfaceVariant = DeckRaised,
    onSurfaceVariant = DeckMuted,
    outline = DeckBorder,
    outlineVariant = DeckBorder,
    error = DeckCoral,
    onError = DeckBackground,
    errorContainer = DeckRaised,
    onErrorContainer = DeckCoral,
)

@Composable
fun NixdeckTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DeckColors,
        typography = Typography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(2.dp),
            small = RoundedCornerShape(2.dp),
            medium = RoundedCornerShape(2.dp),
            large = RoundedCornerShape(2.dp),
            extraLarge = RoundedCornerShape(2.dp),
        ),
        content = content,
    )
}
