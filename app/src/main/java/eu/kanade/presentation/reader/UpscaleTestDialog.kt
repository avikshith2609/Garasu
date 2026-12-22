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
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.upscale.GarasuAnime4K
import eu.kanade.tachiyomi.util.upscale.GarasuGradients
import eu.kanade.tachiyomi.util.upscale.GarasuNpu
import eu.kanade.tachiyomi.util.upscale.GarasuPageUpscaler
import eu.kanade.tachiyomi.util.upscale.GarasuUpscaler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.decoder.ImageDecoder
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.glass.GlassDefaults
import tachiyomi.presentation.core.glass.GlassExtendedFab
import tachiyomi.presentation.core.glass.GlassIconButton
import tachiyomi.presentation.core.glass.GlassSegmentedControl
import tachiyomi.presentation.core.glass.GlassSurface
import tachiyomi.presentation.core.i18n.stringResource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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
    // If the upscaler closed the app last time, say at which step and let them choose how to try again; if it was
    // while trying lanes at once, that lane is turned off and the test goes on without trying it
    val lastCrash = remember { GarasuUpscaler.crashedLastTime(context) }
    val crashedTogether = remember {
        when (lastCrash) {
            STEP_TWO_AT_ONCE -> GarasuPageUpscaler.Lane.Second
            STEP_WITH_GPU -> GarasuPageUpscaler.Lane.Gpu
            else -> null
        }?.also { GarasuPageUpscaler.turnOffAfterCrash(context, it) }
    }
    val crashedStep = lastCrash.takeIf { crashedTogether == null }
    // Starts with Anime4K as the app uses it; Real-ESRGAN starts with the set-up that last worked here and moves
    // to a safer one if the result comes out wrong
    val defaultRequest = remember { TestRequest(defaultEngine(), false, together = crashedTogether == null) }
    var request by remember { mutableStateOf(if (crashedStep == null) defaultRequest else null) }
    val state by produceState<UpscaleTestState>(UpscaleTestState.LoadingModel, page, request) {
        val current = request ?: return@produceState
        value = UpscaleTestState.LoadingModel
        value = withIOContext { runUpscaleTest(context, page, current) { withUIContext { value = it } } }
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
                request == null -> CrashedLastTime(
                    step = crashedStep.orEmpty(),
                    onTryGpu = { request = defaultRequest },
                    onTryCpu = { request = TestRequest(GarasuUpscaler.MODE_CPU, false) },
                )
                current == UpscaleTestState.LoadingModel ->
                    Progress(stringResource(KMR.strings.garasu_upscale_test_loading))
                current == UpscaleTestState.Preparing ->
                    Progress(stringResource(KMR.strings.garasu_upscale_test_npu_preparing))
                current == UpscaleTestState.Measuring ->
                    Progress(stringResource(KMR.strings.garasu_upscale_test_together_working))
                current == UpscaleTestState.Saving ->
                    Progress(stringResource(KMR.strings.garasu_upscale_test_saving))
                current is UpscaleTestState.Upscaling -> Progress(
                    if (current.retrying) {
                        stringResource(KMR.strings.garasu_upscale_test_retrying, modeName(current.mode))
                    } else {
                        stringResource(KMR.strings.garasu_upscale_test_working)
                    },
                )
                current == UpscaleTestState.Unavailable ->
                    Message(stringResource(KMR.strings.garasu_upscale_test_unavailable))
                current == UpscaleTestState.Failed ->
                    Message(stringResource(KMR.strings.garasu_upscale_test_failed))
                current is UpscaleTestState.Error -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = stringResource(KMR.strings.garasu_upscale_test_npu_error, current.message),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    EngineSwitcher(
                        mode = current.mode,
                        onMode = { request = it },
                        modifier = Modifier.widthIn(max = 640.dp),
                    )
                }
                current is UpscaleTestState.Done -> Comparison(
                    result = current,
                    crashedTogether = crashedTogether,
                    chapterPages = page.chapter.pages?.size ?: 0,
                    onMode = { request = it },
                )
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

/**
 * Run in [mode]: [ENGINE_ANIME4K] (GPU), [ENGINE_NPU_ANIME4K], [ENGINE_NPU_ESRGAN], [ENGINE_GPU_ESRGAN] (LiteRT on
 * the GPU), or Real-ESRGAN with ncnn on the GPU in GarasuUpscaler.MODE_*; with [fallback], ncnn moves to safer
 * set-ups while the result comes out wrong. Anime4K uses its shader (with or without Clean up compression).
 * [together]: on the NPU with Real-ESRGAN, also how fast two pages at once are, and the NPU and the GPU at once.
 */
private data class TestRequest(val mode: Int, val fallback: Boolean, val together: Boolean = true)

/** The steps noted while lanes run at once (GarasuUpscaler.noted), to know which one closed the app. */
private const val STEP_TWO_AT_ONCE = "two pages at once on the NPU"
private const val STEP_WITH_GPU = "the NPU and the GPU at once"

private const val ENGINE_ANIME4K = 10
private const val ENGINE_NPU_ANIME4K = 20
private const val ENGINE_NPU_ESRGAN = 21

