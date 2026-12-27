@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.pawnai.assistant.ui.hud

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

/** The page behind everything: the void, faint scanlines. */
fun Modifier.hudPage(): Modifier = background(Pawn.Void).scanlines(0.02f)

/**
 * A HUD panel: dark glass, a 1 dp neon outline in [accent], a thicker accent rule on the left and faint
 * scanlines. The scanlines are one cached path (rebuilt only on resize), so the card costs nothing per frame.
 */
@Composable
fun HudCard(accent: Color, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth()
            .background(Pawn.Panel, HudShape)
            .border(1.dp, accent.copy(alpha = 0.75f), HudShape)
            .neonGlow(accent.copy(alpha = 0.5f), HudShape, 4.dp)
            .drawWithCache {
                val lines = Path()
                val step = 3.dp.toPx()
                var y = 0f
                while (y < size.height) { lines.moveTo(0f, y); lines.lineTo(size.width, y); y += step }
                val rule = 2.dp.toPx()
                val inset = 12.dp.toPx()
                onDrawBehind {
                    drawPath(lines, Color.White.copy(alpha = 0.025f), style = Stroke(width = 1f))
                    drawLine(accent, Offset(rule / 2, inset), Offset(rule / 2, size.height - inset), strokeWidth = rule)
                }
            }
            .padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        content = content,
    )
}

/** A quiet panel, for rows and groups that are not calling for attention. */
fun Modifier.hudPanel(color: Color = Pawn.Line): Modifier = background(Pawn.Panel, HudShape).border(1.dp, color, HudShape)

/**
 * One line of a list: something on the left, a title over a subtitle, something on the right. The [active]
 * one (what is playing, what is picked) is lit.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HudRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    active: Boolean = false,
    dim: Boolean = false,
    color: Color = Pawn.Cyan,
    subtitleColor: Color = Pawn.Muted,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier.fillMaxWidth()
            .let {
                if (onClick == null && onLongClick == null) it else it.combinedClickable(
                    onLongClick = onLongClick?.let { l -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); l() } },
                    onClick = { onClick?.invoke() },
                )
            }
            .background(if (active) color.copy(alpha = 0.08f) else Color.Transparent)
            .heightIn(min = 56.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) { leading(); Spacer(Modifier.width(Space.m)) }
        Column(Modifier.weight(1f)) {
            HudText(title, color = if (active) color else if (dim) Pawn.Muted else Pawn.Text, maxLines = 1)
            if (subtitle.isNotBlank()) HudText(subtitle, color = subtitleColor, style = HudType.small, maxLines = 1)
        }
        trailing?.invoke(this)
    }
}

/** Full-width faint separator. */
@Composable
fun HudRule(color: Color = Pawn.CyanDim) = Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(color.copy(alpha = 0.35f)))

/** A panel that slides up from the bottom. Its content scrolls when it does not fit. */
@Composable
fun HudSheet(onDismiss: () -> Unit, title: String = "", accent: Color = Pawn.Cyan, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = HudLargeShape, containerColor = Pawn.Deck, scrimColor = Pawn.Void.copy(alpha = 0.7f),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 44.dp, height = 3.dp).background(accent.copy(alpha = 0.6f), HudTinyShape)) },
    ) {
        Column(
            Modifier.fillMaxWidth().let { if (scroll) it.verticalScroll(rememberScrollState()) else it }.navigationBarsPadding().padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (title.isNotEmpty()) NeonTitle(title.uppercase(), color = accent, maxLines = 2)
            content()
            Spacer(Modifier.height(Space.m))
        }
    }
}

/** An action in a sheet: icon, words, the whole width to tap. */
@Composable
fun HudAction(icon: ImageVector, text: String, color: Color = Pawn.Text, detail: String = "", enabled: Boolean = true, onClick: () -> Unit) = HudRow(
    text, color = color, active = false, dim = !enabled, subtitle = detail,
    leading = { HudIcon(icon, null, tint = if (enabled) (if (color == Pawn.Text) Pawn.Cyan else color) else Pawn.Muted) },
    onClick = if (enabled) onClick else null,
)

/** A question in the middle of the screen. [confirm] is the button that does it. */
@Composable
fun HudDialog(
    title: String, onDismiss: () -> Unit, confirm: String, onConfirm: () -> Unit, danger: Boolean = false,
    dismiss: String = "Cancel", enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit,
) = Dialog(onDismiss) {
    val accent = if (danger) Pawn.Fault else Pawn.Cyan
    Column(
        Modifier.widthIn(max = 420.dp).background(Pawn.Deck, HudLargeShape).border(1.dp, accent.copy(alpha = 0.8f), HudLargeShape)
            .neonGlow(accent, HudLargeShape, 6.dp).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NeonTitle(title.uppercase(), color = accent, maxLines = 3)
        content()
        Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            HudButton(dismiss, color = Pawn.Muted, quiet = true, onClick = onDismiss)
            HudButton(confirm, danger = danger, enabled = enabled, filled = true, onClick = onConfirm)
        }
    }
}

