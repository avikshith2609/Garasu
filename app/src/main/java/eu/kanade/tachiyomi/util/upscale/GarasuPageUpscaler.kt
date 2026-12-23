package eu.kanade.tachiyomi.util.upscale

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import logcat.LogPriority
import okio.Buffer
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.OutputStream
import java.util.EnumMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

// KMK -->
/**
 * Garasu: turns one page image into its upscaled JPEG with Real-ESRGAN on the NPU ([GarasuNpu]), for the reader
 * (pages just ahead of the one being read), the downloader (each page as it arrives) and the background upscaler
 * (older downloads). Where the NPU can't run, pages stay as they are, or, with the GPU fallback on,
 * are upscaled with the same network on the GPU (LiteRT's GPU accelerator).
 *
 * One page at a time in each [Lane]: the reader's pages go first, and downloads and the background wait while one
 * is waiting. Download pages go in the order of the download queue (the first chapter's pages first, so chapters
 * finish one after another), and can also use the NPU a second time at once (where the Upscale test found that
 * faster) and the GPU beside it (Settings → Downloads). Work that isn't for the page about to be shown pauses for a
 * moment between groups of tiles while the reader scrolls.
 */
object GarasuPageUpscaler {

    /**
     * Who the NPU goes to first: a page on screen waiting for it ([Now]), then the reader's pages ahead, then
     * downloads, then the background. Work below one that's waiting gives the NPU up between tiles.
     */
    enum class Priority { Now, Reader, Download, Background }

    /**
     * Where pages are upscaled at the same time, each one lane of GarasuNpu ([native]). Every page can go to [Main];
     * download and background pages also to [Second] and [Gpu], where those are on ([lanesFor]).
     */
    enum class Lane(val native: Int) {
        /** The NPU (or the GPU, as the fallback where the NPU can't be used). */
        Main(0),

        /** The NPU again, beside [Main], where the Upscale test found two pages at once faster. */
        Second(1),

        /** The GPU beside the NPU, where Settings → Downloads says so. */
        Gpu(2),
    }

    enum class Result {
        /** The JPEG was written. */
        Upscaled,

        /** The page stays as it is (animated, too small or too big, out of memory, couldn't be read). */
        Kept,

        /** Upscaling doesn't work on this device (it drew a page wrong); it's turned off. */
        Broken,
    }

    /**
     * Why a page stays as it is. [lasting]: it would every time (the page is animated, too large or too small, or
     * can't be read), so it's noted as kept and not tried again; the others are tried again later.
     */
    enum class Kept(val tag: String, val lasting: Boolean) {
        Animated("animated", true),
        Size("size", true),
        Unreadable("unreadable", true),
        Off("off", false),
        Memory("memory", false),
        Failed("failed", false),
        ;

        companion object {
            fun of(tag: String?): Kept? = entries.firstOrNull { it.tag == tag }
        }
    }

    /*
     * The upscaled pages' JPEG quality (Settings → Downloads; the Upscale test measures each here). At 92, near-flat
     * dark areas (a dark coat, a night sky) came out in stair steps along the 8 and 16 px blocks, as each block is
     * rounded to one level; higher keeps more of each block's shading, in bigger files that take longer to open.
     */
    val QUALITIES = listOf(92, 95, 97, 99)

    fun quality(): Int = readerPreferences.garasuUpscaleQuality.get().coerceIn(QUALITIES.first(), 100)

    /** No image file can be wider or taller than this (JPEG's limit). */
    private const val MAX_SIDE = 65_535

    /** Results checked against their page this run of the app (a broken upscaler shows on the first one). */
    private const val CHECKS = 3

    private const val PREFS = "garasu_page_upscaler"
    private const val PREF_BROKEN = "broken"

    /** The NPU couldn't take the model on this device: pages go to the GPU, if the fallback is on. */
    private const val PREF_NPU_FAILED = "npu_failed"

    /** The Upscale test found two pages at once on the NPU faster: downloads use [Lane.Second]. */
    private const val PREF_TWO_AT_ONCE = "two_at_once"

    /** The app closed (natively) while [Lane.Second] was at work, which then turned itself off. */
    private const val PREF_SECOND_CRASHED = "second_crashed"

    /** The app closed (natively) while [Lane.Gpu] was at work, which then turned itself off. */
    private const val PREF_GPU_CRASHED = "gpu_crashed"

    /** The lanes beside [Lane.Main] at work, noted so a native crash during one turns it off (see checkSideLanes). */
    private const val SIDE_LANES_FILE = "garasu-side-lanes"

    private val readerPreferences: ReaderPreferences by lazy { Injekt.get<ReaderPreferences>() }

    /** A job waiting for a lane: the best one goes first ([priority], then [rank], then whoever came first). */
    private class Ticket(
        val priority: Priority,
        val rank: () -> Long,
        val lanes: Set<Lane>,
        val order: Long,
        /** Every lane at once (the Upscale test). */
        val whole: Boolean = false,
    ) {
        val granted = CompletableDeferred<Lane>()

        /** The lane it was given (set under lanesLock). */
        var lane: Lane? = null
    }

    private val lanesLock = Any()

    /** Jobs waiting for a lane. */
    private val tickets = mutableListOf<Ticket>()

    /** The lanes in use, and the priority of the job in each. */
    private val holders = EnumMap<Lane, Priority>(Lane::class.java)
    private var nextOrder = 0L

    private val ticketOrder = compareBy<Ticket>({ it.priority }, { it.rank() }, { it.order })

