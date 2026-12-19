package eu.kanade.presentation.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.upscale.GarasuUpscaler
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassExtendedFab
import tachiyomi.presentation.core.glass.GlassIconButton
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

// KMK -->
/**
 * Garasu: tries the page upscaler on a band from the middle of [page], then shows it next to the page as the
 * reader draws it now, with a divider to slide and pinch to zoom, and how long it took.
 */
@Composable
fun UpscaleTestDialog(
    page: ReaderPage,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    // If the upscaler closed the app last time, say at which step and let them choose how to try again
    val crashedStep = remember { GarasuUpscaler.crashedLastTime(context) }
    var useGpu by remember { mutableStateOf(if (crashedStep == null) true else null) }
    val state by produceState<UpscaleTestState>(UpscaleTestState.LoadingModel, page, useGpu) {
        val gpu = useGpu ?: return@produceState
        value = UpscaleTestState.LoadingModel
        value = withIOContext { runUpscaleTest(context, page, gpu) { withUIContext { value = it } } }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            val current = state
            when {
                useGpu == null -> CrashedLastTime(
                    step = crashedStep.orEmpty(),
                    onTryGpu = { useGpu = true },
                    onTryCpu = { useGpu = false },
                )
                current == UpscaleTestState.LoadingModel ->
                    Progress(stringResource(KMR.strings.garasu_upscale_test_loading))
                current == UpscaleTestState.Upscaling ->
                    Progress(stringResource(KMR.strings.garasu_upscale_test_working))
                current == UpscaleTestState.Unavailable ->
                    Message(stringResource(KMR.strings.garasu_upscale_test_unavailable))
                current == UpscaleTestState.Failed ->
                    Message(stringResource(KMR.strings.garasu_upscale_test_failed))
                current is UpscaleTestState.Done -> Comparison(current, page.chapter.pages?.size ?: 0)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassSurface(style = GlassDefaults.chrome(), backdrop = null) {
                    Text(
                        text = stringResource(KMR.strings.garasu_upscale_test_title),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                }
                Spacer(Modifier.weight(1f))
                GlassIconButton(onClick = onDismissRequest) {
                    Icon(imageVector = Icons.Outlined.Close, contentDescription = null, tint = Color.White)
                }
            }
        }
    }
}

private sealed interface UpscaleTestState {
    data object LoadingModel : UpscaleTestState
    data object Upscaling : UpscaleTestState
    data object Unavailable : UpscaleTestState
    data object Failed : UpscaleTestState
    data class Done(
        val original: ImageBitmap,
        val upscaled: ImageBitmap,
        val millis: Long,
        val pageMillis: Long,
        val device: String,
        val gpu: Boolean,
    ) : UpscaleTestState
}

private suspend fun runUpscaleTest(
    context: Context,
    page: ReaderPage,
    useGpu: Boolean,
    onProgress: suspend (UpscaleTestState) -> Unit,
): UpscaleTestState {
    if (!GarasuUpscaler.isAvailable(context)) return UpscaleTestState.Unavailable
    if (!GarasuUpscaler.prepare(context, useGpu)) return UpscaleTestState.Failed
    onProgress(UpscaleTestState.Upscaling)

    val open = page.stream ?: return UpscaleTestState.Failed
    return try {
        // Read the page once into memory and decode from there
        val band = GarasuUpscaler.noted(context, "reading the page") {
            val bytes = open().use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return UpscaleTestState.Failed
            // A band from the middle of the page, about the shape of a screen
            val bandHeight = min(bounds.outHeight, (bounds.outWidth * 1.3f).roundToInt())
            val top = (bounds.outHeight - bandHeight) / 2
            decodeRegion(bytes, Rect(0, top, bounds.outWidth, top + bandHeight))?.let { it to bounds.outHeight }
        } ?: return UpscaleTestState.Failed
        val (bandBitmap, height) = band
        val width = bandBitmap.width
        val bandHeight = bandBitmap.height

        // The first run sets up the GPU; a small one first, so the time below is the upscaling alone
        Bitmap.createBitmap(bandBitmap, 0, 0, min(64, width), min(64, bandHeight)).let { warmUp ->
            GarasuUpscaler.upscale2x(context, warmUp)?.recycle()
            if (warmUp !== bandBitmap) warmUp.recycle()
        }

        val start = SystemClock.elapsedRealtime()
        val upscaled = GarasuUpscaler.upscale2x(context, bandBitmap) ?: return UpscaleTestState.Failed
        val millis = SystemClock.elapsedRealtime() - start
        UpscaleTestState.Done(
            original = bandBitmap.asImageBitmap(),
            upscaled = upscaled.asImageBitmap(),
            millis = millis,
            pageMillis = millis * height / bandHeight,
            device = GarasuUpscaler.device(),
            gpu = GarasuUpscaler.usesGpu(),
        )
    } catch (e: Exception) {
        UpscaleTestState.Failed
    }
}

