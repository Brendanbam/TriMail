package com.trimail.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.Category
import com.trimail.domain.model.MailAccount
import com.trimail.domain.model.ThemeMode

object AccountColors {
    /** 0 Gmail 1 = blue, 1 Gmail 2 = red, 2 Yahoo = purple, then extras. */
    val palette = listOf(
        Color(0xFF1A73E8), Color(0xFFD93025), Color(0xFF7E3FF2), Color(0xFF188038),
        Color(0xFFE37400), Color(0xFF00897B), Color(0xFFC2185B), Color(0xFF5F6368),
    )
    fun of(index: Int) = palette[((index % palette.size) + palette.size) % palette.size]
    fun argb(index: Int) = of(index).toArgb()
}

fun Category.color(): Color = when (this) {
    Category.PRIMARY -> Color(0xFF1A73E8)
    Category.RECEIPTS -> Color(0xFF188038)
    Category.BILLS -> Color(0xFFE37400)
    Category.NEWSLETTERS -> Color(0xFF8E24AA)
}

private val Light = lightColorScheme(
    primary = Color(0xFF3558C8), secondary = Color(0xFF5B5D72), tertiary = Color(0xFF77536D),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFB5C4FF), secondary = Color(0xFFC4C5DD), tertiary = Color(0xFFE6BAD7),
)

@Composable
fun TriMailTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val ctx = LocalContext.current
    val scheme = when {
        settings.dynamicColor && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Colour-coded pill showing which account received a message. */
@Composable
fun AccountBadge(account: MailAccount?, modifier: Modifier = Modifier) {
    if (account == null) return
    val c = AccountColors.of(account.colorIndex)
    Surface(color = c.copy(alpha = 0.16f), contentColor = c, shape = RoundedCornerShape(50), modifier = modifier) {
        Text(
            account.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
