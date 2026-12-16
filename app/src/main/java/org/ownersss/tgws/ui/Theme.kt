package org.ownersss.tgws.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import org.ownersss.tgws.Palette

private data class Swatches(
    val bg: Color,
    val ink: Color,
    val dim: Color,
    val panel: Color,
    val high: Color,
    val edge: Color,
    val mint: Color,
    val onmint: Color,
    val green: Color,
    val base: Color,
    val violet: Color,
    val lilac: Color,
    val nav: Color,
    val navicon: Color
)

private fun swatches(palette: Palette, dark: Boolean) = when (palette) {
    Palette.MINT -> if (dark) Swatches(
        bg = Color(0xFF101413),
        ink = Color(0xFFE6EEE9),
        dim = Color(0xFFBACAC4),
        panel = Color(0xFF1B2220),
        high = Color(0xFF28312E),
        edge = Color(0xFF38443E),
        mint = Color(0xFF72F3C6),
        onmint = Color(0xFF00382A),
        green = Color(0xFF8FF6D2),
        base = Color(0xFF163D32),
        violet = Color(0xFFCFC3FF),
        lilac = Color(0xFF332E4A),
        nav = Color(0xFF184D3E),
        navicon = Color(0xFFADF5DD)
    ) else Swatches(
        bg = Color(0xFFF5FAF7),
        ink = Color(0xFF141E1B),
        dim = Color(0xFF485954),
        panel = Color(0xFFE7EFEB),
        high = Color(0xFFDCE8E3),
        edge = Color(0xFFC1D0CA),
        mint = Color(0xFF006B54),
        onmint = Color(0xFFFFFFFF),
        green = Color(0xFF00513E),
        base = Color(0xFFD3F5E6),
        violet = Color(0xFF4E4483),
        lilac = Color(0xFFE9E3FF),
        nav = Color(0xFFBDEBD9),
        navicon = Color(0xFF034939)
    )
    Palette.IRIS -> if (dark) Swatches(
        bg = Color(0xFF131219),
        ink = Color(0xFFEDE9FA),
        dim = Color(0xFFC9C4D6),
        panel = Color(0xFF211F2A),
        high = Color(0xFF332F41),
        edge = Color(0xFF433E52),
        mint = Color(0xFFC5B5FF),
        onmint = Color(0xFF30157D),
        green = Color(0xFFCFBEFF),
        base = Color(0xFF382D57),
        violet = Color(0xFFFFAFCF),
        lilac = Color(0xFF4B293A),
        nav = Color(0xFF463580),
        navicon = Color(0xFFE8DFFF)
    ) else Swatches(
        bg = Color(0xFFFAF8FF),
        ink = Color(0xFF1D1B25),
        dim = Color(0xFF544E60),
        panel = Color(0xFFEFECF7),
        high = Color(0xFFE7E2F2),
        edge = Color(0xFFD7D0E7),
        mint = Color(0xFF6244C8),
        onmint = Color(0xFFFFFFFF),
        green = Color(0xFF4B35A2),
        base = Color(0xFFEAE2FF),
        violet = Color(0xFF843C57),
        lilac = Color(0xFFFFDEEB),
        nav = Color(0xFFE1D8FF),
        navicon = Color(0xFF34117F)
    )
    Palette.SKY -> if (dark) Swatches(
        bg = Color(0xFF0E141B),
        ink = Color(0xFFE7EEFB),
        dim = Color(0xFFC0CCE1),
        panel = Color(0xFF1B2330),
        high = Color(0xFF293346),
        edge = Color(0xFF3C4656),
        mint = Color(0xFF9AC6FF),
        onmint = Color(0xFF002F6A),
        green = Color(0xFFA3CAFF),
        base = Color(0xFF16365B),
        violet = Color(0xFFF7D485),
        lilac = Color(0xFF41341B),
        nav = Color(0xFF234672),
        navicon = Color(0xFFD9E7FF)
    ) else Swatches(
        bg = Color(0xFFF7F9FF),
        ink = Color(0xFF131E29),
        dim = Color(0xFF43546B),
        panel = Color(0xFFEAF0FC),
        high = Color(0xFFDFE8F6),
        edge = Color(0xFFCDD7E8),
        mint = Color(0xFF175AC1),
        onmint = Color(0xFFFFFFFF),
        green = Color(0xFF124697),
        base = Color(0xFFDAE9FF),
        violet = Color(0xFF725009),
        lilac = Color(0xFFFFEDC5),
        nav = Color(0xFFCFE2FF),
        navicon = Color(0xFF102E66)
    )
}

@Composable
private fun fade(color: Color) = animateColorAsState(color, tween(220), label = "Theme").value

@Composable
internal fun ProxyTheme(palette: Palette, dark: Boolean, width: Dp, content: @Composable () -> Unit) {
    val target = remember(palette, dark) { swatches(palette, dark) }
    val defaults = remember(dark) { if (dark) darkColorScheme() else lightColorScheme() }
    val colors = with(target) {
        val surface = fade(bg)
        val text = fade(ink)
        val detail = fade(dim)
        val card = fade(panel)
        val raised = fade(high)
        val accent = fade(mint)
        val container = fade(base)
        val emphasis = fade(green)
        val foreground = fade(onmint)
        defaults.copy(
            background = surface, onBackground = text, surface = surface, onSurface = text,
            surfaceDim = surface, surfaceBright = raised, surfaceTint = accent,
            surfaceContainerLowest = surface, surfaceContainerLow = card, surfaceContainer = card,
            surfaceContainerHigh = raised, surfaceContainerHighest = raised,
            surfaceVariant = raised, onSurfaceVariant = detail, outline = detail, outlineVariant = fade(edge),
            primary = accent, onPrimary = foreground, primaryContainer = container, onPrimaryContainer = emphasis,
            secondary = accent, onSecondary = foreground,
            secondaryContainer = fade(nav), onSecondaryContainer = fade(navicon),
            tertiaryContainer = fade(lilac), onTertiaryContainer = fade(violet)
        )
    }
    val typography = remember(width) {
        val size = (width.value * .089f).coerceIn(27f, 35f)
        Typography(headlineLarge = TextStyle(
            fontSize = size.sp, lineHeight = (size * 1.16f).sp,
            fontWeight = FontWeight(650), letterSpacing = (-1.12).sp
        ))
    }
    MaterialTheme(colorScheme = colors, typography = typography) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}
