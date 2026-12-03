package net.trihardgaming.fuellog.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Amber = Color(0xFFFFB74D)
val Teal = Color(0xFF6FD3C0)
val Bg = Color(0xFF0D1117)
val Surface1 = Color(0xFF161B22)
val Surface2 = Color(0xFF1F2630)
val TextMain = Color(0xFFE6EDF3)
val TextDim = Color(0xFF8B949E)
val Danger = Color(0xFFF85149)

private val scheme = darkColorScheme(
    primary = Amber,
    onPrimary = Color.Black,
    secondary = Teal,
    onSecondary = Color.Black,
    background = Bg,
    onBackground = TextMain,
    surface = Surface1,
    onSurface = TextMain,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextDim,
    error = Danger,
    onError = Color.Black,
    outline = Color(0xFF30363D)
)

@Composable
fun FuelLogTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
