package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PlatoDarkColorScheme = darkColorScheme(
    primary = PocketEmerald,
    onPrimary = Color(0xFF04140B),
    primaryContainer = Color(0xFF154731),
    onPrimaryContainer = TextPrimary,
    secondary = CueCyan,
    onSecondary = Color(0xFF051822),
    secondaryContainer = Color(0xFF14384A),
    onSecondaryContainer = TextPrimary,
    tertiary = TargetGold,
    onTertiary = Color(0xFF1E1702),
    background = DeepSlate,
    onBackground = TextPrimary,
    surface = FeltSurface,
    onSurface = TextPrimary,
    surfaceVariant = FeltCard,
    onSurfaceVariant = TextSecondary,
    outline = FeltBorder,
    error = BounceCoral,
    onError = Color(0xFF22050B)
)

@Composable
fun PlatoPoolHelperTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PlatoDarkColorScheme,
        typography = Typography,
        content = content
    )
}
