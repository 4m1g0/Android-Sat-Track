package org.androidsat.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Always dark: the globe is on black, and the application is used at night, outdoors.
private val colors = darkColorScheme(
    primary = Color(0xFF8CC8FF), onPrimary = Color(0xFF00325A), primaryContainer = Color(0xFF17456F), onPrimaryContainer = Color(0xFFD3E8FF),
    secondary = Color(0xFFFFC24B), onSecondary = Color(0xFF3F2E00), secondaryContainer = Color(0xFF4A3A10), onSecondaryContainer = Color(0xFFFFE2A8),
    tertiary = Color(0xFF7FDBA6), onTertiary = Color(0xFF00391F),
    background = Color(0xFF0B111A), onBackground = Color(0xFFE2E8F0),
    surface = Color(0xFF0B111A), onSurface = Color(0xFFE2E8F0),
    surfaceVariant = Color(0xFF1B2532), onSurfaceVariant = Color(0xFFA9B6C6),
    surfaceContainerLowest = Color(0xFF070B12), surfaceContainerLow = Color(0xFF101823), surfaceContainer = Color(0xFF141D2A),
    surfaceContainerHigh = Color(0xFF1B2532), surfaceContainerHighest = Color(0xFF24303F),
    outline = Color(0xFF50607A), outlineVariant = Color(0xFF2A3748),
)

@Composable
fun SatTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, content = content)

/** Colour of the maximum elevation of a pass: the higher the better. */
fun elevationColor(el: Double): Color = when {
    el >= 60 -> Color(0xFF7FDBA6)
    el >= 30 -> Color(0xFFC9D86A)
    el >= 10 -> Color(0xFFFFC24B)
    else -> Color(0xFF8A97A8)
}

/** Colour of the age of the elements, in days. */
fun ageColor(days: Double): Color = when {
    days < 3 -> Color(0xFF7FDBA6)
    days < 10 -> Color(0xFFFFC24B)
    else -> Color(0xFFFF8A7A)
}

/** The same colour for a satellite in every screen, from its number. */
fun satelliteColor(noradId: Int): Color = Color.hsl(((noradId * 137.508) % 360).toFloat(), 0.75f, 0.68f)