/** Real-ESRGAN on the GPU through LiteRT, the same models as on the NPU (the GPU fallback for pages). */
private const val ENGINE_GPU_ESRGAN = 22

/** What pages are upscaled with: Real-ESRGAN on the NPU. */
private fun defaultEngine(): Int = ENGINE_NPU_ESRGAN

private sealed interface UpscaleTestState {
    data object LoadingModel : UpscaleTestState

    /** Getting the NPU ready (compiling the model the first time). */
    data object Preparing : UpscaleTestState

    /** Trying two pages at once on the NPU, and the NPU and the GPU at once. */
    data object Measuring : UpscaleTestState

    /** Saving the result at each JPEG quality pages can be saved at, and opening it again. */
    data object Saving : UpscaleTestState
    data class Upscaling(val mode: Int, val retrying: Boolean) : UpscaleTestState
    data object Unavailable : UpscaleTestState
    data object Failed : UpscaleTestState

    /** The NPU couldn't run it, and why. */
    data class Error(val mode: Int, val message: String) : UpscaleTestState
    data class Done(
        val original: ImageBitmap,
        val upscaled: ImageBitmap,
        val millis: Long,
        val pageMillis: Long,
        val device: String,
        val mode: Int,
        /** The result still looks wrong (blocks or stripes). */
        val broken: Boolean,
        /** The first set-up tried, when it came out wrong and a safer one was used. */
        val fellBackFrom: Int?,
        /** Anything else worth saying (how close the NPU's Anime4K is to the GPU's). */
        val note: String? = null,
        /** On the NPU: each model tried, and where its time went. */
        val tileRuns: List<TileRun> = emptyList(),
        /** On the NPU: the model shown (the fastest). */
        val npuModel: GarasuNpu.Model? = null,
        /** On the NPU with Real-ESRGAN: lanes at once. */
        val together: Together? = null,
        /** On the NPU with Real-ESRGAN: the 8-bit result saved at each quality pages can be saved at. */
        val saves: List<SaveRun> = emptyList(),
    ) : UpscaleTestState
}

/**
 * Pages' model ([model]) on the band in more than one lane at once: one part alone on the NPU in [alone] ms; two
 * at once on the NPU in [twoAtOnce] ms in all ([faster]: downloads do that now), or why not ([twoError]); and the
 * NPU and the GPU at once, each part's time ([npuBesideGpu], [gpuBesideNpu]) and the GPU's alone ([gpuAlone]), or
 * why not ([gpuError]; null too when this device or build can't use the GPU beside the NPU). [gpuFaster]:
 * downloads use the GPU too now.
 */
private data class Together(
    val model: GarasuNpu.Model,
    val alone: Long,
    val twoAtOnce: Long? = null,
    val faster: Boolean = false,
    val twoError: String? = null,
    val gpuFaster: Boolean = false,
    val gpuAlone: Long? = null,
    val npuBesideGpu: Long? = null,
    val gpuBesideNpu: Long? = null,
    val gpuError: String? = null,
)

/**
 * One NPU run of the band with [model]: [millis] in all and its [image], or [error] when it couldn't run.
 * [difference] is how far an integer result is from the full-precision one (0 to 1).
 */
private data class TileRun(
    val model: GarasuNpu.Model,
    val millis: Long,
    val timings: GarasuNpu.Timings?,
    val error: String?,
    val difference: Double? = null,
    val image: ImageBitmap? = null,
    /** The 8-bit model with the 16-bit one for tiles of soft shading, as pages are done. */
    val mixed: Boolean = false,
    /** The 8-bit result with its faint shading evened out, as pages are saved: how long that took, in ms. */
    val evenMillis: Double? = null,
)

/**
 * The band's result saved as a JPEG at [quality] and opened again with the reader's decoder: the file's [bytes], and
 * the median time of a few saves ([saveMillis]) and openings ([openMillis]), for the band. [difference] is how far
 * the opened image is from the result before saving (0 to 1).
 */
private data class SaveRun(
    val quality: Int,
    val bytes: Int,
    val saveMillis: Double,
    val openMillis: Double,
    val difference: Double,
    val image: ImageBitmap,
)

