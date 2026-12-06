package dev.player.tv.phone

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.player.tv.ui.AppFont

/** Material 3 for the phone and tablet: black for AMOLED, white as the accent (the artwork brings the colour), Manrope. */
private val Scheme: ColorScheme = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    secondary = Color.White,
    onSecondary = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    onSurfaceVariant = Color(0xB3FFFFFF),
    surfaceContainer = Color(0xFF1C1C1E),
    surfaceContainerHigh = Color(0xFF2C2C2E),
    surfaceContainerHighest = Color(0xFF3A3A3C),
    secondaryContainer = Color(0x33FFFFFF),
    onSecondaryContainer = Color.White,
    outlineVariant = Color(0x33FFFFFF),
)

private fun typography(): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = AppFont), displayMedium = base.displayMedium.copy(fontFamily = AppFont),
        displaySmall = base.displaySmall.copy(fontFamily = AppFont), headlineLarge = base.headlineLarge.copy(fontFamily = AppFont),
        headlineMedium = base.headlineMedium.copy(fontFamily = AppFont), headlineSmall = base.headlineSmall.copy(fontFamily = AppFont),
        titleLarge = base.titleLarge.copy(fontFamily = AppFont), titleMedium = base.titleMedium.copy(fontFamily = AppFont),
        titleSmall = base.titleSmall.copy(fontFamily = AppFont), bodyLarge = base.bodyLarge.copy(fontFamily = AppFont),
        bodyMedium = base.bodyMedium.copy(fontFamily = AppFont), bodySmall = base.bodySmall.copy(fontFamily = AppFont),
        labelLarge = base.labelLarge.copy(fontFamily = AppFont), labelMedium = base.labelMedium.copy(fontFamily = AppFont),
        labelSmall = base.labelSmall.copy(fontFamily = AppFont),
    )
}

@Composable
fun PhoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = typography(), content = content)
}
