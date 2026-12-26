package tachiyomi.presentation.widget.garasu

import android.util.SizeF
import android.widget.RemoteViews
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.roundToInt

/** One UI's colors, in light and dark mode. */
private class OneUiColors(
    val sheet: Color,
    val card: Color,
    val text: Color,
    val secondary: Color,
    val divider: Color,
    val accent: Color,
    val off: Color,
)

private val Light = OneUiColors(
    sheet = Color(0xFFF1F1F3),
    card = Color(0xFFFCFCFF),
    text = Color(0xFF010102),
    secondary = Color(0xFF848487),
    divider = Color(0xFFE4E4E6),
    accent = Color(0xFF0381FE),
    off = Color(0xFFB9B9BE),
)

private val Dark = OneUiColors(
    sheet = Color(0xFF010102),
    card = Color(0xFF17171A),
    text = Color(0xFFFFFFFF),
    secondary = Color(0xFFA3A3A7),
    divider = Color(0xFF3A3A3D),
    accent = Color(0xFF387AFF),
    off = Color(0xFF5A5A5F),
)

private val LocalColors = compositionLocalOf { Light }

@Composable
internal fun WidgetSettingsScreen(
    look: WidgetLook,
    onChange: (WidgetLook) -> Unit,
    size: SizeF,
    views: RemoteViews?,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val colors = if (isSystemInDarkTheme()) Dark else Light
    CompositionLocalProvider(LocalColors provides colors) {
        Column(Modifier.fillMaxSize()) {
            AndroidView(
                factory = { WidgetPreviewView(it, size) },
                update = { it.show(views, look.level < WidgetLook.SOLID) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(colors.sheet)
                    .windowInsetsPadding(WindowInsets.navigationBars),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .widthIn(max = 640.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                ) {
                    BackgroundCard(look, onChange)
                    TransparencyCard(look, onChange)
                }
                Row(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                ) {
                    SheetButton(stringResource(MR.strings.action_cancel), onCancel, Modifier.weight(1f))
                    SheetButton(stringResource(KMR.strings.garasu_widget_save), onSave, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BackgroundCard(look: WidgetLook, onChange: (WidgetLook) -> Unit) {
    val dark = isSystemInDarkTheme()
    val matches = look.background == WidgetBackground.MatchDarkMode
    val black = if (matches) dark else look.background == WidgetBackground.Black

    SectionTitle(stringResource(KMR.strings.garasu_widget_background))
    Column(Modifier.card()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (matches) 0.4f else 1f)
                .padding(vertical = 16.dp),
        ) {
            ColorChoice(
                name = stringResource(KMR.strings.garasu_widget_white),
                color = Color.White,
                selected = !black,
                enabled = !matches,
                onClick = { onChange(look.copy(background = WidgetBackground.White)) },
                modifier = Modifier.weight(1f),
            )
            ColorChoice(
                name = stringResource(KMR.strings.garasu_widget_black),
                color = Color.Black,
                selected = black,
                enabled = !matches,
                onClick = { onChange(look.copy(background = WidgetBackground.Black)) },
                modifier = Modifier.weight(1f),
            )
        }
        Box(
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .height(1.dp)
                .background(LocalColors.current.divider),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(matches, role = Role.Switch) { on ->
                    val background = when {
                        on -> WidgetBackground.MatchDarkMode
                        // Off keeps the color it has now
                        dark -> WidgetBackground.Black
                        else -> WidgetBackground.White
                    }
                    onChange(look.copy(background = background))
                }
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            BodyText(stringResource(KMR.strings.garasu_widget_match_dark), Modifier.weight(1f))
            OneUiSwitch(matches)
        }
    }
}

@Composable
private fun TransparencyCard(look: WidgetLook, onChange: (WidgetLook) -> Unit) {
    SectionTitle(stringResource(KMR.strings.garasu_widget_transparency))
    Column(
        Modifier
            .card()
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        // To the right is more see-through
        StepSlider(
            step = WidgetLook.SOLID - look.level,
            last = WidgetLook.SOLID,
            onChange = { onChange(look.copy(level = WidgetLook.SOLID - it)) },
        )
    }
}

@Composable
private fun Modifier.card() = fillMaxWidth()
    .clip(RoundedCornerShape(26.dp))
    .background(LocalColors.current.card)

@Composable
private fun SectionTitle(text: String) {
    BasicText(
        text = text,
        style = TextStyle(
            color = LocalColors.current.secondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun BodyText(text: String, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        style = TextStyle(color = LocalColors.current.text, fontSize = 17.sp),
        modifier = modifier,
    )
}

@Composable
private fun ColorChoice(
    name: String,
    color: Color,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .border(2.dp, if (selected) colors.accent else Color.Transparent, CircleShape),
        ) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(1.dp, colors.divider, CircleShape),
            )
        }
        BasicText(
            text = name,
            style = TextStyle(
                color = if (selected) colors.accent else colors.text,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun OneUiSwitch(on: Boolean) {
    val colors = LocalColors.current
    val thumb by animateDpAsState(if (on) 21.dp else 3.dp, label = "switch")
    Box(
        Modifier
            .size(width = 42.dp, height = 24.dp)
            .clip(CircleShape)
            .background(if (on) colors.accent else colors.off),
    ) {
        Box(
            Modifier
                .offset(x = thumb, y = 3.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/** A slider that stops at each step, with a dot for every one. */
@Composable
private fun StepSlider(step: Int, last: Int, onChange: (Int) -> Unit) {
    val colors = LocalColors.current
    val change by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(step)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val name = stringResource(KMR.strings.garasu_widget_transparency)
    val state = stringResource(KMR.strings.garasu_widget_transparency_level, step + 1, last + 1)

    Canvas(
        Modifier
            .fillMaxWidth()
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
                val edge = 12.dp.toPx()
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
        val edge = 12.dp.toPx()
        val y = center.y
        fun x(at: Int): Float {
            val part = at / last.toFloat()
            return edge + (size.width - 2 * edge) * if (rtl) 1 - part else part
        }
        val round = StrokeCap.Round
        drawLine(colors.divider, Offset(x(0), y), Offset(x(last), y), 4.dp.toPx(), round)
        drawLine(colors.accent, Offset(x(0), y), Offset(x(step), y), 4.dp.toPx(), round)
        for (i in 0..last) {
            drawCircle(if (i <= step) colors.accent else colors.off, 4.dp.toPx(), Offset(x(i), y))
        }
        drawCircle(colors.accent, 11.dp.toPx(), Offset(x(step), y))
        drawCircle(Color.White, 4.dp.toPx(), Offset(x(step), y))
    }
}

@Composable
private fun SheetButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        style = TextStyle(
            color = LocalColors.current.text,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        ),
        modifier = modifier
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp),
    )
}