private suspend fun runUpscaleTest(
    context: Context,
    page: ReaderPage,
    request: TestRequest,
    onProgress: suspend (UpscaleTestState) -> Unit,
): UpscaleTestState {
    val npu = request.mode >= ENGINE_NPU_ANIME4K
    val anime4k = request.mode == ENGINE_ANIME4K
    val available = when {
        npu -> GarasuUpscaler.hasLibrary(context)
        anime4k -> GarasuAnime4K.isAvailable(context)
        else -> GarasuUpscaler.isAvailable(context)
    }
    if (!available) return UpscaleTestState.Unavailable
    val open = page.stream ?: return UpscaleTestState.Failed
    return try {
        // Read the page once into memory and decode from there
        val (band, height) = GarasuUpscaler.noted(context, "reading the page") {
            val bytes = open().use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return UpscaleTestState.Failed
            // A band from the middle of the page, about the shape of a screen
            val bandHeight = min(bounds.outHeight, (bounds.outWidth * 1.3f).roundToInt())
            val top = (bounds.outHeight - bandHeight) / 2
            decodeRegion(bytes, Rect(0, top, bounds.outWidth, top + bandHeight))?.let { it to bounds.outHeight }
        } ?: return UpscaleTestState.Failed

        if (npu) return runNpu(context, request.mode, request.together, band, height, onProgress)
        if (anime4k) return runAnime4K(context, request.mode, band, height, onProgress)

        var mode = request.mode
        var firstBroken: Int? = null
        // At most once per set-up
        repeat(3) {
            if (!GarasuUpscaler.prepare(context, mode)) return UpscaleTestState.Failed
            val actual = GarasuUpscaler.mode() ?: return UpscaleTestState.Failed
            onProgress(UpscaleTestState.Upscaling(actual, retrying = firstBroken != null))

            // The first run sets up the GPU; a small one first, so the time below is the upscaling alone
            Bitmap.createBitmap(band, 0, 0, min(64, band.width), min(64, band.height)).let { warmUp ->
                GarasuUpscaler.upscale2x(context, warmUp)?.recycle()
                if (warmUp !== band) warmUp.recycle()
            }

            val start = SystemClock.elapsedRealtime()
            val upscaled = GarasuUpscaler.upscale2x(context, band) ?: return UpscaleTestState.Failed
            val millis = SystemClock.elapsedRealtime() - start
            val broken = GarasuUpscaler.looksBroken(band, upscaled)
            if (!broken || !request.fallback || actual == GarasuUpscaler.MODE_CPU) {
                if (!broken) GarasuUpscaler.saveMode(context, actual)
                return UpscaleTestState.Done(
                    original = band.asImageBitmap(),
                    upscaled = upscaled.asImageBitmap(),
                    millis = millis,
                    pageMillis = millis * height / band.height,
                    device = GarasuUpscaler.device(),
                    mode = actual,
                    broken = broken,
                    fellBackFrom = firstBroken,
                )
            }
            upscaled.recycle()
            if (firstBroken == null) firstBroken = actual
            mode = actual + 1
            onProgress(UpscaleTestState.Upscaling(mode, retrying = true))
        }
        UpscaleTestState.Failed
    } catch (e: Exception) {
        UpscaleTestState.Failed
    }
}

/** Anime4K on [band] (of a page [height] tall), with the shader the app uses for that engine. */
private suspend fun runAnime4K(
    context: Context,
    engine: Int,
    band: Bitmap,
    height: Int,
    onProgress: suspend (UpscaleTestState) -> Unit,
): UpscaleTestState {
    val variant = GarasuPageUpscaler.variant()
    onProgress(UpscaleTestState.Upscaling(engine, retrying = false))
    // Not while a page is being upscaled for the reader or a download
    return GarasuPageUpscaler.exclusive {
        if (!GarasuAnime4K.prepare(context, variant)) return@exclusive UpscaleTestState.Failed
        // The first run sets up the shaders on the GPU; a small one first, so the time below is the upscaling alone
        Bitmap.createBitmap(band, 0, 0, min(64, band.width), min(64, band.height)).let { warmUp ->
            GarasuAnime4K.upscale2x(warmUp)?.recycle()
            if (warmUp !== band) warmUp.recycle()
        }
        val start = SystemClock.elapsedRealtime()
        val upscaled = GarasuAnime4K.upscale2x(band) ?: return@exclusive UpscaleTestState.Failed
        val millis = SystemClock.elapsedRealtime() - start
        UpscaleTestState.Done(
            original = band.asImageBitmap(),
            upscaled = upscaled.asImageBitmap(),
            millis = millis,
            pageMillis = millis * height / band.height,
            device = "",
            mode = engine,
            broken = GarasuUpscaler.looksBroken(band, upscaled),
            fellBackFrom = null,
        )
    }
}

/**
 * [engine] on the NPU with [band] (of a page [height] tall). For Anime4K, also says how far it is from the GPU's
 * Anime4K on the same band (they should match: it's the same network).
 */
