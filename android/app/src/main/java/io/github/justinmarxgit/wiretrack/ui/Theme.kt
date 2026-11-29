package io.github.justinmarxgit.wiretrack.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.R
import io.github.justinmarxgit.wiretrack.data.Look

// WireTrack's own look: warm paper, ink and a safety-amber accent. Everything else is built from a look's colour.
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

/** Ready-made colours people pick from (name to main colour). */
val PALETTES = linkedMapOf(
    "amber" to Color(0xFF8A5A00),
    "ocean" to Color(0xFF1565C0),
    "forest" to Color(0xFF2E7D32),
    "slate" to Color(0xFF455A64),
    "berry" to Color(0xFF8E244D),
    "contrast" to Color(0xFF000000),
)

fun parseColor(hex: String): Color? = runCatching {
    val h = hex.trim().removePrefix("#")
    require(h.length == 6)
    Color(0xFF000000 or h.toLong(16))
}.getOrNull()

fun Color.toHex(): String = "#%06X".format((0xFFFFFF and android.graphics.Color.argb(alpha, red, green, blue)))

/** WCAG contrast ratio between two colours (4.5 or more reads well). */
fun contrast(a: Color, b: Color): Double {
    val la = a.luminance() + 0.05
    val lb = b.luminance() + 0.05
    return maxOf(la, lb) / minOf(la, lb).toDouble()
}

private fun onColor(c: Color) = if (contrast(c, Color.White) >= contrast(c, Color.Black)) Color.White else Color.Black

/** A full set of colours built around one main colour, keeping WireTrack's warm neutral paper. */
private fun schemeFor(seed: Color, dark: Boolean, highContrast: Boolean): ColorScheme {
    if (highContrast) {
        return if (dark) darkColorScheme(
            primary = Color(0xFFFFD600), onPrimary = Color.Black, primaryContainer = Color(0xFF3A3000),
            onPrimaryContainer = Color(0xFFFFF59D), background = Color.Black, onBackground = Color.White,
            surface = Color.Black, onSurface = Color.White, surfaceVariant = Color(0xFF222222),
            onSurfaceVariant = Color(0xFFEEEEEE), surfaceContainer = Color(0xFF111111),
            surfaceContainerHigh = Color(0xFF1C1C1C), outline = Color(0xFFBBBBBB), outlineVariant = Color(0xFF555555),
            secondaryContainer = Color(0xFF333333), onSecondaryContainer = Color.White,
        ) else lightColorScheme(
            primary = Color.Black, onPrimary = Color.White, primaryContainer = Color(0xFFFFD600),
            onPrimaryContainer = Color.Black, background = Color.White, onBackground = Color.Black,
            surface = Color.White, onSurface = Color.Black, surfaceVariant = Color(0xFFEEEEEE),
            onSurfaceVariant = Color(0xFF111111), surfaceContainer = Color(0xFFF4F4F4),
            surfaceContainerHigh = Color(0xFFEAEAEA), outline = Color(0xFF333333), outlineVariant = Color(0xFF999999),
            secondaryContainer = Color(0xFFE0E0E0), onSecondaryContainer = Color.Black,
        )
    }
    val base = if (dark) Dark else Light
    return if (dark) {
        val primary = lerp(seed, Color.White, 0.45f)
        base.copy(primary = primary, onPrimary = onColor(primary),
            primaryContainer = lerp(seed, Color.Black, 0.45f), onPrimaryContainer = lerp(seed, Color.White, 0.8f))
    } else {
        base.copy(primary = seed, onPrimary = onColor(seed),
            primaryContainer = lerp(seed, Color.White, 0.75f), onPrimaryContainer = lerp(seed, Color.Black, 0.6f))
    }
}

val Atkinson = FontFamily(Font(R.font.atkinson_regular, FontWeight.Normal), Font(R.font.atkinson_bold, FontWeight.Bold))

private fun variable(res: Int) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { w ->
        Font(res, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
    })

fun fontFor(name: String): FontFamily = when (name) {
    "atkinson" -> Atkinson
    "lexend" -> variable(R.font.lexend)
    "mono" -> variable(R.font.jetbrains_mono)
    "serif" -> FontFamily.Serif
    else -> FontFamily.Default
}

private fun typography(look: Look): Typography {
    val family = fontFor(look.font)
    val t = Typography()
    fun TextStyle.styled(body: Boolean) = copy(fontFamily = family,
        fontWeight = if (look.boldText && body) FontWeight.Medium else fontWeight)
    return t.copy(
        displayLarge = t.displayLarge.styled(false), displayMedium = t.displayMedium.styled(false),
        displaySmall = t.displaySmall.styled(false), headlineLarge = t.headlineLarge.styled(false),
        headlineMedium = t.headlineMedium.styled(false), headlineSmall = t.headlineSmall.styled(false),
        titleLarge = t.titleLarge.styled(false), titleMedium = t.titleMedium.styled(false),
        titleSmall = t.titleSmall.styled(false), bodyLarge = t.bodyLarge.styled(true),
        bodyMedium = t.bodyMedium.styled(true), bodySmall = t.bodySmall.styled(true),
        labelLarge = t.labelLarge.styled(true), labelMedium = t.labelMedium.styled(true),
        labelSmall = t.labelSmall.styled(true),
    )
}

@Composable
fun colorSchemeFor(look: Look): ColorScheme {
    val dark = when (look.theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val context = LocalContext.current
    return when (look.palette) {
        "phone" -> if (Build.VERSION.SDK_INT >= 31) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) Dark else Light
        "amber" -> if (dark) Dark else Light
        "contrast" -> schemeFor(Color.Black, dark, highContrast = true)
        "custom" -> schemeFor(parseColor(look.primary) ?: AmberDeep, dark, false)
        else -> schemeFor(PALETTES[look.palette] ?: AmberDeep, dark, false)
    }
}

@Composable
fun WireTrackTheme(look: Look = Look(), content: @Composable () -> Unit) {
    val corners = look.corners.coerceIn(0, 32)
    // Size scales everything (touch targets, spacing, text) the way the phone's display size does
    val scale = when (look.size) { "compact" -> 0.9f; "large" -> 1.15f; else -> 1f }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density * scale,
        density.fontScale * look.textScale.coerceIn(0.85f, 1.5f))) {
        MaterialTheme(
            colorScheme = colorSchemeFor(look),
            typography = typography(look),
            shapes = Shapes(
                small = RoundedCornerShape((corners * 0.7f).dp),
                medium = RoundedCornerShape(corners.dp),
                large = RoundedCornerShape((corners * 1.4f).dp),
            ),
            content = content,
        )
    }
}
