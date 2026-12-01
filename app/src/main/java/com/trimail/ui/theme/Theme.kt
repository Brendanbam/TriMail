package com.trimail.ui.theme

import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.ThemeMode

/** A brand accent may need a darker/lighter tone to remain readable on a given surface. */
fun Color.readableOn(background: Color): Color = Color(Contrast.readable(toArgb(), background.toArgb()))
fun Color.contrastInk(): Color = Color(Contrast.ink(toArgb()))

/** Account accents: Gmail 1 = blue, Gmail 2 = rose, Yahoo = violet, then extras for renamed/extra accounts. */
object AccountColors {
    val palette = listOf(
        Color(0xFF3B82F6), Color(0xFFF43F5E), Color(0xFF8B5CF6), Color(0xFF10B981),
        Color(0xFFF59E0B), Color(0xFF14B8A6), Color(0xFFEC4899), Color(0xFF64748B),
    )
    fun of(index: Int) = palette[((index % palette.size) + palette.size) % palette.size]
    fun argb(index: Int) = of(index).toArgb()
}

fun Category.color(): Color = when (this) {
    Category.PRIMARY -> Color(0xFF3B82F6)
    Category.RECEIPTS -> Color(0xFF10B981)
    Category.BILLS -> Color(0xFFF59E0B)
    Category.NEWSLETTERS -> Color(0xFFA855F7)
}

/** Surface tokens for the Command Deck look that Material's ColorScheme doesn't model directly. */
@Immutable
data class DeckColors(
    val isDark: Boolean,
    val background: Color,
    val card: Color,
    val elevated: Color,
    val border: Color,
    val textMuted: Color,
    val glass: Color,
)

private val Obsidian = DeckColors(
    isDark = true,
    background = Color(0xFF0A0C12),
    card = Color(0xFF121621),
    elevated = Color(0xFF1A2030),
    border = Color.White.copy(alpha = 0.08f),
    textMuted = Color(0xFF8B93A7),
    glass = Color(0xFF1A2030).copy(alpha = 0.97f),
)

private val WarmPaper = DeckColors(
    isDark = false,
    background = Color(0xFFF4F1EA),
    card = Color(0xFFFFFDF9),
    elevated = Color(0xFFEDE8DD),
    border = Color.Black.copy(alpha = 0.08f),
    textMuted = Color(0xFF6B6558),
    glass = Color(0xFFFFFDF9).copy(alpha = 0.97f),
)

val LocalDeck = staticCompositionLocalOf { Obsidian }

object Deck {
    val colors: DeckColors @Composable get() = LocalDeck.current
    val cardShape = RoundedCornerShape(16.dp)
    val containerShape = RoundedCornerShape(20.dp)
    val pillShape = RoundedCornerShape(50)
    val brandGradient = Brush.linearGradient(listOf(Color(0xFF255CC6), Color(0xFF693AC6), Color(0xFFBC2953)))
}

private fun obsidianScheme() = darkColorScheme(
    primary = Color(0xFF7AA2FF),
    onPrimary = Color(0xFF0A0C12),
    secondary = Color(0xFFB39CFF),
    tertiary = Color(0xFFFF8FA3),
    background = Obsidian.background,
    onBackground = Color(0xFFE7EAF2),
    surface = Obsidian.card,
    onSurface = Color(0xFFE7EAF2),
    surfaceVariant = Obsidian.elevated,
    onSurfaceVariant = Obsidian.textMuted,
    surfaceContainer = Obsidian.card,
    surfaceContainerHigh = Obsidian.elevated,
    surfaceContainerHighest = Color(0xFF222A3D),
    surfaceContainerLow = Color(0xFF0F121A),
    secondaryContainer = Color(0xFF242C42),
    onSecondaryContainer = Color(0xFFE7EAF2),
    tertiaryContainer = Color(0xFF2A2140),
    onTertiaryContainer = Color(0xFFE7DEFF),
    outline = Color(0xFF3A4256),
    outlineVariant = Color.White.copy(alpha = 0.08f),
)

private fun paperScheme() = lightColorScheme(
    primary = Color(0xFF2F5BD3),
    onPrimary = Color.White,
    secondary = Color(0xFF6D4FD8),
    tertiary = Color(0xFFD23A5A),
    background = WarmPaper.background,
    onBackground = Color(0xFF1E1B16),
    surface = WarmPaper.card,
    onSurface = Color(0xFF1E1B16),
    surfaceVariant = WarmPaper.elevated,
    onSurfaceVariant = WarmPaper.textMuted,
    surfaceContainer = WarmPaper.card,
    surfaceContainerHigh = WarmPaper.elevated,
    surfaceContainerHighest = Color(0xFFE4DED1),
    surfaceContainerLow = Color(0xFFF8F5EF),
    secondaryContainer = Color(0xFFE6E0F5),
    onSecondaryContainer = Color(0xFF1E1B16),
    tertiaryContainer = Color(0xFFF3E3EA),
    onTertiaryContainer = Color(0xFF3A1020),
    outline = Color(0xFFBDB5A6),
    outlineVariant = Color.Black.copy(alpha = 0.08f),
)

@Composable
fun isDeckDark(settings: AppSettings): Boolean = when (settings.themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun TriMailTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = isDeckDark(settings)
    val base = if (dark) obsidianScheme() else paperScheme()
    // Dynamic color only tints the accents; the Obsidian / Warm Paper surfaces stay put.
    val scheme = if (settings.dynamicColor && Build.VERSION.SDK_INT >= 31) {
        val dyn = if (dark) dynamicDarkColorScheme(LocalContext.current) else dynamicLightColorScheme(LocalContext.current)
        base.copy(primary = dyn.primary, onPrimary = dyn.onPrimary, secondary = dyn.secondary, tertiary = dyn.tertiary)
    } else base
    CompositionLocalProvider(LocalDeck provides if (dark) Obsidian else WarmPaper) {
        MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
    }
}

/** Colour-coded pill showing which account received a message. */
@Composable
fun AccountBadge(account: MailAccount?, modifier: Modifier = Modifier) {
    if (account == null) return
    val c = AccountColors.of(account.colorIndex)
    val bg = c.copy(alpha = 0.16f).compositeOver(Deck.colors.card)
    Surface(
        color = bg, contentColor = c.readableOn(bg), shape = Deck.pillShape,
        modifier = modifier.border(1.dp, c.copy(alpha = 0.28f), Deck.pillShape),
    ) {
        Text(
            account.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
