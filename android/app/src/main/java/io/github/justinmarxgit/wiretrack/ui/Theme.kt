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
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.unit.sp
import io.github.justinmarxgit.wiretrack.R
import io.github.justinmarxgit.wiretrack.data.Look

// WireTrack's own look, the same as on the desktop (server/wiretrack/web/app.css): white and cool greys, one green, and a
// dark green bar. Other colours people pick replace the green; the greys stay.
private val Green = Color(0xFF0B6B46)

// (Material finds the text colour by looking the background up in here, so surfaceVariant can't be exactly surfaceContainer.)
private val Light = lightColorScheme(
    primary = Green, onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F1EA), onPrimaryContainer = Color(0xFF14201B),
    secondary = Color(0xFF55635C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3F1EA), onSecondaryContainer = Color(0xFF14201B),
    tertiary = Green, onTertiary = Color.White,
    background = Color.White, onBackground = Color(0xFF14201B),
    surface = Color.White, onSurface = Color(0xFF14201B),
    surfaceVariant = Color(0xFFF2F6F3), onSurfaceVariant = Color(0xFF55635C),
    surfaceBright = Color.White, surfaceDim = Color(0xFFE9EEEB),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF3F6F4), surfaceContainerHigh = Color(0xFFF3F6F4), surfaceContainerHighest = Color(0xFFE9EEEB),
    outline = Color(0xFF7D8B84), outlineVariant = Color(0xFFDCE3DF),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFBE9E7), onErrorContainer = Color(0xFF7A1A14),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5CC797), onPrimary = Color(0xFF00301D),
    primaryContainer = Color(0xFF1C3A2F), onPrimaryContainer = Color(0xFFE4ECE8),
    secondary = Color(0xFF9DACA5), onSecondary = Color(0xFF14201B),
    secondaryContainer = Color(0xFF1C3A2F), onSecondaryContainer = Color(0xFFE4ECE8),
    tertiary = Color(0xFF5CC797), onTertiary = Color(0xFF00301D),
    background = Color(0xFF101614), onBackground = Color(0xFFE4ECE8),
    surface = Color(0xFF101614), onSurface = Color(0xFFE4ECE8),
    surfaceVariant = Color(0xFF1D2724), onSurfaceVariant = Color(0xFF9DACA5),
    surfaceBright = Color(0xFF26322D), surfaceDim = Color(0xFF101614),
    surfaceContainerLowest = Color(0xFF0B100E), surfaceContainerLow = Color(0xFF161E1B),
    surfaceContainer = Color(0xFF161E1B), surfaceContainerHigh = Color(0xFF1D2723), surfaceContainerHighest = Color(0xFF26322D),
    outline = Color(0xFF74837C), outlineVariant = Color(0xFF2C3833),
    error = Color(0xFFF2A49E), onError = Color(0xFF410E0B), errorContainer = Color(0xFF4A1D19), onErrorContainer = Color(0xFFF9DEDC),
)

/** The bar at the top (and the left side of the desktop): dark in both light and dark mode. */
class Shell(val container: Color, val content: Color)

val LocalShell = staticCompositionLocalOf { Shell(Color(0xFF0F3D2E), Color(0xFFE9F3EE)) }

/** Ready-made colours people pick from (name to main colour). */
val PALETTES = linkedMapOf(
    "earth" to Green,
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

/** [c] moved towards [towards] until it can be read on [on]. */
private fun readable(c: Color, on: Color, towards: Color): Color {
    var t = 0f
    while (t < 1f) { val m = lerp(c, towards, t); if (contrast(m, on) >= 4.5) return m; t += 0.05f }
    return towards
}

/** A full set of colours built around one main colour, keeping WireTrack's greys. */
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
    if (dark) {
        val primary = readable(seed, Dark.background, Color.White)
        val chosen = lerp(Dark.background, primary, 0.2f)
        return Dark.copy(primary = primary, onPrimary = lerp(primary, Color.Black, 0.82f), primaryContainer = chosen, secondaryContainer = chosen,
            tertiary = primary)
    }
    val primary = readable(seed, Color.White, Color.Black)
    val chosen = lerp(Color.White, primary, 0.13f)
    return Light.copy(primary = primary, primaryContainer = chosen, secondaryContainer = chosen, tertiary = primary)
}