private fun decodeRegion(bytes: ByteArray, rect: Rect): Bitmap? {
    val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
    } else {
        @Suppress("DEPRECATION")
        BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
    } ?: return null
    return try {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        decoder.decodeRegion(rect, options)
    } finally {
        decoder.recycle()
    }
}

/** The app closed during [step] last time: try the same way again, or on the CPU. */
@Composable
private fun CrashedLastTime(step: String, onTryGpu: () -> Unit, onTryCpu: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(KMR.strings.garasu_upscale_test_crashed, step),
            color = Color.White,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        GlassExtendedFab(
            text = { Text(stringResource(KMR.strings.garasu_upscale_test_try_gpu)) },
            icon = { Icon(imageVector = Icons.Outlined.Refresh, contentDescription = null) },
            onClick = onTryGpu,
            containerColor = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        GlassExtendedFab(
            text = { Text(stringResource(KMR.strings.garasu_upscale_test_try_cpu)) },
            icon = { Icon(imageVector = Icons.Outlined.Memory, contentDescription = null) },
            onClick = onTryCpu,
        )
    }
}

@Composable
private fun Progress(text: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(color = Color.White)
        Spacer(Modifier.height(16.dp))
        Text(text = text, color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Message(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            modifier = Modifier.padding(32.dp),
            color = Color.White,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
    }
}

/** The page as the reader draws it now (left of the divider) and upscaled (right), pinch to zoom. */
@Composable
private fun Comparison(result: UpscaleTestState.Done, chapterPages: Int) {
    var split by remember { mutableFloatStateOf(0.5f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, panChange, zoomChange, _ ->
                        zoom = (zoom * zoomChange).coerceIn(1f, 8f)
                        pan = if (zoom == 1f) Offset.Zero else pan + panChange
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            zoom = if (zoom > 1f) 1f else 3f
                            pan = Offset.Zero
                        },
                    )
                },
        ) {
            val original = result.original
            val fit = min(size.width / original.width, size.height / original.height)
            val drawWidth = original.width * fit * zoom
            val drawHeight = original.height * fit * zoom
            val left = (size.width - drawWidth) / 2f + pan.x
            val top = (size.height - drawHeight) / 2f + pan.y
            val offset = IntOffset(left.roundToInt(), top.roundToInt())
            val drawSize = IntSize(drawWidth.roundToInt(), drawHeight.roundToInt())
            val splitX = size.width * split
            // The reader stretches pages with bilinear filtering, as here
            clipRect(right = splitX) {
                drawImage(original, dstOffset = offset, dstSize = drawSize, filterQuality = FilterQuality.Low)
            }
            clipRect(left = splitX) {
                drawImage(result.upscaled, dstOffset = offset, dstSize = drawSize, filterQuality = FilterQuality.Low)
            }
            drawLine(
                color = Color.White,
                start = Offset(splitX, 0f),
                end = Offset(splitX, size.height),
                strokeWidth = 2.dp.toPx(),
            )
        }

        GlassSurface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(12.dp)
                .widthIn(max = 640.dp)
                .fillMaxWidth(),
            style = GlassDefaults.chrome(),
            cornerRadius = 24.dp,
            backdrop = null,
        ) {
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(KMR.strings.garasu_upscale_test_now),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = stringResource(KMR.strings.garasu_upscale_test_upscaled),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                }
                Slider(value = split, onValueChange = { split = it })
                val where = if (result.gpu) "${result.device} (GPU)" else result.device
                Text(
                    text = stringResource(
                        KMR.strings.garasu_upscale_test_part,
                        "${result.original.width}×${result.original.height}",
                        formatDuration(result.millis),
                        where,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
                Text(
                    text = stringResource(
                        KMR.strings.garasu_upscale_test_estimate,
                        formatDuration(result.pageMillis),
                        chapterPages,
                        formatDuration(result.pageMillis * chapterPages),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
                Spacer(Modifier.size(4.dp))
                Text(
                    text = stringResource(KMR.strings.garasu_upscale_test_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }
    }
}

private fun formatDuration(millis: Long): String {
    val seconds = millis / 1000.0
    return when {
        seconds < 60 -> String.format(Locale.getDefault(), "%.1f s", seconds)
        else -> {
            val total = seconds.roundToInt()
            "${total / 60} min ${total % 60} s"
        }
    }
}
// KMK <--
