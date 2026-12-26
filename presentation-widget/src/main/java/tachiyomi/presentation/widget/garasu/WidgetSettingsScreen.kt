package tachiyomi.presentation.widget.garasu

import android.content.Context
import android.os.Build
import android.util.SizeF
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.roundToInt

/** One UI's colors. The accent and the dark cards follow the device's color palette, as in Samsung's own settings. */
private class OneUiColors(
    val page: Color,
    val card: Color,
    val pill: Color,
    val text: Color,
    val secondary: Color,
    val divider: Color,
    val accent: Color,
    val off: Color,
    val track: Color,
    val dot: Color,
)

private fun oneUiColors(context: Context, dark: Boolean): OneUiColors {
    fun palette(@ColorRes id: Int) = Color(ContextCompat.getColor(context, id))
    val hasPalette = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    return if (dark) {
        OneUiColors(
            page = Color.Black,
            card = if (hasPalette) palette(android.R.color.system_neutral1_900) else Color(0xFF17171A),
            pill = Color(0xFF242328),
            text = Color.White,
            secondary = Color(0xFFA3A3A7),
            divider = Color(0x1FFFFFFF),
            accent = if (hasPalette) palette(android.R.color.system_accent1_300) else Color(0xFF4DA2FF),
            off = Color(0xFF9A989E),
            track = Color(0xFF454746),
            dot = Color(0xFF6C6C78),
        )
    } else {
        OneUiColors(
            page = Color(0xFFF1F1F3),
            card = Color(0xFFFCFCFF),
            pill = Color(0xFFFCFCFF),
            text = Color(0xFF010102),
            secondary = Color(0xFF848487),
            divider = Color(0x1A000000),
            accent = if (hasPalette) palette(android.R.color.system_accent1_600) else Color(0xFF0381FE),
            off = Color(0xFFB0B0B6),
            track = Color(0xFFDCDCE0),
            dot = Color(0xFFABABB2),
        )
    }
}

private val LocalColors = compositionLocalOf<OneUiColors> { error("No colors") }

private val CardRadius = 26.dp

@Composable
internal fun WidgetSettingsScreen(
    look: WidgetLook,
    onChange: (WidgetLook) -> Unit,
    size: SizeF,
    views: RemoteViews?,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = remember(context, dark) { oneUiColors(context, dark) }
    // Where the wallpaper behind the window shows through
    var opening by remember { mutableStateOf<Rect?>(null) }

    CompositionLocalProvider(LocalColors provides colors) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val page = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, this@drawBehind.size))
                        opening?.let { addRoundRect(RoundRect(it, CornerRadius(CardRadius.toPx()))) }
                    }
                    drawPath(page, colors.page)
                }
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            // The margins that One UI has on phones, small tablets and large ones
            val side = when {
                maxWidth < 600.dp -> 12.dp
                maxWidth < 960.dp -> maxWidth * 0.05f
                else -> maxWidth * 0.07f
            }
            val previewHeight = (maxHeight * 0.36f).coerceAtMost(315.dp)

            Column(Modifier.fillMaxSize()) {
                BasicText(
                    text = stringResource(KMR.strings.garasu_widget_settings),
                    style = TextStyle(color = colors.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                    modifier = Modifier
                        .padding(horizontal = 26.dp, vertical = 16.dp)
                        .semantics { heading() },
                )
                AndroidView(
                    factory = { WidgetPreviewView(it, size) },
                    update = { it.show(views, look.blurs) },
                    modifier = Modifier
                        .padding(horizontal = side)
                        .fillMaxWidth()
                        .height(previewHeight)
                        .onGloballyPositioned { opening = it.boundsInRoot() }
                        .padding(20.dp),
                )
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        // (the buttons float over the end of it)
                        .padding(start = side, end = side, top = 20.dp, bottom = 84.dp),
                ) {
                    BackgroundCard(look, onChange)
                }
            }
            Buttons(
                onCancel = onCancel,
                onSave = onSave,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp),
            )
        }
    }
}

/** The switch, and with a background also how see-through it is and its color. */
@Composable
private fun BackgroundCard(look: WidgetLook, onChange: (WidgetLook) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CardRadius))
            .background(LocalColors.current.card),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(look.visible, role = Role.Switch) { onChange(look.copy(visible = it)) }
                .heightIn(min = 49.dp)
                .padding(start = RowPadding, end = 20.dp, top = 12.dp, bottom = 12.dp),
        ) {
            RowTitle(KMR.strings.garasu_widget_background, Modifier.weight(1f))
            OneUiSwitch(look.visible)
        }
        AnimatedVisibility(look.visible) {
            Column {
                Divider()
                RowTitle(
                    KMR.strings.garasu_widget_opacity,
                    Modifier.padding(start = RowPadding, end = RowPadding, top = 14.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.padding(start = 21.dp, end = 33.dp, bottom = 4.dp),
                ) {
                    Checkers(Modifier.size(20.dp))
                    StepSlider(
                        step = look.level,
                        last = WidgetLook.SOLID,
                        onChange = { onChange(look.copy(level = it)) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Divider()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { choosing = true }
                        .padding(horizontal = RowPadding, vertical = 13.dp),
                ) {
                    RowTitle(KMR.strings.garasu_widget_colors)
                    BasicText(
                        text = stringResource(look.background.label),
                        style = TextStyle(color = LocalColors.current.accent, fontSize = 13.sp),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }

    if (choosing) {
        ColorsDialog(
            selected = look.background,
            onSelect = {
                choosing = false
                onChange(look.copy(background = it))
            },
            onDismiss = { choosing = false },
        )
    }
}

private val RowPadding = 17.dp

private val WidgetBackground.label: StringResource
    get() = when (this) {
        WidgetBackground.MatchDarkMode -> KMR.strings.garasu_widget_match_dark
        WidgetBackground.White -> KMR.strings.garasu_widget_light
        WidgetBackground.Black -> KMR.strings.garasu_widget_dark
    }

@Composable
private fun ColorsDialog(selected: WidgetBackground, onSelect: (WidgetBackground) -> Unit, onDismiss: () -> Unit) {
    val colors = LocalColors.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(CardRadius))
                .background(colors.card)
                .padding(vertical = 12.dp),
        ) {
            BasicText(
                text = stringResource(KMR.strings.garasu_widget_colors),
                style = TextStyle(color = colors.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            )
            WidgetBackground.entries.forEach { option ->
                val on = option == selected
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(on, role = Role.RadioButton) { onSelect(option) }
                        .padding(horizontal = 24.dp, vertical = 13.dp),
                ) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .border(if (on) 6.dp else 1.5.dp, if (on) colors.accent else colors.off, CircleShape),
                    )
                    RowTitle(option.label)
                }
            }
        }
    }
}

