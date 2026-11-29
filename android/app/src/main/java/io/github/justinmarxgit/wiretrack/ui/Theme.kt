package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// WireTrack's own look: warm paper, ink and a safety-amber accent. Per-person looks come later.
private val Amber = Color(0xFFE8A10F)
private val AmberDeep = Color(0xFF8A5A00)

private val Light = lightColorScheme(
    primary = AmberDeep, onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE0A3), onPrimaryContainer = Color(0xFF2B1A00),
    secondary = Color(0xFF5B5A52), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7E4D8), onSecondaryContainer = Color(0xFF1D1D1B),
    background = Color(0xFFF6F5F1), onBackground = Color(0xFF1D1D1B),
    surface = Color(0xFFF6F5F1), onSurface = Color(0xFF1D1D1B),
    surfaceVariant = Color(0xFFE9E7E0), onSurfaceVariant = Color(0xFF55544E),
    surfaceContainer = Color(0xFFEFEDE6), surfaceContainerHigh = Color(0xFFE9E7E0),
    outline = Color(0xFF8C8A82), outlineVariant = Color(0xFFD6D3CA),
    error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    primary = Amber, onPrimary = Color(0xFF2B1A00),
    primaryContainer = Color(0xFF5E3F00), onPrimaryContainer = Color(0xFFFFE0A3),
    secondary = Color(0xFFC9C6BA), onSecondary = Color(0xFF2F2E2A),
    secondaryContainer = Color(0xFF3A3934), onSecondaryContainer = Color(0xFFECEBE6),
    background = Color(0xFF161614), onBackground = Color(0xFFECEBE6),
    surface = Color(0xFF161614), onSurface = Color(0xFFECEBE6),
    surfaceVariant = Color(0xFF2A2926), onSurfaceVariant = Color(0xFFB5B3AB),
    surfaceContainer = Color(0xFF201F1C), surfaceContainerHigh = Color(0xFF2A2926),
    outline = Color(0xFF8C8A82), outlineVariant = Color(0xFF3E3D38),
    error = Color(0xFFF2B8B5),
)

@Composable
fun WireTrackTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(20.dp),
        ),
        content = content,
    )
}