/** The top bar's colour goes along with the main colour. */
private fun shellFor(look: Look, scheme: ColorScheme, dark: Boolean): Shell {
    val text = Color(0xFFE9F3EE)
    if (look.palette == "earth") return Shell(if (dark) Color(0xFF0B1F18) else Color(0xFF0F3D2E), text)
    if (look.palette == "contrast") return Shell(Color.Black, Color.White)
    val seed = when (look.palette) {
        "phone" -> scheme.primary
        "custom" -> parseColor(look.primary) ?: Green
        else -> PALETTES[look.palette] ?: Green
    }
    return Shell(if (dark) lerp(seed, Color.Black, 0.8f) else lerp(readable(seed, Color.White, Color.Black), Color.Black, 0.5f), Color.White)
}

val Atkinson = FontFamily(Font(R.font.atkinson_regular, FontWeight.Normal), Font(R.font.atkinson_bold, FontWeight.Bold))

private fun variable(res: Int) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { w ->
        Font(res, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
    })

val AtkinsonNext = variable(R.font.atkinson_next)

fun fontFor(name: String): FontFamily = when (name) {
    "next" -> AtkinsonNext
    "atkinson" -> Atkinson
    "lexend" -> variable(R.font.lexend)
    "mono" -> variable(R.font.jetbrains_mono)
    "serif" -> FontFamily.Serif
    "system" -> FontFamily.Default
    else -> AtkinsonNext
}

private fun typography(look: Look): Typography {
    val family = fontFor(look.font)
    val t = Typography()
    // Few sizes, told apart by weight; no extra space between letters
    fun TextStyle.head(size: Int, line: Int) = copy(fontFamily = family, fontWeight = FontWeight.SemiBold, fontSize = size.sp, lineHeight = line.sp,
        letterSpacing = 0.sp)
    fun TextStyle.body() = copy(fontFamily = family, letterSpacing = 0.sp, fontWeight = if (look.boldText) FontWeight.Medium else fontWeight)
    return t.copy(
        displayLarge = t.displayLarge.copy(fontFamily = family), displayMedium = t.displayMedium.copy(fontFamily = family),
        displaySmall = t.displaySmall.copy(fontFamily = family), headlineLarge = t.headlineLarge.head(30, 36),
        headlineMedium = t.headlineMedium.head(26, 32), headlineSmall = t.headlineSmall.head(22, 28),
        titleLarge = t.titleLarge.head(19, 26), titleMedium = t.titleMedium.head(17, 24), titleSmall = t.titleSmall.head(15, 20),
        bodyLarge = t.bodyLarge.body(), bodyMedium = t.bodyMedium.body(), bodySmall = t.bodySmall.body(),
        labelLarge = t.labelLarge.body(), labelMedium = t.labelMedium.body(), labelSmall = t.labelSmall.body(),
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
        "earth" -> if (dark) Dark else Light
        "contrast" -> schemeFor(Color.Black, dark, highContrast = true)
        "custom" -> schemeFor(parseColor(look.primary) ?: Green, dark, false)
        else -> schemeFor(PALETTES[look.palette] ?: Green, dark, false)
    }
}

@Composable
fun WireTrackTheme(look: Look = Look(), content: @Composable () -> Unit) {
    val corners = look.corners.coerceIn(0, 32)
    // Size scales everything (touch targets, spacing, text) the way the phone's display size does
    val scale = when (look.size) { "compact" -> 0.9f; "large" -> 1.15f; else -> 1f }
    val density = LocalDensity.current
    val scheme = colorSchemeFor(look)
    val shell = shellFor(look, scheme, scheme.background.luminance() < 0.5f)
    CompositionLocalProvider(LocalShell provides shell, LocalDensity provides Density(density.density * scale,
        density.fontScale * look.textScale.coerceIn(0.85f, 1.5f))) {
        MaterialTheme(
            colorScheme = scheme,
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