    /** The lanes beside [Lane.Main] turned off for this run of the app (they failed). */
    private val failedLanes = ConcurrentHashMap.newKeySet<Lane>()

    /** A page for the reader waits or is being upscaled: [Lane.Second] steps aside meanwhile, as it shares the NPU. */
    private fun readerBusy(): Boolean =
        tickets.any { it.priority <= Priority.Reader } || holders.values.any { it <= Priority.Reader }

    /** Gives each free lane to the best job waiting for it (under [lanesLock]). */
    private fun dispatch() {
        tickets.firstOrNull { it.whole }?.let { whole ->
            if (holders.isEmpty()) {
                tickets.remove(whole)
                Lane.entries.forEach { holders[it] = whole.priority }
                whole.lane = Lane.Main
                whole.granted.complete(Lane.Main)
            }
            return
        }
        for (lane in Lane.entries) {
            if (tickets.isEmpty()) return
            if (lane in holders || (lane == Lane.Second && readerBusy())) continue
            val best = tickets.filter { lane in it.lanes }.minWithOrNull(ticketOrder) ?: continue
            tickets.remove(best)
            holders[lane] = best.priority
            best.lane = lane
            best.granted.complete(lane)
        }
    }

    /**
     * Takes one of [lanes] (or, [whole], all of them), after every job above [priority] waiting for it, and the
     * same priority's with a lower [rank] (an earlier place in the download queue).
     */
    private suspend fun acquire(
        priority: Priority,
        lanes: Set<Lane>,
        rank: () -> Long = { 0L },
        whole: Boolean = false,
    ): Lane {
        val ticket = synchronized(lanesLock) {
            Ticket(priority, rank, lanes, nextOrder++, whole).also {
                tickets += it
                dispatch()
            }
        }
        try {
            return ticket.granted.await()
        } catch (e: CancellationException) {
            synchronized(lanesLock) {
                // Given a lane just as it stopped: it's given back
                if (!tickets.remove(ticket)) {
                    if (whole) holders.clear() else ticket.lane?.let { holders.remove(it) }
                }
                dispatch()
            }
            throw e
        }
    }

    private fun release(lane: Lane) = synchronized(lanesLock) {
        holders.remove(lane)
        dispatch()
    }

    /** Whether the job in [lane] should give it up for a moment (between tiles), for a job above it. */
    private fun shouldGiveWay(lane: Lane, priority: Priority): Boolean = synchronized(lanesLock) {
        tickets.any { it.priority < priority && lane in it.lanes } || (lane == Lane.Second && readerBusy())
    }

    /** The lanes a page of [priority] can use: download and background pages also those beside the NPU. */
    private fun lanesFor(context: Context, priority: Priority): Set<Lane> {
        if (priority < Priority.Download) return setOf(Lane.Main)
        val (_, on) = engine(context) ?: return setOf(Lane.Main)
        if (on != GarasuNpu.Accelerator.Npu) return setOf(Lane.Main)
        checkSideLanes(context)
        // (hot: one page at a time, as two at once heat the device more for less than twice the pages)
        val cool = heat(context) < EASE
        return buildSet {
            add(Lane.Main)
            if (cool && twoAtOnce(context) && Lane.Second !in failedLanes) add(Lane.Second)
            if (cool && gpuToo(context) && Lane.Gpu !in failedLanes) add(Lane.Gpu)
        }
    }

    /*
     * Heat: work nobody waits for (downloads and the background, not the reader's pages) goes as fast as it can until
     * the device is nearly as hot as Android lets it get, from Android's forecast (thermal headroom: 1 is where it
     * holds the device back hard; it starts to, lightly, at about 0.85, and moderately at about 0.95). From [EASE]
     * pages go one at a time, each followed by a rest that's longer the closer it is to 1: there, as long as the page
     * took. At [STOP] no new page starts until it's back under [RESUME].
     */
    private const val EASE = 0.92f
    private const val STOP = 1f
    private const val RESUME = 0.95f

    /** The longest rest after a page (ms). */
    private const val LONGEST_REST = 10_000L

    private var heatAt = 0L
    private var heatValue = 0f

    /** From [STOP] until it's under [RESUME]. */
    @Volatile
    private var stopped = false

    /** No page of work nobody waits for starts before this (SystemClock.elapsedRealtime). */
    @Volatile
    private var restUntil = 0L

    /** How work nobody waits for is held back: how hot the device is (100: Android's limit), and whether it waits. */
    data class Cooling(val percent: Int, val stopped: Boolean)

    private val mutableCooling = MutableStateFlow<Cooling?>(null)

    /** Not null while work nobody waits for is slowed down, or waiting, for the device to cool. */
    val cooling: StateFlow<Cooling?> = mutableCooling.asStateFlow()

