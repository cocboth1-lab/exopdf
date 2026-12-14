package app.exopdf.ui

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.exopdf.R

/**
 * Colour tokens. Library tokens (Porcelain, Paper, Ink...) and workbench tokens (Bench...)
 * switch between the Light and Night palettes; [Chrome] and the accents stay the same.
 */
object Exo {
    /** True when the app is showing the Night palette. Snapshot state, so screens redraw on change. */
    var dark by androidx.compose.runtime.mutableStateOf(false)

    private fun pick(light: Long, night: Long) = Color(if (dark) night else light)

    // Library
    val Porcelain get() = pick(0xFFEEF1F6, 0xFF151925)
    val Paper get() = pick(0xFFFFFFFF, 0xFF1F2537)
    val Raise get() = pick(0xFFFFFFFF, 0xFF283048)
    val Ink get() = pick(0xFF1B2236, 0xFFE6E9F2)
    /** Content on an Ink-filled surface (selected chips, the Open button). */
    val OnInk get() = pick(0xFFFFFFFF, 0xFF151925)
    val Ink2 get() = pick(0xFF4A536B, 0xFFB3BAD0)
    val Mist get() = pick(0xFF8A93AB, 0xFF8790AB)
    val Line get() = pick(0xFFDCE1EA, 0xFF2D3550)
    val Cobalt get() = pick(0xFF3346F0, 0xFF4F5EFF)
    val CobaltSoft get() = pick(0xFFE3E7FF, 0xFF283066)
    val WarnBg get() = pick(0xFFFFF6D6, 0xFF3A3317)
    val WarnText get() = pick(0xFF5C4A00, 0xFFF2DD8A)

    // Workbench (editor)
    val Bench get() = pick(0xFFE2E6EE, 0xFF262C3F)
    /** Top bar and mode tabs. */
    val BenchBar get() = pick(0xFFFFFFFF, 0xFF262C3F)
    val Bench2 get() = pick(0xFFF4F6FA, 0xFF31384E)
    val Bench3 get() = pick(0xFFE3E7FF, 0xFF3E4660)
    /** Text/icon on a [Bench3] (selected) control. */
    val BenchOn get() = pick(0xFF3346F0, 0xFFFFFFFF)
    val BenchRail get() = pick(0xFFFFFFFF, 0xFF1E2333)
    val BenchText get() = pick(0xFF1B2236, 0xFFE6E9F2)
    val BenchMuted get() = pick(0xFF6B7590, 0xFF9AA3BC)
    val BenchLine get() = pick(0xFFDCE1EA, 0xFF353C52)
    val BenchGlow get() = pick(0xFFEDF0F6, 0xFF2C3247)
    val Hud get() = pick(0xEBFFFFFF, 0xB30E1017)

    // The same in both modes
    /** Floating toolbars and pills: always dark so they stand out against the page. */
    val Chrome = Color(0xFF1B2236)
    val Marker = Color(0xFFFFD84A)
    val Signal = Color(0xFFE5484D)
    val Online = Color(0xFF5BD08A)
}

@OptIn(ExperimentalTextApi::class)
private fun sg(weight: Int) = Font(
    R.font.schibsted_grotesk,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Schibsted = FontFamily(sg(400), sg(500), sg(600), sg(700), sg(800))

object ExoType {
    val display = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, letterSpacing = (-0.6).sp)
    val brand = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.ExtraBold, fontSize = 21.sp, letterSpacing = (-0.5).sp)
    val title = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.Bold, fontSize = 17.sp, letterSpacing = (-0.15).sp)
    val section = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    val body = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.Normal, fontSize = 14.5.sp)
    val bodyStrong = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    val label = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
    val small = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.Medium, fontSize = 12.5.sp)
    val tiny = TextStyle(fontFamily = Schibsted, fontWeight = FontWeight.SemiBold, fontSize = 10.5.sp)
}

@Composable
fun ExoTheme(dark: Boolean, content: @Composable () -> Unit) {
    if (Exo.dark != dark) Exo.dark = dark
    val scheme = if (dark) androidx.compose.material3.darkColorScheme(
        primary = Exo.Cobalt, onPrimary = Color.White, primaryContainer = Exo.CobaltSoft, secondary = Exo.Ink,
        background = Exo.Porcelain, surface = Exo.Paper, onSurface = Exo.Ink, onBackground = Exo.Ink,
        surfaceVariant = Exo.Raise, onSurfaceVariant = Exo.Ink2, outline = Exo.Line, error = Exo.Signal,
        surfaceContainer = Exo.Raise, surfaceContainerHigh = Exo.Raise, surfaceContainerHighest = Exo.Raise, surfaceContainerLow = Exo.Paper,
    ) else lightColorScheme(
            primary = Exo.Cobalt,
            onPrimary = Color.White,
            primaryContainer = Exo.CobaltSoft,
            secondary = Exo.Ink,
            background = Exo.Porcelain,
            surface = Exo.Paper,
            onSurface = Exo.Ink,
            onBackground = Exo.Ink,
            surfaceVariant = Exo.Porcelain,
            outline = Exo.Line,
            error = Exo.Signal,
        )
    MaterialTheme(
        colorScheme = scheme,
        typography = MaterialTheme.typography.copy(
            bodyLarge = ExoType.body, bodyMedium = ExoType.body, labelLarge = ExoType.bodyStrong,
            titleLarge = ExoType.title, titleMedium = ExoType.section,
        ),
        content = content,
    )
}

/** Sets status/navigation bar icon colour for the current screen. */
@Composable
fun SystemBars(darkBackground: Boolean) {
    val view = LocalView.current
    DisposableEffect(darkBackground) {
        val window = (view.context as? Activity)?.window
        if (window != null) {
            val c = WindowCompat.getInsetsController(window, view)
            c.isAppearanceLightStatusBars = !darkBackground
            c.isAppearanceLightNavigationBars = !darkBackground
        }
        onDispose { }
    }
}