private suspend fun runNpu(
    context: Context,
    engine: Int,
    together: Boolean,
    band: Bitmap,
    height: Int,
    onProgress: suspend (UpscaleTestState) -> Unit,
): UpscaleTestState {
    val denoise = GarasuPageUpscaler.variant() == GarasuAnime4K.Variant.Denoise
    val gpu = engine == ENGINE_GPU_ESRGAN
    val accelerator = if (gpu) GarasuNpu.Accelerator.Gpu else GarasuNpu.Accelerator.Npu
    val model = when {
        engine == ENGINE_NPU_ESRGAN || gpu -> GarasuNpu.Model.RealEsrgan
        denoise -> GarasuNpu.Model.Anime4KDenoise
        else -> GarasuNpu.Model.Anime4K
    }
    // Real-ESRGAN in 256 and 420 px tiles (and on the NPU in integers), to see what's faster here and how each
    // looks. The GPU takes the float models only.
    val models = when {
        gpu -> listOf(GarasuNpu.Model.RealEsrgan, GarasuNpu.Model.RealEsrgan420)
        model == GarasuNpu.Model.RealEsrgan -> listOf(
            GarasuNpu.Model.RealEsrgan,
            GarasuNpu.Model.RealEsrgan420,
            GarasuNpu.Model.RealEsrgan420Int8,
            GarasuNpu.Model.RealEsrgan420Int16,
        )
        else -> listOf(model)
    }.filter { GarasuNpu.hasModel(context, it) }.ifEmpty { listOf(model) }
    return GarasuPageUpscaler.exclusive {
        val runs = mutableListOf<TileRun>()
        var best: Bitmap? = null
        var bestMillis = Long.MAX_VALUE
        var bestModel: GarasuNpu.Model? = null
        // The first full-precision result, to compare the 8-bit one with
        var reference: Bitmap? = null
        for ((index, candidate) in models.withIndex()) {
            onProgress(UpscaleTestState.Preparing)
            val error = GarasuNpu.prepare(context, candidate, accelerator)
            if (error != null) {
                if (index == 0) {
                    best?.recycle()
                    return@exclusive UpscaleTestState.Error(engine, error)
                }
                runs += TileRun(candidate, 0, null, error)
                continue
            }
            onProgress(UpscaleTestState.Upscaling(engine, retrying = false))
            // The first run sets the NPU up; a small one first, so the time below is the upscaling alone
            Bitmap.createBitmap(band, 0, 0, min(64, band.width), min(64, band.height)).let { warmUp ->
                GarasuNpu.upscale2x(warmUp)?.recycle()
                if (warmUp !== band) warmUp.recycle()
            }
            GarasuNpu.takeTimings()
            val start = SystemClock.elapsedRealtime()
            val upscaled = GarasuNpu.upscale2x(band)
            val millis = SystemClock.elapsedRealtime() - start
            val timings = GarasuNpu.takeTimings()
            if (upscaled == null) {
                if (index == 0) {
                    best?.recycle()
                    return@exclusive UpscaleTestState.Error(engine, GarasuNpu.lastError() ?: "it stopped part way")
                }
                runs += TileRun(candidate, 0, null, GarasuNpu.lastError() ?: "it stopped part way")
                continue
            }
            val difference = reference?.takeIf { candidate.bits != 0 }?.let { meanDifference(it, upscaled) }
            // Every result is kept, to switch between them on the result screen
            runs += TileRun(candidate, millis, timings, null, difference, upscaled.asImageBitmap())
            if (reference == null && candidate.bits == 0) reference = upscaled
            if (millis < bestMillis) {
                best = upscaled
                bestMillis = millis
                bestModel = candidate
            }
        }
        val upscaled = best ?: return@exclusive UpscaleTestState.Error(engine, "it stopped part way")

        // Mixed, as pages are done: the 8-bit model, and the 16-bit one for tiles of soft shading
        val eight = GarasuNpu.Model.RealEsrgan420Int8
        val sixteen = GarasuNpu.Model.RealEsrgan420Int16
        if (
            engine == ENGINE_NPU_ESRGAN && !gpu && runs.any { it.model == eight && it.image != null } &&
            runs.any { it.model == sixteen && it.image != null }
        ) {
            onProgress(UpscaleTestState.Preparing)
            if (GarasuNpu.prepare(context, sixteen, accelerator) == null &&
                GarasuNpu.prepare(context, eight, accelerator) == null
            ) {
                onProgress(UpscaleTestState.Upscaling(engine, retrying = false))
                GarasuNpu.takeTimings()
                val start = SystemClock.elapsedRealtime()
                val mixed = GarasuNpu.upscale2x(band, gentleShare = GarasuPageUpscaler.MIXED_GENTLE)
                val millis = SystemClock.elapsedRealtime() - start
                val timings = GarasuNpu.takeTimings()
                runs += if (mixed != null) {
                    val difference = reference?.let { meanDifference(it, mixed) }
                    TileRun(eight, millis, timings, null, difference, mixed.asImageBitmap(), mixed = true)
                } else {
                    TileRun(eight, 0, null, GarasuNpu.lastError() ?: "it stopped part way", mixed = true)
                }
            }
        }

        // The 8-bit result with its faint shading evened out, which every page gets before it's saved
        runs.firstOrNull { it.model == eight && !it.mixed && it.image != null }?.let { run ->
            val page = run.image?.asAndroidBitmap()?.copy(Bitmap.Config.ARGB_8888, true) ?: return@let
            val start = System.nanoTime()
            if (GarasuGradients.even(page, waitedFor = true)) {
                val millis = (System.nanoTime() - start) / 1e6
                val difference = reference?.let { meanDifference(it, page) }
                runs += run.copy(difference = difference, image = page.asImageBitmap(), evenMillis = millis)
            } else {
                page.recycle()
            }
        }

        // Pages' model in more than one lane at once: is two pages at once faster on the NPU, and what does the
        // GPU add beside it
        val pageModel = GarasuPageUpscaler.pageModel(context)
        val measured = if (
            together && engine == ENGINE_NPU_ESRGAN && pageModel != null &&
            runs.any { it.model == pageModel && it.image != null }
        ) {
            onProgress(UpscaleTestState.Measuring)
            measureTogether(context, band, pageModel)
        } else {
            null
        }

        // The 8-bit result saved at each quality, as pages are saved, and opened as the reader opens them
        val saves = (runs.firstOrNull { it.evenMillis != null } ?: runs.firstOrNull { it.model == eight && !it.mixed })
            ?.image
            ?.takeIf { engine == ENGINE_NPU_ESRGAN && !gpu }
            ?.let { image ->
                onProgress(UpscaleTestState.Saving)
                measureSaving(image.asAndroidBitmap())
            }
            .orEmpty()

        val anime4k = model != GarasuNpu.Model.RealEsrgan
        val note = if (anime4k && GarasuAnime4K.prepare(context, GarasuPageUpscaler.variant())) {
            GarasuAnime4K.upscale2x(band)?.let { gpu ->
                val difference = meanDifference(upscaled, gpu)
                gpu.recycle()
                "%.1f%%".format(difference * 100)
            }
        } else {
            null
        }
        UpscaleTestState.Done(
            original = band.asImageBitmap(),
            upscaled = upscaled.asImageBitmap(),
            millis = bestMillis,
            pageMillis = bestMillis * height / band.height,
            device = "",
            mode = engine,
            broken = GarasuUpscaler.looksBroken(band, upscaled),
            fellBackFrom = null,
            note = note,
            tileRuns = runs,
            npuModel = bestModel.takeIf { models.size > 1 },
            together = measured,
            saves = saves,
        )
    }
}