@Composable
private fun RowTitle(text: StringResource, modifier: Modifier = Modifier) {
    BasicText(
        text = stringResource(text),
        style = TextStyle(color = LocalColors.current.text, fontSize = 17.sp),
        modifier = modifier,
    )
}

@Composable
private fun Divider() {
    Box(
        Modifier
            .padding(horizontal = RowPadding)
            .fillMaxWidth()
            .height(1.dp)
            .background(LocalColors.current.divider),
    )
}

@Composable
private fun OneUiSwitch(on: Boolean) {
    val colors = LocalColors.current
    val thumb by animateDpAsState(if (on) 14.dp else 2.dp, label = "switch")
    Box(
        Modifier
            .size(width = 31.dp, height = 19.dp)
            .clip(CircleShape)
            .background(if (on) colors.accent else colors.off),
    ) {
        Box(
            Modifier
                .offset(x = thumb, y = 2.dp)
                .size(15.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/** The see-through end of the slider. */
@Composable
private fun Checkers(modifier: Modifier) {
    val colors = LocalColors.current
    Canvas(modifier) {
        val circle = Path().apply { addOval(Rect(Offset.Zero, size)) }
        val cell = size.width / 4
        clipPath(circle) {
            for (row in 0..3) {
                for (column in 0..3) {
                    if ((row + column) % 2 == 0) {
                        drawRect(colors.off, Offset(column * cell, row * cell), Size(cell, cell), alpha = 0.7f)
                    }
                }
            }
        }
        val line = 1.dp.toPx()
        drawCircle(colors.off, (size.width - line) / 2, style = Stroke(line))
    }
}

/** One UI's slider with steps: a thick bar with a dot for every step, and a ring on the one it's at. */
@Composable
private fun StepSlider(step: Int, last: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalColors.current
    val change by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(step)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val name = stringResource(KMR.strings.garasu_widget_opacity)
    val state = stringResource(KMR.strings.garasu_widget_opacity_level, step + 1, last + 1)

    Canvas(
        modifier
            .height(48.dp)
            .semantics {
                contentDescription = name
                stateDescription = state
                progressBarRangeInfo = ProgressBarRangeInfo(step.toFloat(), 0f..last.toFloat(), last - 1)
                setProgress { value ->
                    val to = value.roundToInt().coerceIn(0, last)
                    if (to != current) change(to)
                    true
                }
            }
            .pointerInput(last, rtl) {
                val edge = SliderHeight.toPx() / 2
                fun stepAt(x: Float): Int {
                    val part = ((x - edge) / (size.width - 2 * edge)).coerceIn(0f, 1f)
                    return ((if (rtl) 1 - part else part) * last).roundToInt()
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    stepAt(down.position.x).let { if (it != current) change(it) }
                    drag(down.id) { move ->
                        move.consume()
                        stepAt(move.position.x).let { if (it != current) change(it) }
                    }
                }
            },
    ) {
        val edge = SliderHeight.toPx() / 2
        val y = center.y
        fun x(at: Int): Float {
            val part = at / last.toFloat()
            return edge + (size.width - 2 * edge) * if (rtl) 1 - part else part
        }
        drawLine(colors.track, Offset(x(0), y), Offset(x(last), y), SliderHeight.toPx(), StrokeCap.Round)
        for (i in 0..last) {
            drawCircle(colors.dot, 3.5.dp.toPx(), Offset(x(i), y))
        }
        val line = 2.dp.toPx()
        drawCircle(colors.card, 9.dp.toPx(), Offset(x(step), y))
        drawCircle(colors.accent, 9.dp.toPx() - line / 2, Offset(x(step), y), style = Stroke(line))
    }
}

private val SliderHeight: Dp = 14.dp

/** Cancel and Save, floating at the bottom. */
@Composable
private fun Buttons(onCancel: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(CircleShape)
            .background(colors.pill)
            .height(48.dp),
    ) {
        PillButton(stringResource(MR.strings.action_cancel), onCancel)
        Box(
            Modifier
                .size(width = 1.dp, height = 14.dp)
                .background(colors.divider),
        )
        PillButton(stringResource(KMR.strings.garasu_widget_save), onSave)
    }
}

@Composable
private fun PillButton(text: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .height(48.dp)
            .widthIn(min = 90.dp)
            .padding(horizontal = 20.dp),
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                color = LocalColors.current.text,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        )
    }
}