/** A menu that drops from what was tapped (place it inside the same Box). */
@Composable
fun HudMenu(open: Boolean, onDismiss: () -> Unit, alignment: Alignment = Alignment.TopEnd, content: @Composable ColumnScope.() -> Unit) {
    if (open) Popup(alignment, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Column(
            Modifier.width(IntrinsicSize.Max).widthIn(min = 180.dp, max = 320.dp).heightIn(max = 420.dp).background(Pawn.Deck, HudShape)
                .border(1.dp, Pawn.Cyan.copy(alpha = 0.7f), HudShape).neonGlow(Pawn.Cyan, HudShape, 5.dp)
                .verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
fun HudMenuItem(text: String, icon: ImageVector? = null, selected: Boolean = false, color: Color = if (selected) Pawn.Cyan else Pawn.Text, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onClick).background(if (selected) Pawn.Cyan.copy(alpha = 0.10f) else Color.Transparent).padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (icon != null) { HudIcon(icon, null, tint = color, size = 17.dp); Spacer(Modifier.width(10.dp)) }
    HudText(text, color = color, maxLines = 2)
}

/** A line in a menu that only tells. */
@Composable
fun HudMenuNote(text: String) = HudText(text, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), Pawn.Muted, HudType.small)

/** Nothing here, something broke, or it is on its way: always says what to do next. */
@Composable
fun HudState(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, color: Color = Pawn.Muted, detail: String = "", action: String = "", onAction: () -> Unit = {}) = Column(
    modifier.fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s),
) {
    if (icon != null) HudIcon(icon, null, tint = color, size = 34.dp)
    HudText(text, color = color, textAlign = TextAlign.Center)
    if (detail.isNotEmpty()) HudText(detail, color = Pawn.Muted, style = HudType.small, textAlign = TextAlign.Center)
    if (action.isNotEmpty()) HudButton(action, onClick = onAction)
}

@Composable
fun HudLoading(text: String = "loading", modifier: Modifier = Modifier) = Column(
    modifier.fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s),
) {
    HudBusy(Modifier.width(120.dp))
    HudText(text.uppercase(), color = Pawn.Muted, style = HudType.label)
}

/** A page behind the pager: the back key, its title, then the page. */
@Composable
fun HudScreen(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable () -> Unit) = Column(Modifier.fillMaxSize().hudPage()) {
    Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
        HudIconButton(HudIcons.Back, "Back", onClick = onBack)
        NeonTitle(title.uppercase(), Modifier.weight(1f))
        actions()
    }
    Box(Modifier.weight(1f).fillMaxWidth()) { content() }
}

/** A setting with a switch: the whole row flips it. */
@Composable
fun HudSwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, detail: String = "", enabled: Boolean = true, warning: String = "", detailStyle: TextStyle = HudType.small) = Row(
    modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = Space.m)) {
        HudText(title, color = if (enabled) Pawn.Text else Pawn.Muted)
        if (detail.isNotEmpty()) HudText(detail, color = Pawn.Muted, style = detailStyle)
        if (warning.isNotEmpty()) HudText(warning, color = Pawn.Amber, style = detailStyle)
    }
    HudToggle(checked, onChange, enabled = enabled, label = title)
}

/** mm:ss, or h:mm:ss past an hour. */
fun hudClock(seconds: Double): String {
    val t = seconds.toLong().coerceAtLeast(0)
    val h = t / 3600
    val m = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/** The header of something that folds: tap it to open or close. */
@Composable
fun HudFold(text: String, open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, color: Color = Pawn.Muted, trailing: (@Composable RowScope.() -> Unit)? = null) = Row(
    modifier.heightIn(min = 40.dp).clickable(onClickLabel = if (open) "close" else "open", onClick = onToggle), verticalAlignment = Alignment.CenterVertically,
) {
    HudIcon(if (open) HudIcons.Down else HudIcons.Chevron, null, tint = color, size = 14.dp)
    Spacer(Modifier.width(6.dp))
    HudLabel(text, Modifier.weight(1f, fill = trailing != null), color)
    trailing?.invoke(this)
}

/** A tiny outlined tag: `LIVE 20S`, `E`. */
@Composable
fun HudTag(text: String, color: Color, modifier: Modifier = Modifier) = Box(modifier.border(1.dp, color.copy(alpha = 0.8f), HudTinyShape).padding(horizontal = 5.dp, vertical = 1.dp)) {
    HudText(text.uppercase(), color = color, style = HudType.micro, maxLines = 1)
}
