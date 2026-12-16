package tachiyomi.presentation.core.glass

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// KMK -->
/**
 * Room a floating bar over the screen takes at the bottom (above the system navigation bar). The
 * screen's scaffold adds it to the padding of its content and lifts its buttons above the bar.
 */
val LocalFloatingBarInset = compositionLocalOf { 0.dp }

/**
 * Room a floating bar at the end of the screen takes (the tab rail on tablets). The screen's scaffold
 * adds it to the end padding of its content.
 */
val LocalFloatingRailInset = compositionLocalOf { 0.dp }

object GlassTabBarDefaults {
    val Height = 64.dp
    val BottomMargin = 12.dp
    val HorizontalMargin = 16.dp
    val MaxWidth = 560.dp

    /** Width of a tab in the compact bar (tablets, in a corner). */
    val CompactItemWidth = 76.dp

    /** What the screens under the bar keep clear at the bottom. */
    val ContentInset = Height + BottomMargin + 8.dp

    /** The tab bar at the side (tablets). */
    val RailWidth = 72.dp
    val RailItemHeight = 60.dp
    val RailMargin = 12.dp

    /** What the screens beside the rail keep clear at the end. */
    val RailContentInset = RailWidth + RailMargin + 8.dp
}

@Immutable
class GlassTabBarItem(
    val key: Any,
    val label: String,
    val onClick: () -> Unit,
    val icon: @Composable (selected: Boolean) -> Unit,
)

/**
 * The floating Liquid Glass tab bar: a capsule over the screen, with a pill behind the selected tab
 * that flows to the next one (its leading edge runs ahead and the trailing one catches up).
 *
 * As on iOS, a finger can slide along the bar: a drop of clear glass rises out of it and follows the
 * finger, and letting go opens the tab under it.
 */