    /** The forecast of the device's heat (see [EASE]), read at most every 5 seconds (Android asks for 1 at most). */
    @Synchronized
    fun heat(context: Context): Float {
        val now = SystemClock.elapsedRealtime()
        if (heatAt != 0L && now - heatAt < 5_000) return heatValue
        heatAt = now
        val power = context.getSystemService(PowerManager::class.java) ?: return 0f
        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            power.getThermalHeadroom(10).takeUnless { it.isNaN() }
        } else {
            null
        }
        heatValue = headroom ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when (power.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> 0f
                PowerManager.THERMAL_STATUS_LIGHT -> 0.85f
                PowerManager.THERMAL_STATUS_MODERATE -> 0.95f
                else -> STOP
            }
        } else {
            0f
        }
        stopped = heatValue >= STOP || (stopped && heatValue >= RESUME)
        mutableCooling.value = if (stopped || heatValue >= EASE) {
            Cooling((heatValue * 100).roundToInt(), stopped)
        } else {
            null
        }
        return heatValue
    }

    /** Whether work nobody waits for can't start a page now. */
    private fun mustRest(context: Context): Boolean {
        heat(context)
        return stopped || restUntil > SystemClock.elapsedRealtime()
    }

    /** Waits until it can. */
    private suspend fun waitForHeat(context: Context) {
        while (mustRest(context)) {
            val rest = restUntil - SystemClock.elapsedRealtime()
            delay(if (stopped) 5_000L else rest.coerceAtLeast(1L))
        }
    }

    /** After a page of work nobody waits for that had its lane for [millis]: the rest its heat asks for. */
    private fun restAfter(context: Context, millis: Long) {
        val share = ((heat(context) - EASE) / (STOP - EASE)).coerceIn(0f, 1f)
        if (share == 0f) return
        val rest = (millis * share).toLong().coerceAtMost(LONGEST_REST)
        restUntil = maxOf(restUntil, SystemClock.elapsedRealtime() + rest)
    }

    /** Whether downloads upscale two pages at once on the NPU (the Upscale test found it faster). */
    fun twoAtOnce(context: Context): Boolean = prefs(context).getBoolean(PREF_TWO_AT_ONCE, false)

    /** The Upscale test's finding: two pages at once on the NPU are faster ([faster]) or not. */
    fun setTwoAtOnce(context: Context, faster: Boolean) {
        prefs(context).edit().putBoolean(PREF_TWO_AT_ONCE, faster).putBoolean(PREF_SECOND_CRASHED, false).apply()
        failedLanes.remove(Lane.Second)
    }

    /** What's known of two pages at once on the NPU here, for Settings. */
    enum class TwoAtOnce { Untested, On, Off, Crashed }

    fun twoAtOnceState(context: Context): TwoAtOnce {
        val prefs = prefs(context)
        return when {
            prefs.getBoolean(PREF_SECOND_CRASHED, false) -> TwoAtOnce.Crashed
            !prefs.contains(PREF_TWO_AT_ONCE) -> TwoAtOnce.Untested
            prefs.getBoolean(PREF_TWO_AT_ONCE, false) && Lane.Second !in failedLanes -> TwoAtOnce.On
            else -> TwoAtOnce.Off
        }
    }

    /** Whether downloads can use the GPU beside the NPU here (the setting aside). */
    fun canUseGpuToo(context: Context): Boolean = npuUsable(context) && canUseGpu(context)

    private fun gpuToo(context: Context): Boolean =
        readerPreferences.garasuUpscaleGpuToo.get() && canUseGpuToo(context)

    /** Whether the GPU beside the NPU was turned off because the app closed while it was upscaling. */
    fun gpuTooCrashed(context: Context): Boolean = prefs(context).getBoolean(PREF_GPU_CRASHED, false)

    /** The Upscale test's finding: the NPU and the GPU at once give enough more pages ([faster]) or not. */
    fun setGpuToo(context: Context, faster: Boolean) {
        if (faster) retryGpuToo(context)
        readerPreferences.garasuUpscaleGpuToo.set(faster)
    }

    /** Switched on again: the GPU is tried again beside the NPU. */
    fun retryGpuToo(context: Context) {
        prefs(context).edit().putBoolean(PREF_GPU_CRASHED, false).apply()
        failedLanes.remove(Lane.Gpu)
    }

    /** The lanes beside [Lane.Main] at work now, as noted in [SIDE_LANES_FILE]. */
    private val busySideLanes = ConcurrentHashMap.newKeySet<Lane>()

    @Volatile
    private var sideLanesChecked = false

    /**
     * Once a run: if the app closed natively (a crash in the accelerator's driver, say) while a lane beside
     * [Lane.Main] was at work, that lane is turned off (two at once until the Upscale test finds it fine again, and
     * the GPU until it's switched on again), so it can't keep closing the app.
     */
    private fun checkSideLanes(context: Context) {
        if (sideLanesChecked) return
        synchronized(busySideLanes) {
            if (sideLanesChecked) return
            sideLanesChecked = true
            val file = File(context.noBackupFilesDir, SIDE_LANES_FILE)
            val busy = try {
                if (file.isFile) {
                    file.readText().split(',').mapNotNull { name -> Lane.entries.firstOrNull { it.name == name } }
                } else {
                    emptyList()
                }
            } catch (e: Exception) {
                emptyList()
            }
            file.delete()
            if (busy.isEmpty() || !crashedNatively(context)) return
            logcat(LogPriority.ERROR) { "Garasu: the app closed while upscaling in $busy; turned off" }
            busy.forEach { turnOffAfterCrash(context, it) }
        }
    }

    /** The app closed while [lane] (beside [Lane.Main]) was at work: it's turned off, and that's noted. */
    fun turnOffAfterCrash(context: Context, lane: Lane) {
        when (lane) {
            Lane.Main -> return
            Lane.Second -> prefs(context).edit()
                .putBoolean(PREF_TWO_AT_ONCE, false)
                .putBoolean(PREF_SECOND_CRASHED, true)
                .apply()
            Lane.Gpu -> {
                prefs(context).edit().putBoolean(PREF_GPU_CRASHED, true).apply()
                readerPreferences.garasuUpscaleGpuToo.set(false)
            }
        }
    }

    /** Whether the app's last run ended in a native crash (Android 11+ says; before that, it's taken as one). */
    private fun crashedNatively(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        val manager = context.getSystemService(ActivityManager::class.java) ?: return true
        return try {
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()?.reason ==
                ApplicationExitInfo.REASON_CRASH_NATIVE
        } catch (e: Exception) {
            true
        }
    }

    /** Notes [lane] (beside [Lane.Main]) at work, or done ([busy] false). */
    private fun noteSideLane(context: Context, lane: Lane, busy: Boolean) {
        if (lane == Lane.Main) return
        synchronized(busySideLanes) {
            if (busy) busySideLanes.add(lane) else busySideLanes.remove(lane)
            val file = File(context.noBackupFilesDir, SIDE_LANES_FILE)
            try {
                if (busySideLanes.isEmpty()) file.delete() else file.writeText(busySideLanes.joinToString(","))
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Garasu: couldn't note a lane at work" }
            }
        }
    }

    /** Results checked against their page this run of the app, in each lane (a broken one shows on the first). */
    private val checked = IntArray(Lane.entries.size)

    /** How a page was upscaled: where, and with how many bits (8, 16, or 32 for full precision). */
    data class How(val on: GarasuNpu.Accelerator, val bits: Int)

    private fun bitsOf(model: GarasuNpu.Model) = if (model.bits > 0) model.bits else 32

    /** A page's bits when its tiles of soft shading went through the 16-bit model and the rest the 8-bit one. */
    const val MIXED_BITS = 12

    /**
     * Mixed: a tile goes through the 16-bit model when at least this share of its 8 x 8 blocks are soft shading,
     * and that shading changes across it (npu_runner.cpp's Tiler::wantsPrecise).
     */
    const val MIXED_GENTLE = 0.1f

    /**
     * The 16-bit model for pages' tiles of soft shading, beside the 8-bit one for the rest, where that's on
     * (Settings → Downloads) and this build has it in the same tiles; null otherwise.
     */
    fun mixedModel(context: Context): GarasuNpu.Model? {
        if (!readerPreferences.garasuUpscaleMixed.get()) return null
        val page = pageModel(context) ?: return null
        val precise = GarasuNpu.Model.RealEsrgan420Int16
        if (page.bits != 8 || page.tile != precise.tile || !GarasuNpu.hasModel(context, precise)) return null
        return precise.takeIf { GarasuNpu.paddingOf(context, it) == GarasuNpu.paddingOf(context, page) }
    }

    /**
     * What happened to a downloading chapter's pages, by chapter id, until it's archived: the files upscaled (and how)
     * and the ones kept for good (and why). Also written to [PROGRESS] in its folder, so a download that goes on
     * after the app restarted still knows.
     */
    private class Progress {
        val upscaled = ConcurrentHashMap<String, How>()
        val kept = ConcurrentHashMap<String, Kept>()

        /** The width of a page noted as upscaled (see upscaleDownloadedPage), once looked at. */
        @Volatile
        var upscaledWidth: Int? = null
    }

    private val downloads = ConcurrentHashMap<Long, Progress>()

    /** A downloading chapter's [Progress], in its folder until it's archived (not one of its pages). */
    const val PROGRESS = "garasu-upscaling.txt"

    private fun progressOf(chapterId: Long, dir: UniFile): Progress = downloads.getOrPut(chapterId) {
        Progress().also { progress ->
            val text = try {
                dir.findFile(PROGRESS)?.openInputStream()?.use { it.readBytes().decodeToString() }
            } catch (e: Exception) {
                null
            }
            text?.lineSequence()?.forEach { line ->
                val parts = line.split('\t')
                when (parts.firstOrNull()) {
                    "u" -> {
                        val on = GarasuNpu.Accelerator.entries.firstOrNull { it.tag == parts.getOrNull(2) }
                        val bits = parts.getOrNull(3)?.toIntOrNull()
                        if (parts.size >= 4 && on != null && bits != null) progress.upscaled[parts[1]] = How(on, bits)
                    }
                    "k" -> Kept.of(parts.getOrNull(2))?.let { if (parts.size >= 3) progress.kept[parts[1]] = it }
                }
            }
        }
    }

    @Synchronized
    private fun saveProgress(progress: Progress, dir: UniFile) {
        val text = buildString {
            progress.upscaled.forEach { (name, how) -> append("u\t$name\t${how.on.tag}\t${how.bits}\n") }
            progress.kept.forEach { (name, reason) -> append("k\t$name\t${reason.tag}\n") }
        }
        try {
            // (made again rather than overwritten: not every storage provider shortens a file it writes over)
            dir.findFile(PROGRESS)?.delete()
            dir.createFile(PROGRESS)?.openOutputStream()?.use { it.write(text.toByteArray()) }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Garasu: couldn't note a download's upscaling" }
        }
    }

    /** Where pages would be upscaled now (the NPU, or the GPU as the fallback), or null if nowhere. */
    fun currentAccelerator(context: Context): GarasuNpu.Accelerator? = engine(context)?.second

    /**
     * Notes beside an upscaled page [file] how it was upscaled: "<file>.npu" or "<file>.gpu", holding the bits
     * (empty in builds before they were noted).
     */
    fun noteUpscale(file: File, how: How) {
        GarasuNpu.Accelerator.entries.forEach { File("${file.path}.${it.tag}").delete() }
        File("${file.path}.${how.on.tag}").writeText(how.bits.toString())
    }

    /** With how many bits the upscaled page [file] was upscaled, if that was noted. */
    fun bitsOf(file: File): Int? = GarasuNpu.Accelerator.entries.firstNotNullOfOrNull { accelerator ->
        File("${file.path}.${accelerator.tag}").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
    }

    /** Where the upscaled page [file] was upscaled, if it was noted. */
    fun acceleratorOf(file: File): GarasuNpu.Accelerator? =
        GarasuNpu.Accelerator.entries.firstOrNull { File("${file.path}.${it.tag}").exists() }

    fun isEnabled(): Boolean = readerPreferences.garasuUpscaleDownloads.get()

    /**
     * The NPU model pages are upscaled with: Real-ESRGAN in 420 px tiles in 8 bits (fine-tuned for them, and
     * smoothed), three times as fast as with 16-bit values, or the next best this build has. Tiles of soft shading
     * can go through the 16-bit model instead ([mixedModel]).
     */
    private val pageModels = listOf(
        GarasuNpu.Model.RealEsrgan420Int8,
        GarasuNpu.Model.RealEsrgan420,
        GarasuNpu.Model.RealEsrgan,
    )

    @Volatile
    private var pageModel: GarasuNpu.Model? = null

    fun pageModel(context: Context): GarasuNpu.Model? =
        pageModel ?: pageModels.firstOrNull { GarasuNpu.hasModel(context, it) }?.also { pageModel = it }

    /** The GPU fallback's models: LiteRT's GPU takes floats, and 420 px tiles were faster on the NPU. */
    private val gpuModels = listOf(GarasuNpu.Model.RealEsrgan420, GarasuNpu.Model.RealEsrgan)

    @Volatile
    private var gpuModel: GarasuNpu.Model? = null

    private fun gpuModel(context: Context): GarasuNpu.Model? =
        gpuModel ?: gpuModels.firstOrNull { GarasuNpu.hasModel(context, it) }?.also { gpuModel = it }

    fun gpuFallback(): Boolean = readerPreferences.garasuUpscaleGpuFallback.get()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether the NPU can upscale pages here (one LiteRT supports, the model, and it hasn't failed). */
    private fun npuUsable(context: Context): Boolean =
        GarasuNpu.isSupportedDevice() && GarasuUpscaler.hasLibrary(context) && pageModel(context) != null &&
            !prefs(context).getBoolean(PREF_NPU_FAILED, false)

    /** Whether this build can upscale on the GPU here (whether or not the fallback is on). */
    fun canUseGpu(context: Context): Boolean =
        GarasuUpscaler.hasLibrary(context) && GarasuNpu.hasGpu(context) && gpuModel(context) != null

    /** The model and accelerator pages are upscaled with now: the NPU, or the GPU as the fallback. */
    private fun engine(context: Context): Pair<GarasuNpu.Model, GarasuNpu.Accelerator>? = when {
        npuUsable(context) -> pageModel(context)?.let { it to GarasuNpu.Accelerator.Npu }
        gpuFallback() && canUseGpu(context) -> gpuModel(context)?.let { it to GarasuNpu.Accelerator.Gpu }
        else -> null
    }

    /**
     * The engine pages are upscaled with now, as a name ("<model>-<npu or gpu>", and "-mixed" with 16-bit tiles of
     * soft shading); null if there's none.
     */
    fun engineName(context: Context): String? = engine(context)?.let { (model, accelerator) ->
        val mixed = accelerator == GarasuNpu.Accelerator.Npu && model.bits == 8 && mixedModel(context) != null
        "${model.key}-${accelerator.tag}" + if (mixed) "-mixed" else ""
    }

    /**
     * The faster engine for a page the reader needs at once, which is then upscaled again with [engine]: the
     * 8-bit model, where pages use one in more bits on the NPU (none now, as pages use the 8-bit one).
     */
    private fun quickEngine(context: Context): Pair<GarasuNpu.Model, GarasuNpu.Accelerator>? {
        val (model, accelerator) = engine(context) ?: return null
        if (accelerator != GarasuNpu.Accelerator.Npu || model.bits == 8) return null
        val quick = GarasuNpu.Model.RealEsrgan420Int8
        return if (GarasuNpu.hasModel(context, quick)) quick to accelerator else null
    }

    /** [quickEngine]'s name, as [engineName]; null if there's none. */
    fun quickEngineName(context: Context): String? =
        quickEngine(context)?.let { (model, accelerator) -> "${model.key}-${accelerator.tag}" }

    /**
     * What pages upscaled now come out of, as a name: the engine ([engineName], or [quickEngineName] for [quick]),
     * the versions of the models it uses (a new build can train them again), how faint shading is evened out
     * (GarasuGradients) and the JPEG quality ([quality]); null if there's no engine. Pages upscaled while reading are
     * kept under it, so a page an older model made, or one saved at another quality, is made again.
     */
    fun outputName(context: Context, quick: Boolean = false): String? {
        val name = (if (quick) quickEngineName(context) else engineName(context)) ?: return null
        val (model, _) = (if (quick) quickEngine(context) else engine(context)) ?: return null
        val precise = mixedModel(context).takeIf { !quick && name.endsWith("-mixed") }
        val versions = listOfNotNull(model, precise).map { GarasuNpu.version(context, it) ?: "none" }
        return "$name-${versions.joinToString("-")}-e${GarasuGradients.VERSION}-q${quality()}"
    }

    /** Whether this device and build can upscale pages at all (on the NPU, or the GPU with the fallback on). */
    fun isAvailable(context: Context): Boolean = engine(context) != null

    /** Anime4K's variant, for the Upscale test's comparison on the GPU. */
    fun variant(): GarasuAnime4K.Variant = if (readerPreferences.garasuUpscaleDenoise.get()) {
        GarasuAnime4K.Variant.Denoise
    } else {
        GarasuAnime4K.Variant.Upscale
    }

    fun isBroken(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_BROKEN, false)

    /** Turned on again: tries this device again (the NPU too). */
    fun clearBroken(context: Context) {
        prefs(context).edit().putBoolean(PREF_BROKEN, false).putBoolean(PREF_NPU_FAILED, false).apply()
        synchronized(checked) { checked.fill(0) }
    }

    /** Whether pages can be upscaled now (switched on, and it works on this device). */
    fun canUpscale(context: Context): Boolean = isEnabled() && !isBroken(context) && isAvailable(context)

    private fun markBroken(context: Context) {
        prefs(context).edit().putBoolean(PREF_BROKEN, true).apply()
    }

    /**
     * Runs [block] with the upscaler to itself, every lane (between pages being upscaled for the reader or
     * downloads).
     */
    suspend fun <T> exclusive(block: suspend () -> T): T {
        acquire(Priority.Now, Lane.entries.toSet(), whole = true)
        try {
            return block()
        } finally {
            synchronized(lanesLock) {
                holders.clear()
                dispatch()
            }
        }
    }

    /** Tiles per native call in [lane]: fewer on the GPU, so it steps aside for the reader's scrolling sooner. */
    private fun batchOf(lane: Lane) = if (lane == Lane.Gpu) 2 else GarasuNpu.BATCH

    /** A lane beside [Lane.Main] couldn't do a page: the page goes to another lane. */
    private class LaneFailed : Exception()

    /**
     * Writes the upscaled JPEG of the image in [bytes] to [open]'s stream. [yieldToReader] says whether to pause
     * between groups of tiles while the reader scrolls (work nobody is waiting for); [onUpscaled] hears where it
     * was upscaled, when it was. [quick]: with [quickEngine] where there's one (a page the reader needs at once).
     * [rank]: among pages of the same [priority], lower goes first (a download's place in the queue).
     */
    suspend fun upscaleToJpeg(
        context: Context,
        bytes: ByteArray,
        priority: Priority,
        yieldToReader: () -> Boolean = { priority != Priority.Reader },
        beforeBand: suspend () -> Unit = {},
        onUpscaled: (How) -> Unit = {},
        quick: Boolean = false,
        onKept: (Kept) -> Unit = {},
        rank: () -> Long = { 0L },
        open: () -> OutputStream,
    ): Result {
        val kept = { reason: Kept ->
            onKept(reason)
            Result.Kept
        }
        if (!canUpscale(context)) return kept(Kept.Off)
        if (ImageUtil.isAnimatedAndSupported(Buffer().write(bytes))) return kept(Kept.Animated)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return kept(Kept.Unreadable)
        if (bounds.outWidth < 16 || bounds.outHeight < 16) return kept(Kept.Size)
        if (bounds.outWidth * 2L > MAX_SIDE || bounds.outHeight * 2L > MAX_SIDE) return kept(Kept.Size)

        // (the reader's pages are never slowed for heat)
        val paced = priority >= Priority.Download
        if (paced) waitForHeat(context)

        // (a lane beside the NPU that fails gives the page back, to go to another lane)
        while (true) {
            var lane = acquire(priority, lanesFor(context, priority), rank)
            // (a rest by the time it's this page's turn: the lane goes back meanwhile, for the reader's pages)
            while (paced && mustRest(context)) {
                release(lane)
                waitForHeat(context)
                lane = acquire(priority, lanesFor(context, priority), rank)
            }
            var held = true
            // How long this page has had a lane: the rest after it goes by that, not by its wait in the queue
            var worked = 0L
            var since = SystemClock.elapsedRealtime()
            // (before the lane goes to the next page, so that one sees the rest)
            val finish = {
                if (paced) restAfter(context, worked + SystemClock.elapsedRealtime() - since)
                release(lane)
            }
            noteSideLane(context, lane, true)
            try {
                return upscaleLocked(
                    context = context,
                    lane = lane,
                    timed = priority == Priority.Download,
                    bytes = bytes,
                    yieldToReader = yieldToReader,
                    beforeBand = beforeBand,
                    onUpscaled = onUpscaled,
                    quick = quick,
                    open = open,
                    kept = kept,
                    // Between tiles: a job above this one is waiting for its lane, so it goes first (true: the lane
                    // was given up and taken back, and this job's model has to be made the current one again). The
                    // page goes on in the same lane, before other pages of its kind.
                    giveWay = {
                        if (shouldGiveWay(lane, priority)) {
                            held = false
                            worked += SystemClock.elapsedRealtime() - since
                            release(lane)
                            lane = acquire(priority, setOf(lane), { Long.MIN_VALUE })
                            since = SystemClock.elapsedRealtime()
                            held = true
                            true
                        } else {
                            false
                        }
                    },
                    // The JPEG is written without the lane, which the next page can have meanwhile
                    release = {
                        if (held) {
                            held = false
                            finish()
                        }
                    },
                )
            } catch (e: LaneFailed) {
                failedLanes += lane
                logcat(LogPriority.WARN) { "Garasu: the $lane lane failed; it's off for now" }
            } catch (e: OutOfMemoryError) {
                logcat(LogPriority.WARN) { "Garasu: not enough memory to upscale a page" }
                return kept(Kept.Memory)
            } finally {
                noteSideLane(context, lane, false)
                if (held) finish()
            }
        }
    }

    /** The model and accelerator a page is upscaled with in [lane] (null: none): the GPU's in [Lane.Gpu]. */
    private fun engineFor(context: Context, lane: Lane): Pair<GarasuNpu.Model, GarasuNpu.Accelerator>? = when (lane) {
        Lane.Gpu -> gpuModel(context)?.let { it to GarasuNpu.Accelerator.Gpu }
        else -> engine(context)
    }

    private suspend fun upscaleLocked(
        context: Context,
        lane: Lane,
        // A download's page: how long it takes, with the app open or outside it, is noted (GarasuBackgroundStats)
        timed: Boolean,
        bytes: ByteArray,
        yieldToReader: () -> Boolean,
        beforeBand: suspend () -> Unit,
        onUpscaled: (How) -> Unit,
        quick: Boolean,
        open: () -> OutputStream,
        giveWay: suspend () -> Boolean,
        release: () -> Unit,
        kept: (Kept) -> Result,
    ): Result {
        val side = lane != Lane.Main
        val (model, usual) = engineFor(context, lane) ?: if (side) throw LaneFailed() else return kept(Kept.Off)
        val native = lane.native
        // A page wanted at once: the quick engine, if it loads (otherwise the usual one)
        val fast = if (quick && !side) {
            quickEngine(context)?.takeIf { (fastModel, on) -> GarasuNpu.prepare(context, fastModel, on) == null }
        } else {
            null
        }
        var accelerator = fast?.second ?: usual
        var used = fast?.first ?: model
        // Mixed: the 16-bit model is loaded first, for the tiles of soft shading, beside the 8-bit one
        val mixed = fast == null && accelerator == GarasuNpu.Accelerator.Npu && model.bits == 8 &&
            mixedModel(context)?.let { precise ->
                val loaded = GarasuNpu.prepare(context, precise, accelerator, native)
                if (loaded != null) logcat(LogPriority.WARN) { "Garasu: no 16-bit tiles in the $lane lane ($loaded)" }
                loaded == null
            } == true
        // (the first time, the model is compiled for the accelerator: a few seconds)
        var error = if (fast != null) null else GarasuNpu.prepare(context, model, accelerator, native)
        if (error != null && side) {
            logcat(LogPriority.ERROR) { "Garasu: the $lane lane can't upscale pages ($error)" }
            throw LaneFailed()
        }
        if (error != null && accelerator == GarasuNpu.Accelerator.Npu && gpuFallback() && canUseGpu(context)) {
            logcat(LogPriority.ERROR) { "Garasu: the NPU can't upscale pages ($error); using the GPU" }
            prefs(context).edit().putBoolean(PREF_NPU_FAILED, true).apply()
            accelerator = GarasuNpu.Accelerator.Gpu
            val gpu = gpuModel(context)
            error = gpu?.let { GarasuNpu.prepare(context, it, accelerator) }
            if (gpu != null) used = gpu
        }
        if (error != null) {
            logcat(LogPriority.ERROR) { "Garasu: pages can't be upscaled here ($error); upscaling is off" }
            markBroken(context)
            return Result.Broken
        }
        val started = SystemClock.elapsedRealtime()
        val openAtStart = timed && GarasuBackgroundStats.isAppOpen()
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        // (heavy work on a page nobody waits for gives way to the screen, here and below)
        val page = giving(way = yieldToReader()) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
            ?: return kept(Kept.Unreadable)
        try {
            val upscaled = GarasuNpu.upscale2x(
                source = page,
                lane = native,
                batch = batchOf(lane),
                gentleShare = if (mixed) MIXED_GENTLE else -1f,
                giveWay = yieldToReader,
            ) {
                // Work that was stopped (the reader wants another page at once) gives the lane up between tiles
                currentCoroutineContext().ensureActive()
                // So does work below a page that's waiting; when it has the lane back, its model comes back too
                if (giveWay()) {
                    GarasuNpu.prepare(context, used, accelerator, native)
                        ?.let { error("The model didn't come back: $it") }
                }
                beforeBand()
                // Leave the device to the reader for a moment while it scrolls; the GPU, until it stops (the
                // reader draws with it)
                if (lane == Lane.Gpu) {
                    GarasuChapterUpscaler.scrollingState.first { !it }
                } else if (yieldToReader() && GarasuChapterUpscaler.isScrolling()) {
                    delay(12)
                }
            } ?: if (side) throw LaneFailed() else return kept(Kept.Failed)
            release()
            try {
                val check = synchronized(checked) {
                    (checked[lane.ordinal] < CHECKS).also { if (it) checked[lane.ordinal]++ }
                }
                if (check && GarasuUpscaler.looksBroken(page, upscaled)) {
                    logcat(LogPriority.ERROR) { "Garasu: $accelerator drew a page wrong in the $lane lane" }
                    if (side) throw LaneFailed()
                    markBroken(context)
                    return Result.Broken
                }
                // (the lane is free again: the next page is on the NPU meanwhile)
                GarasuGradients.even(upscaled, waitedFor = !yieldToReader())
                val written = open().buffered().use {
                    giving(way = yieldToReader()) { upscaled.compress(Bitmap.CompressFormat.JPEG, quality(), it) }
                }
                val bits = if (mixed && GarasuNpu.lastPreciseTiles(native) > 0) MIXED_BITS else bitsOf(used)
                if (written) onUpscaled(How(accelerator, bits))
                // (only pages all with the app open, or all outside it)
                if (written && timed && GarasuBackgroundStats.isAppOpen() == openAtStart) {
                    GarasuBackgroundStats.recordPage(SystemClock.elapsedRealtime() - started, openAtStart)
                }
                return if (written) Result.Upscaled else kept(Kept.Failed)
            } finally {
                upscaled.recycle()
            }
        } finally {
            page.recycle()
        }
    }

    /**
     * Downloader: upscales the page saved as "[name].*" in [dir] (and its parts, if a tall page was split) into
     * "[name].jpg", replacing it. The original is set aside until the new file has its name. [rank]: the page's
     * place among the downloads' (lower goes first). [resumed]: the page was there already (the download stopped,
     * and goes on now): it's left as it is if it was upscaled or kept for good before.
     */
    suspend fun upscaleDownloadedPage(
        context: Context,
        chapterId: Long,
        dir: UniFile,
        name: String,
        resumed: Boolean = false,
        rank: () -> Long = { 0L },
    ) {
        if (!canUpscale(context)) return
        val progress = progressOf(chapterId, dir)
        val files = dir.listFiles().orEmpty().filter { file ->
            val fileName = file.name ?: return@filter false
            file.isFile && !fileName.endsWith(".tmp") &&
                (fileName.startsWith("$name.") || fileName.startsWith("${name}__")) &&
                ImageUtil.isImage(fileName)
        }
        for (file in files) {
            val fileName = file.name ?: continue
            if (resumed && doneBefore(progress, dir, file, fileName)) continue
            val base = fileName.substringBeforeLast('.')
            val finalName = "$base.jpg"
            val tempName = "$base.garasu.tmp"
            val asideName = "$base.original.tmp"
            dir.findFile(tempName)?.delete()
            val temp = dir.createFile(tempName) ?: continue
            val bytes = file.openInputStream().use { it.readBytes() }
            var how: How? = null
            var why: Kept? = null
            // (a page the upscaler fails on keeps its original: the download goes on)
            val result = try {
                upscaleToJpeg(
                    context = context,
                    bytes = bytes,
                    priority = Priority.Download,
                    onUpscaled = { how = it },
                    onKept = { why = it },
                    rank = rank,
                ) { temp.openOutputStream() }
            } catch (e: CancellationException) {
                temp.delete()
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Garasu: couldn't upscale a downloaded page" }
                Result.Kept
            }
            if (result != Result.Upscaled) {
                temp.delete()
                if (result == Result.Broken) return
                // Kept for good: noted, so it isn't tried again (the others are, later, in the background)
                why?.takeIf { it.lasting }?.let {
                    progress.kept[fileName] = it
                    saveProgress(progress, dir)
                }
                continue
            }
            dir.findFile(asideName)?.delete()
            if (!file.renameTo(asideName)) {
                temp.delete()
                continue
            }
            if (!temp.renameTo(finalName)) {
                dir.findFile(asideName)?.renameTo(fileName)
                temp.delete()
                continue
            }
            dir.findFile(asideName)?.delete()
            progress.upscaled[finalName] = how ?: How(GarasuNpu.Accelerator.Npu, 16)
            saveProgress(progress, dir)
        }
    }

    /**
     * Whether a page that was there when its download went on ([file], named [fileName]) was done before: noted as
     * upscaled or kept for good, or (the app closed between upscaling it and noting it) already as wide as a page
     * noted as upscaled, which is noted now.
     */
    private fun doneBefore(progress: Progress, dir: UniFile, file: UniFile, fileName: String): Boolean {
        if (progress.upscaled.containsKey(fileName) || progress.kept.containsKey(fileName)) return true
        val (noted, how) = progress.upscaled.entries.firstOrNull() ?: return false
        val upscaledWidth = progress.upscaledWidth
            ?: dir.findFile(noted)?.let(::widthOf)?.also { progress.upscaledWidth = it }
            ?: return false
        val width = widthOf(file) ?: return false
        if (width * 10 < upscaledWidth * 9) return false
        progress.upscaled[fileName] = how
        saveProgress(progress, dir)
        return true
    }

    private fun widthOf(file: UniFile): Int? = try {
        file.openInputStream().use { stream ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(stream, null, bounds)
            bounds.outWidth.takeIf { it > 0 }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Downloader, once every page is in [dir]: writes [GarasuChapterUpscaler.MARKER] listing the pages that were
     * upscaled and those kept for good (by their place in the chapter), so the reader and the background upscaler
     * know. True if that's every page (the chapter is done); otherwise the background does the rest.
     */
    fun finishDownload(chapterId: Long, dir: UniFile): Boolean {
        val progress = progressOf(chapterId, dir)
        downloads.remove(chapterId)
        dir.findFile(PROGRESS)?.delete()
        if (progress.upscaled.isEmpty() && progress.kept.isEmpty()) return false
        val images = dir.listFiles().orEmpty()
            .filter { it.isFile && ImageUtil.isImage(it.name) }
            .mapNotNull { it.name }
            .sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
        val upscaled = images.withIndex().filter { progress.upscaled.containsKey(it.value) }
        val kept = images.withIndex().filter { progress.kept.containsKey(it.value) }
        val marker = GarasuChapterUpscaler.markerText(
            upscaled.map { it.index },
            upscaled.associate { it.index to progress.upscaled.getValue(it.value).on },
            upscaled.associate { it.index to progress.upscaled.getValue(it.value).bits },
            kept.associate { it.index to progress.kept.getValue(it.value).tag },
        )
        dir.findFile(GarasuChapterUpscaler.MARKER)?.delete()
        val file = dir.createFile(GarasuChapterUpscaler.MARKER) ?: return false
        file.openOutputStream().use { it.write(marker.toByteArray()) }
        return upscaled.size + kept.size == images.size
    }
}
// KMK <--
