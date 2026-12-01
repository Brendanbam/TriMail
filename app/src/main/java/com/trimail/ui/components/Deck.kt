package com.trimail.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.trimail.ui.theme.Deck
import com.trimail.ui.theme.readableOn
import com.trimail.ui.theme.contrastInk

/** 20.dp tonal container with a hairline border — the deck's standard panel. */
@Composable
fun DeckCard(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Deck.colors
    val bg = tint?.copy(alpha = if (colors.isDark) 0.10f else 0.08f)?.let { it.compositeOver(colors.card) } ?: colors.card
    Column(
        modifier
            .clip(Deck.containerShape)
            .background(bg)
            .border(1.dp, tint?.copy(alpha = 0.25f) ?: colors.border, Deck.containerShape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(contentPadding),
        content = content,
    )
}

/** Compact status / info pill. */
@Composable
fun StatusPill(text: String, color: Color, icon: ImageVector? = null, modifier: Modifier = Modifier) {
    val bg = color.copy(alpha = 0.14f).compositeOver(Deck.colors.card)
    val fg = color.readableOn(bg)
    Row(
        modifier
            .clip(Deck.pillShape)
            .background(bg)
            .border(1.dp, color.copy(alpha = 0.22f), Deck.pillShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, color = fg, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Tappable pill button. `filled` uses the colour as background, otherwise a tonal outline. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    color: Color = MaterialTheme.colorScheme.primary,
    filled: Boolean = false,
    enabled: Boolean = true,
) {
    val bg = if (filled) color else color.copy(alpha = 0.12f).compositeOver(Deck.colors.card)
    val fg = if (filled) bg.contrastInk() else color.readableOn(bg)
    Row(
        modifier
            .clip(Deck.pillShape)
            .heightIn(min = 48.dp)
            .background(if (enabled) bg else Deck.colors.elevated)
            .border(1.dp, if (filled) Color.Transparent else color.copy(alpha = 0.25f), Deck.pillShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (enabled) fg else Deck.colors.textMuted, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = if (enabled) fg else Deck.colors.textMuted, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** Round icon button on an elevated tonal background. */
@Composable
fun DeckIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val colors = Deck.colors
    Box(
        modifier
            .size(48.dp)
            .clip(Deck.pillShape)
            .background(colors.elevated)
            .border(1.dp, colors.border, Deck.pillShape)
            .combinedClickable(enabled = enabled, role = Role.Button, onClick = onClick, onLongClick = onLongClick, onClickLabel = description),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = if (!enabled) colors.textMuted.copy(alpha = 0.55f) else (tint ?: MaterialTheme.colorScheme.onSurface).readableOn(colors.elevated), modifier = Modifier.size(20.dp))
    }
}

/** Gradient "3M" brand mark. */
@Composable
fun BrandBadge(modifier: Modifier = Modifier) {
    Box(
        modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Deck.brandGradient),
        contentAlignment = Alignment.Center,
    ) {
        Text("3M", color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleSmall)
    }
}

/** Glass-style floating dock item. */
@Composable
fun RowScope.DockItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val active = MaterialTheme.colorScheme.primary
    val color = if (selected) active else Deck.colors.textMuted
    Column(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) active.copy(alpha = 0.14f) else Color.Transparent)
            .heightIn(min = 48.dp)
            .semantics { this.selected = selected }
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = color.readableOn(Deck.colors.glass.copy(alpha = 1f)), modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = color.readableOn(Deck.colors.glass.copy(alpha = 1f)), style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** Centered floating glassmorphic pill dock. */
@Composable
fun FloatingDock(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val colors = Deck.colors
    Surface(
        color = colors.glass,
        shape = RoundedCornerShape(28.dp),
        modifier = modifier
            .shadow(18.dp, RoundedCornerShape(28.dp), ambientColor = Color.Black, spotColor = Color.Black)
            .border(1.dp, colors.border, RoundedCornerShape(28.dp)),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Row(
                Modifier.fillMaxWidth().padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                content = content,
            )
        }
    }
}

/** The gradient Compose pill used in the dock. */
@Composable
fun GradientPill(text: String?, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(Deck.pillShape)
            .background(Deck.brandGradient)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (text == null) 14.dp else 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, if (text == null) "Compose" else null, tint = Color.White, modifier = Modifier.size(18.dp))
        if (text != null) {
            Spacer(Modifier.width(6.dp))
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** Section label used above deck panels. */
@Composable
fun DeckSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = Deck.colors.textMuted,
        modifier = modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
    )
}

/** Simple deck-styled top bar for secondary screens: round back button + title. */
@Composable
fun DeckTopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Deck.colors.background)
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DeckIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack)
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}