@Composable
fun GlassTabBar(
    items: List<GlassTabBarItem>,
    selectedIndex: Int,
    showLabels: Boolean,
    modifier: Modifier = Modifier,
) {
    val style = GlassDefaults.chrome()
    val dropStyle = GlassDefaults.clear()
    val colorScheme = MaterialTheme.colorScheme
    val indicatorColor = colorScheme.primary.copy(alpha = if (style.isDark) 0.24f else 0.14f)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(GlassTabBarDefaults.Height),
    ) {
        val count = items.size.coerceAtLeast(1)
        val target = selectedIndex.coerceIn(0, count - 1)
        val innerWidth = maxWidth - BarPadding * 2
        val itemWidth = innerWidth / count
        val itemWidthPx = with(density) { itemWidth.toPx() }
        val leftTarget = itemWidth * target
        val rightTarget = itemWidth * (target + 1)

        val left = remember { Animatable(leftTarget, Dp.VectorConverter) }
        val right = remember { Animatable(rightTarget, Dp.VectorConverter) }
        // Where the finger is while it slides along the bar (px from the bar's inner start), or null
        var dragX by remember { mutableStateOf<Float?>(null) }
        val dropScale by animateFloatAsState(
            targetValue = if (dragX != null) 1f else 0.6f,
            animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
            label = "drop",
        )

        LaunchedEffect(leftTarget, rightTarget) {
            val fast = spring<Dp>(dampingRatio = 0.74f, stiffness = 560f)
            val slow = spring<Dp>(dampingRatio = 0.86f, stiffness = 200f)
            val movingRight = rightTarget > right.value
            launch { left.animateTo(leftTarget, if (movingRight) slow else fast) }
            launch { right.animateTo(rightTarget, if (movingRight) fast else slow) }
        }

        val currentItems by rememberUpdatedState(items)
        val currentTarget by rememberUpdatedState(target)
        val hoverIndex = dragX?.let { (it / itemWidthPx).toInt().coerceIn(0, count - 1) }
        val highlighted = hoverIndex ?: target

        // The bar
        GlassSurface(
            modifier = Modifier.matchParentSize(),
            style = style,
            shadowElevation = 14.dp,
        ) {}

        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(horizontal = BarPadding)
                .pointerInput(count, itemWidthPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slid = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                            change.consume()
                            dragX = change.position.x
                        } ?: return@awaitEachGesture
                        dragX = slid.position.x
                        horizontalDrag(slid.id) { change ->
                            change.consume()
                            dragX = change.position.x.coerceIn(0f, itemWidthPx * count)
                        }
                        val endX = dragX ?: return@awaitEachGesture
                        val index = (endX / itemWidthPx).toInt().coerceIn(0, count - 1)
                        // The pill starts from where the drop was let go
                        scope.launch {
                            val start = with(density) { (endX - itemWidthPx / 2f).toDp() }
                            left.snapTo(start)
                            right.snapTo(start + itemWidth)
                        }
                        dragX = null
                        if (index != currentTarget) currentItems.getOrNull(index)?.onClick?.invoke()
                    }
                },
        ) {
            // The pill behind the selected tab (it follows the finger while sliding)
            val pillLeft = dragX?.let { with(density) { (it - itemWidthPx / 2f).toDp() } } ?: left.value
            val pillWidth = if (dragX != null) itemWidth else (right.value - left.value).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier
                    .offset(x = pillLeft)
                    .width(pillWidth)
                    .fillMaxHeight()
                    .padding(vertical = 6.dp, horizontal = 2.dp)
                    .clip(CircleShape)
                    .background(indicatorColor),
            )

            // The drop of clear glass under the finger, a little bigger than the bar
            if (dragX != null || dropScale > 0.62f) {
                val dropX = dragX ?: with(density) { (left.value.toPx() + itemWidthPx / 2f) }
                GlassSurface(
                    modifier = Modifier
                        .offset(x = with(density) { (dropX - itemWidthPx / 2f).toDp() } - 6.dp, y = (-7).dp)
                        .width(itemWidth + 12.dp)
                        .height(GlassTabBarDefaults.Height + 14.dp)
                        .graphicsLayer {
                            scaleX = dropScale
                            scaleY = dropScale
                            alpha = ((dropScale - 0.6f) / 0.4f).coerceIn(0f, 1f)
                        },
                    style = dropStyle,
                    shadowElevation = 8.dp,
                ) {}
            }

            Row(modifier = Modifier.fillMaxSize()) {
                items.forEachIndexed { index, item ->
                    val selected = index == target
                    val color by animateColorAsState(
                        targetValue = if (index == highlighted) {
                            colorScheme.primary
                        } else {
                            colorScheme.onSurface.copy(alpha = 0.8f)
                        },
                        label = "tabColor",
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = null,
                                indication = null,
                                role = Role.Tab,
                                onClick = item.onClick,
                            )
                            .semantics { this.selected = selected },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CompositionLocalProvider(LocalContentColor provides color) {
                            item.icon(selected)
                            if (showLabels || index == highlighted) {
                                Text(
                                    text = item.label,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = if (index == highlighted) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Clip,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val BarPadding = 6.dp

/**
 * The tab bar as a vertical capsule at the side of the screen (tablets): the same glass, pill and
 * drop, along the height.
 */
@Composable
fun GlassTabRail(
    items: List<GlassTabBarItem>,
    selectedIndex: Int,
    showLabels: Boolean,
    modifier: Modifier = Modifier,
) {
    val style = GlassDefaults.chrome()
    val dropStyle = GlassDefaults.clear()
    val colorScheme = MaterialTheme.colorScheme
    val indicatorColor = colorScheme.primary.copy(alpha = if (style.isDark) 0.24f else 0.14f)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val count = items.size.coerceAtLeast(1)

    Box(
        modifier = modifier
            .width(GlassTabBarDefaults.RailWidth)
            .height(GlassTabBarDefaults.RailItemHeight * count + BarPadding * 2),
    ) {
        val target = selectedIndex.coerceIn(0, count - 1)
        val itemHeight = GlassTabBarDefaults.RailItemHeight
        val itemHeightPx = with(density) { itemHeight.toPx() }
        val topTarget = itemHeight * target
        val bottomTarget = itemHeight * (target + 1)

        val top = remember { Animatable(topTarget, Dp.VectorConverter) }
        val bottom = remember { Animatable(bottomTarget, Dp.VectorConverter) }
        var dragY by remember { mutableStateOf<Float?>(null) }
        val dropScale by animateFloatAsState(
            targetValue = if (dragY != null) 1f else 0.6f,
            animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
            label = "drop",
        )

        LaunchedEffect(topTarget, bottomTarget) {
            val fast = spring<Dp>(dampingRatio = 0.74f, stiffness = 560f)
            val slow = spring<Dp>(dampingRatio = 0.86f, stiffness = 200f)
            val movingDown = bottomTarget > bottom.value
            launch { top.animateTo(topTarget, if (movingDown) slow else fast) }
            launch { bottom.animateTo(bottomTarget, if (movingDown) fast else slow) }
        }

        val currentItems by rememberUpdatedState(items)
        val currentTarget by rememberUpdatedState(target)
        val hoverIndex = dragY?.let { (it / itemHeightPx).toInt().coerceIn(0, count - 1) }
        val highlighted = hoverIndex ?: target

        GlassSurface(
            modifier = Modifier.matchParentSize(),
            style = style,
            cornerRadius = GlassTabBarDefaults.RailWidth / 2,
            shadowElevation = 14.dp,
        ) {}

        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(vertical = BarPadding)
                .pointerInput(count, itemHeightPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slid = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                            change.consume()
                            dragY = change.position.y
                        } ?: return@awaitEachGesture
                        dragY = slid.position.y
                        verticalDrag(slid.id) { change ->
                            change.consume()
                            dragY = change.position.y.coerceIn(0f, itemHeightPx * count)
                        }
                        val endY = dragY ?: return@awaitEachGesture
                        val index = (endY / itemHeightPx).toInt().coerceIn(0, count - 1)
                        scope.launch {
                            val start = with(density) { (endY - itemHeightPx / 2f).toDp() }
                            top.snapTo(start)
                            bottom.snapTo(start + itemHeight)
                        }
                        dragY = null
                        if (index != currentTarget) currentItems.getOrNull(index)?.onClick?.invoke()
                    }
                },
        ) {
            val pillTop = dragY?.let { with(density) { (it - itemHeightPx / 2f).toDp() } } ?: top.value
            val pillHeight = if (dragY != null) itemHeight else (bottom.value - top.value).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier
                    .offset(y = pillTop)
                    .height(pillHeight)
                    .fillMaxWidth()
                    .padding(vertical = 2.dp, horizontal = 6.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(indicatorColor),
            )

            if (dragY != null || dropScale > 0.62f) {
                val dropY = dragY ?: with(density) { (top.value.toPx() + itemHeightPx / 2f) }
                GlassSurface(
                    modifier = Modifier
                        .offset(x = (-7).dp, y = with(density) { (dropY - itemHeightPx / 2f).toDp() } - 6.dp)
                        .width(GlassTabBarDefaults.RailWidth + 14.dp)
                        .height(itemHeight + 12.dp)
                        .graphicsLayer {
                            scaleX = dropScale
                            scaleY = dropScale
                            alpha = ((dropScale - 0.6f) / 0.4f).coerceIn(0f, 1f)
                        },
                    style = dropStyle,
                    cornerRadius = 28.dp,
                    shadowElevation = 8.dp,
                ) {}
            }

            Column(modifier = Modifier.fillMaxSize()) {
                items.forEachIndexed { index, item ->
                    val selected = index == target
                    val color by animateColorAsState(
                        targetValue = if (index == highlighted) {
                            colorScheme.primary
                        } else {
                            colorScheme.onSurface.copy(alpha = 0.8f)
                        },
                        label = "tabColor",
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeight)
                            .clickable(
                                interactionSource = null,
                                indication = null,
                                role = Role.Tab,
                                onClick = item.onClick,
                            )
                            .semantics { this.selected = selected },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CompositionLocalProvider(LocalContentColor provides color) {
                            item.icon(selected)
                            if (showLabels || index == highlighted) {
                                Text(
                                    text = item.label,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = if (index == highlighted) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Clip,
                                    modifier = Modifier.padding(top = 2.dp, start = 2.dp, end = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A segmented control on glass, with a pill sliding to the selected segment. */
@Composable
fun GlassSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    badges: List<Int?> = emptyList(),
) {
    val style = GlassDefaults.chrome()
    val colorScheme = MaterialTheme.colorScheme
    val indicatorColor = colorScheme.primary.copy(alpha = if (style.isDark) 0.26f else 0.16f)
    GlassSurface(
        modifier = modifier.height(40.dp),
        style = style,
        shadowElevation = 6.dp,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp),
        ) {
            val count = options.size.coerceAtLeast(1)
            val segmentWidth = maxWidth / count
            val x by animateDpAsState(
                targetValue = segmentWidth * selectedIndex.coerceIn(0, count - 1),
                animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                label = "segment",
            )
            Box(
                modifier = Modifier
                    .offset(x = x)
                    .width(segmentWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(indicatorColor),
            )
            Row(modifier = Modifier.fillMaxSize()) {
                options.forEachIndexed { index, label ->
                    val selected = index == selectedIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable(role = Role.Tab, onClick = { onSelect(index) })
                            .semantics { this.selected = selected },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) colorScheme.primary else colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            badges.getOrNull(index)?.takeIf { it > 0 }?.let { GlassCountBadge(it) }
                        }
                    }
                }
            }
        }
    }
}

/** A round button of clear glass, lit from within while pressed. */
@Composable
fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: GlassStyle = GlassDefaults.clear(),
    size: Dp = 40.dp,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    GlassSurface(
        modifier = modifier.size(size),
        style = style,
        contentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
        pressed = pressed,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

/** A small count in a capsule, next to a tab's or segment's label. */
@Composable
fun GlassCountBadge(count: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(start = 6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
            .padding(horizontal = 6.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

/**
 * A row of tabs as capsules (scrolls when they don't fit), like Tachimanga's categories: the selected one
 * is a pill of tinted glass. Keeps the selected one in view.
 */
@Composable
fun GlassPillTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    badges: List<Int?> = emptyList(),
) {
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (selectedIndex in labels.indices) listState.animateScrollToItem(selectedIndex)
    }
    val colorScheme = MaterialTheme.colorScheme
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(labels) { index, label ->
            val selected = index == selectedIndex
            val background by animateColorAsState(
                if (selected) colorScheme.secondaryContainer else colorScheme.onSurface.copy(alpha = 0.06f),
                label = "pill",
            )
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .clip(CircleShape)
                    .background(background)
                    .clickable(role = Role.Tab, onClick = { onSelect(index) })
                    .semantics { this.selected = selected }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                badges.getOrNull(index)?.let { GlassCountBadge(it) }
            }
        }
    }
}

/**
 * A floating action button as a capsule of glass (a circle when collapsed), in place of Material's small
 * extended FAB: the same slots. With a [containerColor], the glass is tinted with it (a prominent button).
 */
@Composable
fun GlassExtendedFab(
    text: @Composable () -> Unit,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = true,
    containerColor: Color = Color.Unspecified,
    /** Fill the width it's given, with the icon and text in the middle (a wide button rather than a capsule). */
    wide: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val tinted = containerColor != Color.Unspecified
    val accent = if (tinted) {
        MaterialTheme.colorScheme.contentColorFor(containerColor)
    } else {
        MaterialTheme.colorScheme.primary
    }
    GlassSurface(
        modifier = modifier.height(48.dp),
        style = GlassDefaults.chrome(),
        shadowElevation = 8.dp,
        contentColor = accent,
        pressed = pressed,
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .then(if (wide) Modifier.fillMaxWidth() else Modifier)
                .then(if (tinted) Modifier.background(containerColor.copy(alpha = 0.88f)) else Modifier)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp)
                .animateContentSize(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalContentColor provides accent) {
                icon()
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn() + expandHorizontally(),
                    exit = fadeOut() + shrinkHorizontally(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.width(8.dp))
                        ProvideTextStyle(
                            MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        ) {
                            text()
                        }
                        Box(modifier = Modifier.width(4.dp))
                    }
                }
            }
        }
    }
}
// KMK <--