/** The median of [times]. */
private fun median(times: List<Double>): Double = times.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

/**
 * [upscaled] saved at each quality pages can be saved at ([GarasuPageUpscaler.QUALITIES]), as pages are saved, and
 * opened again five times each with the reader's decoder.
 */
private fun measureSaving(upscaled: Bitmap): List<SaveRun> = GarasuPageUpscaler.QUALITIES.mapNotNull { quality ->
    val tries = 5
    var bytes = ByteArray(0)
    val saves = mutableListOf<Double>()
    repeat(tries) {
        val stream = ByteArrayOutputStream(upscaled.byteCount / 8)
        val start = System.nanoTime()
        if (!upscaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)) return@mapNotNull null
        saves += (System.nanoTime() - start) / 1e6
        bytes = stream.toByteArray()
    }
    var opened: Bitmap? = null
    val opens = mutableListOf<Double>()
    repeat(tries) {
        opened?.recycle()
        val start = System.nanoTime()
        val decoder = ImageDecoder.newInstance(ByteArrayInputStream(bytes)) ?: return@mapNotNull null
        opened = try {
            decoder.decode()
        } finally {
            decoder.recycle()
        }
        opens += (System.nanoTime() - start) / 1e6
    }
    val image = opened ?: return@mapNotNull null
    SaveRun(quality, bytes.size, median(saves), median(opens), meanDifference(upscaled, image), image.asImageBitmap())
}

/** [block]'s result and how long it took, in ms. */
private inline fun <T> timed(block: () -> T): Pair<T, Long> {
    val start = SystemClock.elapsedRealtime()
    val result = block()
    return result to SystemClock.elapsedRealtime() - start
}

/** Runs lane [lane]'s model once on a small piece of [band], so its first run's setting up isn't timed. */
private suspend fun warmUp(band: Bitmap, lane: Int) {
    Bitmap.createBitmap(band, 0, 0, min(64, band.width), min(64, band.height)).let { piece ->
        GarasuNpu.upscale2x(piece, lane)?.recycle()
        if (piece !== band) piece.recycle()
    }
}

/**
 * [model] on [band] in lanes at once (with every lane to the test): two at once on the NPU, saving whether
 * downloads should, and the NPU and the GPU at once. Each step that runs lanes at once is noted, so the next test
 * knows if it closed the app.
 */
