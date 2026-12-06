package no.aura.amp.desktop.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.TopWidgetType
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.theme.AuraColors

/**
 * Rendered data for a single top-bar modular widget or ephemeral contextual card (e.g. active Artist / Album).
 */
data class TopWidgetCardData(
    val id: String,
    val widgetType: TopWidgetType? = null,
    val eyebrow: String,
    val title: String,
    val isActive: Boolean = false,
    val isHighlighted: Boolean = false,
    val showEqualizer: Boolean = false,
    val showBroadcast: Boolean = false,
    val showStatusDot: Boolean = false,
    val isEphemeral: Boolean = false,
    val ephemeralKind: String = "",
)

/**
 * Zone 1: Calm, Spacious Modular Top Widget Bar with responsive `Mer` overflow.
 *
 * - Default 4 spacious cards (`244.dp` wide, generous breathing room, minimal `...` truncation).
 * - When the window narrows, lower-priority cards automatically fold into a clean `Mer` menu so the
 *   `Spiller på` device card, active/ephemeral `ARTIST` card, and `Tilpass` control always stay visible.
 * - Inline Edit Mode (`Tilpass`) lets Desktop & TV users add, remove, and reorder widgets.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContextHeaderRow(
    cards: List<TopWidgetCardData>,
    availableWidgetsToAdd: List<TopWidgetType>,
    isEditingWidgets: Boolean,
    isPlaying: Boolean,
    isTvMode: Boolean,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onClickCard: (TopWidgetCardData) -> Unit,
    onDismissEphemeral: (String) -> Unit,
    onToggleEditWidgets: () -> Unit,
    onAddWidget: (TopWidgetType) -> Unit,
    onRemoveWidget: (TopWidgetType) -> Unit,
    onMoveWidget: (TopWidgetType, Int) -> Unit,
    onResetWidgets: () -> Unit,
    topCardsFocusRequester: FocusRequester,
    contentFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    var showOverflowMenu by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isTvMode) 56.dp else 74.dp)
                .padding(end = if (isTvMode) 0.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Desktop-only `< >` history chevrons (hidden on TV since remote has its own Back key)
            if (!isTvMode) {
                Row(
                    modifier = Modifier.padding(start = 6.dp, end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HistoryArrowButton(
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = t("Back"),
                        enabled = canGoBack,
                        onClick = onBack,
                    )
                    HistoryArrowButton(
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = t("Forward"),
                        enabled = canGoForward,
                        onClick = onForward,
                    )
                }
            } else {
                Spacer(Modifier.width(6.dp))
            }

            if (isTvMode) {
                // Dedicated 10-foot TV header: strictly max 3 compact cards, no `... Mer` button, no widget edit button.
                val tvCards = remember(cards) { cards.take(3) }
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tvCards.forEachIndexed { index, card ->
                        ModularWidgetCard(
                            card = card,
                            isPlaying = isPlaying,
                            isEditing = false,
                            isTvMode = true,
                            canMoveLeft = false,
                            canMoveRight = false,
                            canRemove = false,
                            onClick = { onClickCard(card) },
                            onDismissEphemeral = if (card.isEphemeral) ({ onDismissEphemeral(card.id) }) else null,
                            onMoveLeft = {},
                            onMoveRight = {},
                            onRemove = {},
                            modifier = Modifier
                                .weight(1f)
                                .then(if (index == 0) Modifier.focusRequester(topCardsFocusRequester) else Modifier)
                                .focusProperties {
                                    down = contentFocusRequester
                                    if (index == 0) left = railFocusRequester
                                },
                        )
                    }
                }
            } else if (isEditingWidgets) {
                // In Edit Mode, show all cards in a scrollable strip with reorder & remove buttons
                val pinnedTypes = cards.mapNotNull { it.widgetType }
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    itemsIndexed(cards, key = { _, c -> c.id }) { index, card ->
                        val pinnedIdx = card.widgetType?.let { pinnedTypes.indexOf(it) } ?: -1
                        ModularWidgetCard(
                            card = card,
                            isPlaying = isPlaying,
                            isEditing = card.widgetType != null,
                            canMoveLeft = pinnedIdx > 0,
                            canMoveRight = pinnedIdx in 0 until pinnedTypes.lastIndex,
                            canRemove = pinnedTypes.size > 1,
                            onClick = { onClickCard(card) },
                            onDismissEphemeral = if (card.isEphemeral) ({ onDismissEphemeral(card.id) }) else null,
                            onMoveLeft = { card.widgetType?.let { onMoveWidget(it, -1) } },
                            onMoveRight = { card.widgetType?.let { onMoveWidget(it, 1) } },
                            onRemove = { card.widgetType?.let { onRemoveWidget(it) } },
                            modifier = Modifier
                                .width(246.dp)
                                .then(if (index == 0) Modifier.focusRequester(topCardsFocusRequester) else Modifier)
                                .focusProperties {
                                    down = contentFocusRequester
                                    if (index == 0) left = railFocusRequester
                                },
                        )
                    }
                }
            } else {
                // Responsive width-aware row: keeps spacious cards readable and folds overflow into `Mer`
                BoxWithConstraints(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val slotWidthDp = 248.dp
                    val gapDp = 10.dp
                    val merButtonReserve = 90.dp

                    val allFitCount = ((maxWidth + gapDp) / (slotWidthDp + gapDp)).toInt().coerceAtLeast(1)
                    val needsOverflow = cards.size > allFitCount
                    val visibleCount = if (needsOverflow) {
                        ((maxWidth - merButtonReserve + gapDp) / (slotWidthDp + gapDp)).toInt().coerceAtLeast(2)
                    } else {
                        cards.size
                    }

                    // Keep ephemeral ARTIST/ALBUM, active card, and Spiller på (`AUDIO_OUTPUT`) prioritized when narrow
                    val (visibleCards, overflowCards) = remember(cards, visibleCount) {
                        if (cards.size <= visibleCount) {
                            cards to emptyList<TopWidgetCardData>()
                        } else {
                            val mustKeepIds = cards.filter {
                                it.isEphemeral || it.isActive || it.widgetType == TopWidgetType.AUDIO_OUTPUT
                            }.map { it.id }.toSet()
                            val kept = mutableListOf<TopWidgetCardData>()
                            val dropped = mutableListOf<TopWidgetCardData>()
                            // First keep prioritized cards up to limit, preserving original order
                            val selectedIds = LinkedHashSet<String>()
                            cards.forEach { if (it.id in mustKeepIds && selectedIds.size < visibleCount) selectedIds.add(it.id) }
                            cards.forEach { if (selectedIds.size < visibleCount) selectedIds.add(it.id) }
                            cards.forEach { if (it.id in selectedIds) kept.add(it) else dropped.add(it) }
                            kept to dropped
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gapDp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        visibleCards.forEachIndexed { index, card ->
                            ModularWidgetCard(
                                card = card,
                                isPlaying = isPlaying,
                                isEditing = false,
                                canMoveLeft = false,
                                canMoveRight = false,
                                canRemove = false,
                                onClick = { onClickCard(card) },
                                onDismissEphemeral = if (card.isEphemeral) ({ onDismissEphemeral(card.id) }) else null,
                                onMoveLeft = {},
                                onMoveRight = {},
                                onRemove = {},
                                modifier = Modifier
                                    .width(slotWidthDp)
                                    .then(if (index == 0) Modifier.focusRequester(topCardsFocusRequester) else Modifier)
                                    .focusProperties {
                                        down = contentFocusRequester
                                        if (index == 0) left = railFocusRequester
                                    },
                            )
                        }

                        if (overflowCards.isNotEmpty()) {
                            Box {
                                MerOverflowButton(
                                    count = overflowCards.size,
                                    onClick = { showOverflowMenu = true },
                                    modifier = Modifier.focusProperties { down = contentFocusRequester },
                                )
                                DropdownMenu(
                                    expanded = showOverflowMenu,
                                    onDismissRequest = { showOverflowMenu = false },
                                    modifier = Modifier
                                        .width(250.dp)
                                        .background(AuraColors.CardSurface),
                                ) {
                                    overflowCards.forEach { hidden ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    showOverflowMenu = false
                                                    onClickCard(hidden)
                                                }
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = iconForCard(hidden),
                                                contentDescription = null,
                                                tint = if (hidden.isActive) AuraColors.Accent else AuraColors.TextSecondary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = hidden.eyebrow,
                                                    color = AuraColors.TextSecondary,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                )
                                                Text(
                                                    text = hidden.title,
                                                    color = AuraColors.TextPrimary,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!isTvMode) {
                Spacer(Modifier.width(8.dp))

                // Right-edge `+ / Tilpass` button (Desktop only — hidden on TV to keep D-pad clean)
                EditWidgetsToggleButton(
                    isEditing = isEditingWidgets,
                    onClick = onToggleEditWidgets,
                    modifier = Modifier.focusProperties {
                        down = contentFocusRequester
                    },
                )
            }
        }

        // Floating translucent widget picker drawer when Edit Mode is active
        AnimatedVisibility(
            visible = isEditingWidgets,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = if (isTvMode) 10.dp else 72.dp, end = 18.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuraColors.CardSurface.copy(alpha = 0.88f))
                    .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = t("CUSTOMIZE TOP WIDGETS"),
                            color = AuraColors.Accent,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp,
                        )
                        Text(
                            text = t("Keep 4–5 top widgets for a clean layout. Reorder with < > or add more here:"),
                            color = AuraColors.TextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallWidgetPill(
                            label = t("Reset"),
                            icon = Icons.Rounded.Refresh,
                            highlighted = false,
                            onClick = onResetWidgets,
                        )
                        SmallWidgetPill(
                            label = t("Done"),
                            icon = Icons.Rounded.Check,
                            highlighted = true,
                            onClick = onToggleEditWidgets,
                        )
                    }
                }

                if (availableWidgetsToAdd.isEmpty()) {
                    Text(
                        text = t("All available widgets are added to the top bar."),
                        color = AuraColors.TextMuted,
                        fontSize = 12.sp,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        availableWidgetsToAdd.forEach { widget ->
                            SmallWidgetPill(
                                label = t(widget.label),
                                icon = Icons.Rounded.Add,
                                highlighted = false,
                                onClick = { onAddWidget(widget) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModularWidgetCard(
    card: TopWidgetCardData,
    isPlaying: Boolean,
    isEditing: Boolean,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    canRemove: Boolean,
    onClick: () -> Unit,
    onDismissEphemeral: (() -> Unit)?,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onRemove: () -> Unit,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val scale by animateFloatAsState(
        targetValue = if (isTvMode && isFocused) 1.03f else 1f,
        animationSpec = tween(120),
    )
    val shape = RoundedCornerShape(9.dp)

    val borderColor = when {
        isEditing -> AuraColors.Accent.copy(alpha = 0.72f)
        isFocused -> AuraColors.Accent
        card.isActive -> Color(0x58FF7A00)
        card.isHighlighted -> Color(0x36FF7A00)
        isHovered -> Color(0x2CFFFFFF)
        else -> Color(0x18FFFFFF)
    }

    val cardBg = when {
        isFocused && isTvMode -> AuraColors.Accent.copy(alpha = 0.14f)
        isHovered || isFocused -> AuraColors.CardSurfaceHover.copy(alpha = 0.62f)
        card.isActive -> AuraColors.CardSurface.copy(alpha = 0.46f)
        else -> AuraColors.CardSurface.copy(alpha = 0.40f)
    }

    Box(
        modifier = modifier
            .height(if (isTvMode) 46.dp else 54.dp)
            .scale(scale)
            .clip(shape)
            .background(cardBg)
            .then(
                if (card.isActive || card.isHighlighted) {
                    Modifier.background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                AuraColors.Accent.copy(alpha = if (card.isActive) 0.16f else 0.08f),
                                AuraColors.Accent.copy(alpha = 0.03f),
                                AuraColors.Accent.copy(alpha = if (card.isActive) 0.14f else 0.08f),
                            )
                        )
                    )
                } else {
                    Modifier
                }
            )
            .border(
                width = if (isFocused) 2.dp else if (isEditing) 1.5.dp else 1.dp,
                color = borderColor,
                shape = shape,
            )
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter || event.key == Key.NumPadEnter)
                ) {
                    if (!isEditing) onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = { if (!isEditing) onClick() },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = if (isTvMode) 10.dp else 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = iconForCard(card),
                contentDescription = null,
                tint = when {
                    isFocused || card.isActive || card.isHighlighted -> AuraColors.Accent
                    else -> AuraColors.TextSecondary
                },
                modifier = Modifier.size(if (isTvMode) 16.dp else 18.dp),
            )
            Spacer(Modifier.width(if (isTvMode) 8.dp else 10.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = card.eyebrow,
                    color = if (card.isActive || card.isHighlighted) AuraColors.AccentSoft else AuraColors.TextSecondary,
                    fontSize = if (isTvMode) 9.sp else 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.7.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = card.title,
                    color = AuraColors.TextPrimary,
                    fontSize = if (isTvMode) 12.sp else 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isEditing) {
                Spacer(Modifier.width(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (canMoveLeft) {
                        MiniEditIcon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Flytt venstre", onMoveLeft)
                    }
                    if (canMoveRight) {
                        MiniEditIcon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Flytt høyre", onMoveRight)
                    }
                    if (canRemove) {
                        MiniEditIcon(Icons.Rounded.Close, "Fjern widget", onRemove, tint = AuraColors.Accent)
                    }
                }
            } else {
                when {
                    onDismissEphemeral != null && isHovered -> {
                        Spacer(Modifier.width(6.dp))
                        MiniEditIcon(Icons.Rounded.Close, "Lukk", onDismissEphemeral)
                    }
                    card.showEqualizer -> {
                        Spacer(Modifier.width(6.dp))
                        EqualizerBars(
                            isPlaying = isPlaying,
                            color = if (isPlaying) AuraColors.Accent else AuraColors.TextSecondary,
                            height = 13.dp,
                        )
                    }
                    card.showBroadcast -> {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Rounded.Sensors,
                            contentDescription = "RemotePlay",
                            tint = if (card.isHighlighted || card.isActive) AuraColors.Accent else AuraColors.TextSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    card.showStatusDot -> {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (card.isHighlighted) AuraColors.Accent else AuraColors.StatusOnline)
                        )
                    }
                }
            }
        }

        if (card.isActive && !isEditing) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(AuraColors.Accent)
            )
        }
    }
}

@Composable
private fun MerOverflowButton(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(9.dp)

    Row(
        modifier = modifier
            .height(54.dp)
            .clip(shape)
            .background(
                if (isHovered || isFocused) AuraColors.CardSurfaceHover.copy(alpha = 0.70f)
                else AuraColors.CardSurface.copy(alpha = 0.42f)
            )
            .border(
                width = if (isFocused) 1.5.dp else 1.dp,
                color = if (isFocused) AuraColors.Accent else Color(0x1AFFFFFF),
                shape = shape,
            )
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.MoreHoriz,
            contentDescription = t("More"),
            tint = if (isFocused || isHovered) AuraColors.Accent else AuraColors.TextSecondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = "${t("More")} ($count)",
            color = AuraColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun iconForCard(card: TopWidgetCardData): ImageVector = when (card.widgetType) {
    TopWidgetType.UP_NEXT -> Icons.AutoMirrored.Outlined.QueueMusic
    TopWidgetType.AUDIO_OUTPUT -> Icons.Outlined.Speaker
    TopWidgetType.ACTIVE_SOURCE -> Icons.Outlined.FavoriteBorder
    TopWidgetType.CHARTS -> Icons.AutoMirrored.Rounded.TrendingUp
    TopWidgetType.MINI_PLAYER -> Icons.Outlined.GraphicEq
    TopWidgetType.REMOTE_PLAY -> Icons.Outlined.Radio
    TopWidgetType.LYRICS -> Icons.Outlined.MicNone
    TopWidgetType.DISCOVER_MIX -> Icons.Outlined.Shuffle
    TopWidgetType.RECENT_SOURCE -> Icons.Outlined.History
    TopWidgetType.SERVER_STATUS -> Icons.Outlined.Dns
    TopWidgetType.HOME_TRENDING -> Icons.Outlined.Home
    null -> when (card.ephemeralKind) {
        "ALBUM" -> Icons.Outlined.Album
        else -> Icons.Outlined.Person
    }
}

@Composable
private fun EditWidgetsToggleButton(
    isEditing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(9.dp)

    Box(
        modifier = modifier
            .size(width = if (isEditing) 84.dp else 40.dp, height = 40.dp)
            .clip(shape)
            .background(
                when {
                    isEditing -> AuraColors.Accent
                    isHovered || isFocused -> AuraColors.CardSurfaceHover.copy(alpha = 0.72f)
                    else -> AuraColors.CardSurface.copy(alpha = 0.44f)
                }
            )
            .border(
                width = if (isFocused) 1.5.dp else 1.dp,
                color = if (isFocused || isEditing) AuraColors.Accent else Color(0x1CFFFFFF),
                shape = shape,
            )
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (isEditing) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Rounded.Check, contentDescription = t("Done"), tint = Color.White, modifier = Modifier.size(16.dp))
                Text(t("Done"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        } else {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = t("Customize widgets"),
                tint = if (isHovered || isFocused) AuraColors.Accent else AuraColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun MiniEditIcon(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = AuraColors.TextPrimary,
) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(Color(0x28FFFFFF))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(13.dp))
    }
}

@Composable
private fun SmallWidgetPill(
    label: String,
    icon: ImageVector,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (highlighted) AuraColors.Accent else Color.White.copy(alpha = 0.08f))
            .border(
                width = if (isFocused) 1.5.dp else 1.dp,
                color = if (isFocused) AuraColors.Accent else Color.White.copy(alpha = 0.12f),
                shape = shape,
            )
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlighted) Color.White else AuraColors.Accent,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = if (highlighted) Color.White else AuraColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun HistoryArrowButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .hoverable(interactionSource)
            .background(if (hovered && enabled) Color(0x16FFFFFF) else Color.Transparent)
            .clickable(enabled = enabled, interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) AuraColors.TextPrimary else AuraColors.TextSecondary.copy(alpha = 0.38f),
            modifier = Modifier.size(21.dp),
        )
    }
}