private suspend fun measureTogether(context: Context, band: Bitmap, model: GarasuNpu.Model): Together? {
    val npu = GarasuNpu.Accelerator.Npu
    val main = GarasuPageUpscaler.Lane.Main.native
    val second = GarasuPageUpscaler.Lane.Second.native
    val gpuLane = GarasuPageUpscaler.Lane.Gpu.native
    if (GarasuNpu.prepare(context, model, npu, main) != null) return null
    // One part alone, now (as warm as the runs below)
    val (single, alone) = timed { GarasuNpu.upscale2x(band, main) }
    single ?: return null
    var result = Together(model, alone)

    // Two at once on the NPU (a copy of the band for the second, so each has its own)
    val secondError = GarasuNpu.prepare(context, model, npu, second)
    if (secondError != null) {
        result = result.copy(twoError = secondError)
    } else {
        warmUp(band, second)
        val copy = band.copy(Bitmap.Config.ARGB_8888, false)
        val (pair, both) = GarasuUpscaler.noted(context, STEP_TWO_AT_ONCE) {
            timed {
                coroutineScope {
                    val first = async(Dispatchers.IO) { GarasuNpu.upscale2x(band, main) }
                    val other = async(Dispatchers.IO) { GarasuNpu.upscale2x(copy, second) }
                    first.await() to other.await()
                }
            }
        }
        copy.recycle()
        val (first, other) = pair
        // Each should be the page alone, exactly
        val same = first != null && other != null && meanDifference(single, first) < 0.001 &&
            meanDifference(single, other) < 0.001
        first?.recycle()
        other?.recycle()
        result = result.copy(
            twoAtOnce = both,
            faster = same,
            twoError = if (same) null else GarasuNpu.lastError(second) ?: "the two results differ",
        )
    }

    // The NPU and the GPU at once (the GPU with its model, in floats)
    val gpuModel = GarasuNpu.Model.RealEsrgan420
    if (GarasuPageUpscaler.canUseGpuToo(context) && GarasuNpu.hasModel(context, gpuModel)) {
        val gpuError = GarasuNpu.prepare(context, gpuModel, GarasuNpu.Accelerator.Gpu, gpuLane)
        if (gpuError != null) {
            result = result.copy(gpuError = gpuError)
        } else {
            warmUp(band, gpuLane)
            val (gpuSingle, gpuAlone) = timed { GarasuNpu.upscale2x(band, gpuLane) }
            gpuSingle?.recycle()
            if (gpuSingle == null) {
                result = result.copy(gpuError = GarasuNpu.lastError(gpuLane) ?: "it stopped part way")
            } else {
                val copy = band.copy(Bitmap.Config.ARGB_8888, false)
                val times = GarasuUpscaler.noted(context, STEP_WITH_GPU) {
                    coroutineScope {
                        val onNpu = async(Dispatchers.IO) { timed { GarasuNpu.upscale2x(band, main) } }
                        val onGpu = async(Dispatchers.IO) { timed { GarasuNpu.upscale2x(copy, gpuLane) } }
                        onNpu.await() to onGpu.await()
                    }
                }
                copy.recycle()
                val (npuRun, gpuRun) = times
                npuRun.first?.recycle()
                gpuRun.first?.recycle()
                result = if (npuRun.first != null && gpuRun.first != null) {
                    result.copy(gpuAlone = gpuAlone, npuBesideGpu = npuRun.second, gpuBesideNpu = gpuRun.second)
                } else {
                    result.copy(gpuError = "it stopped part way")
                }
            }
        }
    }
    single.recycle()

    // What downloads do from now on: whichever gives more pages than the NPU alone, by enough to be worth it (two
    // at once from 1.25 times the pages, the GPU from 1.2 times: running beside the NPU can slow it down)
    val twoGain = result.twoAtOnce?.takeIf { result.faster }?.let { 2.0 * alone / it.coerceAtLeast(1) } ?: 0.0
    val gpuGain = gpuGain(result) ?: 0.0
    val useTwo = twoGain >= 1.25 && twoGain >= gpuGain
    val useGpu = gpuGain >= 1.2 && gpuGain > twoGain
    GarasuPageUpscaler.setTwoAtOnce(context, useTwo)
    if (gpuGain > 0.0) GarasuPageUpscaler.setGpuToo(context, useGpu)
    return result.copy(faster = useTwo, gpuFaster = useGpu)
}

/** How many times the pages of the NPU alone the NPU and the GPU give at once, or null if that wasn't timed. */
private fun gpuGain(together: Together): Double? {
    val npu = together.npuBesideGpu ?: return null
    val gpu = together.gpuBesideNpu ?: return null
    return (1.0 / npu.coerceAtLeast(1) + 1.0 / gpu.coerceAtLeast(1)) * together.alone
}

/** The mean difference between two images of the same size, from 0 to 1 (every 4th pixel of every 4th row). */
private fun meanDifference(a: Bitmap, b: Bitmap): Double {
    if (a.width != b.width || a.height != b.height) return 1.0
    val rowA = IntArray(a.width)
    val rowB = IntArray(b.width)
    var total = 0L
    var count = 0L
    for (y in 0 until a.height step 4) {
        a.getPixels(rowA, 0, a.width, 0, y, a.width, 1)
        b.getPixels(rowB, 0, b.width, 0, y, b.width, 1)
        for (x in 0 until a.width step 4) {
            for (shift in intArrayOf(16, 8, 0)) {
                total += kotlin.math.abs((rowA[x] shr shift and 0xFF) - (rowB[x] shr shift and 0xFF))
            }
            count += 3
        }
    }
    return if (count == 0L) 1.0 else total.toDouble() / count / 255.0
}

@Composable
private fun modeName(mode: Int): String = stringResource(
    when (mode) {
        ENGINE_ANIME4K -> KMR.strings.garasu_upscale_engine_anime4k_gpu
        ENGINE_NPU_ANIME4K -> KMR.strings.garasu_upscale_engine_anime4k_npu
        ENGINE_NPU_ESRGAN -> KMR.strings.garasu_upscale_engine_esrgan_npu
        ENGINE_GPU_ESRGAN -> KMR.strings.garasu_upscale_engine_esrgan_gpu
        GarasuUpscaler.MODE_GPU -> KMR.strings.garasu_upscale_mode_gpu
        GarasuUpscaler.MODE_GPU_FULL -> KMR.strings.garasu_upscale_mode_gpu_full
        else -> KMR.strings.garasu_upscale_mode_cpu
    },
)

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

/** Anime4K on the GPU or the NPU, and Real-ESRGAN on the NPU (what pages use) or the GPU (the fallback). */
@Composable
private fun EngineSwitcher(mode: Int, onMode: (TestRequest) -> Unit, modifier: Modifier = Modifier) {
    val selected = when (mode) {
        ENGINE_ANIME4K -> 0
        ENGINE_NPU_ANIME4K -> 1
        ENGINE_NPU_ESRGAN -> 2
        else -> 3
    }
    GlassSegmentedControl(
        options = listOf(
            modeName(ENGINE_ANIME4K),
            modeName(ENGINE_NPU_ANIME4K),
            modeName(ENGINE_NPU_ESRGAN),
            modeName(ENGINE_GPU_ESRGAN),
        ),
        selectedIndex = selected,
        onSelect = {
            if (it != selected) {
                onMode(
                    when (it) {
                        0 -> TestRequest(ENGINE_ANIME4K, false)
                        1 -> TestRequest(ENGINE_NPU_ANIME4K, false)
                        2 -> TestRequest(ENGINE_NPU_ESRGAN, false)
                        else -> TestRequest(ENGINE_GPU_ESRGAN, false)
                    },
                )
            }
        },
        modifier = modifier,
    )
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
private fun Comparison(
    result: UpscaleTestState.Done,
    chapterPages: Int,
    onMode: (TestRequest) -> Unit,
    crashedTogether: GarasuPageUpscaler.Lane?,
) {
    val context = LocalContext.current
    var split by remember { mutableFloatStateOf(0.5f) }
    // The NPU model shown (the fastest at first; a tap on another's line shows that one)
    var shown by remember(result) {
        mutableStateOf(
            // (as pages are saved, where there's such a result)
            result.tileRuns.firstOrNull { it.model == result.npuModel && it.evenMillis != null }
                ?: result.tileRuns.firstOrNull { it.model == result.npuModel },
        )
    }
    // A saved version, when one of those lines was tapped
    var shownSave by remember(result) { mutableStateOf<SaveRun?>(null) }
    val upscaledImage = shownSave?.image ?: shown?.image ?: result.upscaled
    val millis = shown?.millis ?: result.millis
    val pageMillis = if (shown != null && result.millis > 0) {
        result.pageMillis * millis / result.millis
    } else {
        result.pageMillis
    }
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
                drawImage(upscaledImage, dstOffset = offset, dstSize = drawSize, filterQuality = FilterQuality.Low)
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
                EngineSwitcher(mode = result.mode, onMode = onMode, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(8.dp))
                if (result.broken) {
                    Text(
                        text = stringResource(KMR.strings.garasu_upscale_test_wrong, modeName(result.mode)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (result.fellBackFrom != null) {
                    Text(
                        text = stringResource(
                            KMR.strings.garasu_upscale_test_fell_back,
                            modeName(result.fellBackFrom),
                            modeName(result.mode),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                }
                if (result.note != null) {
                    Text(
                        text = stringResource(KMR.strings.garasu_upscale_test_npu_matches, result.note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                }
                for (run in result.tileRuns) {
                    val timings = run.timings
                    val label = if (run.mixed) {
                        stringResource(KMR.strings.garasu_upscale_test_npu_variant_mixed, run.model.tile)
                    } else {
                        npuVariant(run.model)
                    }
                    val selected = run === shown && shownSave == null
                    val lineColor = if (selected) Color.White else Color.White.copy(alpha = 0.7f)
                    val lineWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    val pick = Modifier.clickable(enabled = run.image != null) {
                        shown = run
                        shownSave = null
                    }
                    Text(
                        text = if (run.evenMillis != null) {
                            // Over the band, then over the page
                            stringResource(
                                KMR.strings.garasu_upscale_test_evened,
                                run.evenMillis.roundToInt(),
                                (run.evenMillis * result.pageMillis / result.millis.coerceAtLeast(1)).roundToInt(),
                            )
                        } else if (run.error != null || timings == null) {
                            stringResource(KMR.strings.garasu_upscale_test_npu_tiles_failed, label, run.error ?: "")
                        } else {
                            stringResource(
                                KMR.strings.garasu_upscale_test_npu_tiles,
                                label,
                                formatDuration(run.millis),
                                timings.tiles.toInt(),
                                String.format(Locale.getDefault(), "%.0f", timings.npuMillis),
                                String.format(Locale.getDefault(), "%.0f", timings.copyMillis),
                            ) + if (timings.skipped > 0) {
                                // Garasu: tiles of one flat colour don't go through the model
                                " · " +
                                    stringResource(KMR.strings.garasu_upscale_test_npu_skipped, timings.skipped.toInt())
                            } else {
                                ""
                            } + if (run.mixed) {
                                // How many went through the 16-bit model
                                " · " + stringResource(
                                    KMR.strings.garasu_upscale_test_npu_precise,
                                    timings.precise.toInt(),
                                    timings.tiles.toInt(),
                                )
                            } else {
                                ""
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = lineWeight,
                        color = lineColor,
                        modifier = pick,
                    )
                    if (run.difference != null && run.evenMillis == null) {
                        Text(
                            text = stringResource(
                                KMR.strings.garasu_upscale_test_npu_difference,
                                label,
                                String.format(Locale.getDefault(), "%.2f%%", run.difference * 100),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = lineWeight,
                            color = lineColor,
                            modifier = pick,
                        )
                    }
                }
                TogetherLines(result.together, crashedTogether)
                val pageScale = result.pageMillis.toDouble() / result.millis.coerceAtLeast(1)
                SaveLines(result.saves, pageScale, shownSave) { shownSave = it }
                if (result.tileRuns.count { it.image != null } > 1) {
                    Text(
                        text = stringResource(KMR.strings.garasu_upscale_test_npu_pick),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.6f),
                    )
                }
                val shownModel = shown?.model ?: result.npuModel
                val where = if (shownModel != null) {
                    "${modeName(result.mode)} (${npuVariant(shownModel)})"
                } else if (result.mode >= ENGINE_ANIME4K) {
                    modeName(result.mode)
                } else if (result.mode == GarasuUpscaler.MODE_CPU) {
                    result.device
                } else {
                    "${result.device} (${modeName(result.mode)})"
                }
                Text(
                    text = stringResource(
                        KMR.strings.garasu_upscale_test_part,
                        "${result.original.width}×${result.original.height}",
                        formatDuration(millis),
                        where,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
                Text(
                    text = stringResource(
                        KMR.strings.garasu_upscale_test_estimate,
                        formatDuration(pageMillis),
                        chapterPages,
                        formatDuration(pageMillis * chapterPages),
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

/**
 * What saving the result at each quality took ([saves]), per page ([pageScale]: a page over the band), each line
 * showing that version when tapped ([onPick]; [shown] is the one shown).
 */
@Composable
private fun SaveLines(saves: List<SaveRun>, pageScale: Double, shown: SaveRun?, onPick: (SaveRun) -> Unit) {
    if (saves.isEmpty()) return
    for (save in saves) {
        val selected = save === shown
        Text(
            text = stringResource(
                KMR.strings.garasu_upscale_test_save,
                save.quality,
                String.format(Locale.getDefault(), "%.1f MB", save.bytes * pageScale / 1_000_000),
                (save.saveMillis * pageScale).roundToInt(),
                (save.openMillis * pageScale).roundToInt(),
                String.format(Locale.getDefault(), "%.2f%%", save.difference * 100),
            ),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.7f),
            modifier = Modifier.clickable { onPick(save) },
        )
    }
    Text(
        text = stringResource(KMR.strings.garasu_upscale_test_save_now, GarasuPageUpscaler.quality()),
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.6f),
    )
}

/** What [together] found (lanes at once), and a lane turned off because it closed the app last time. */
@Composable
private fun TogetherLines(together: Together?, crashed: GarasuPageUpscaler.Lane?) {
    val lines = buildList {
        when (crashed) {
            GarasuPageUpscaler.Lane.Second -> add(stringResource(KMR.strings.garasu_upscale_test_two_crashed))
            GarasuPageUpscaler.Lane.Gpu -> add(stringResource(KMR.strings.garasu_upscale_test_gpu_crashed))
            else -> {}
        }
        together ?: return@buildList
        val two = together.twoAtOnce
        if (two != null && together.twoError == null) {
            add(
                stringResource(
                    KMR.strings.garasu_upscale_test_two_at_once,
                    npuVariant(together.model),
                    formatDuration(two),
                    formatDuration(together.alone),
                    String.format(Locale.getDefault(), "%.1f", 2.0 * together.alone / two.coerceAtLeast(1)),
                ),
            )
            add(
                stringResource(
                    if (together.faster) {
                        KMR.strings.garasu_upscale_test_two_at_once_on
                    } else {
                        KMR.strings.garasu_upscale_test_two_at_once_off
                    },
                ),
            )
        } else if (together.twoError != null) {
            add(stringResource(KMR.strings.garasu_upscale_test_two_at_once_failed, together.twoError))
        }
        val npu = together.npuBesideGpu
        val gpu = together.gpuBesideNpu
        val gpuAlone = together.gpuAlone
        val gain = gpuGain(together)
        if (npu != null && gpu != null && gpuAlone != null && gain != null) {
            add(
                stringResource(
                    KMR.strings.garasu_upscale_test_with_gpu,
                    String.format(Locale.getDefault(), "%.1f", gain),
                    formatDuration(npu),
                    formatDuration(gpu),
                    formatDuration(together.alone),
                    formatDuration(gpuAlone),
                ),
            )
            add(
                stringResource(
                    if (together.gpuFaster) {
                        KMR.strings.garasu_upscale_test_with_gpu_on
                    } else {
                        KMR.strings.garasu_upscale_test_with_gpu_off
                    },
                ),
            )
        } else if (together.gpuError != null) {
            add(stringResource(KMR.strings.garasu_upscale_test_with_gpu_failed, together.gpuError))
        }
    }
    for (line in lines) {
        Text(text = line, style = MaterialTheme.typography.bodySmall, color = Color.White)
    }
}

/** How [model] runs: its tile size, and its integer size if it isn't in floats. */
@Composable
private fun npuVariant(model: GarasuNpu.Model): String = when (model.bits) {
    8 -> stringResource(KMR.strings.garasu_upscale_test_npu_variant_int8, model.tile)
    16 -> stringResource(KMR.strings.garasu_upscale_test_npu_variant_int16, model.tile)
    else -> stringResource(KMR.strings.garasu_upscale_test_npu_variant, model.tile)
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
