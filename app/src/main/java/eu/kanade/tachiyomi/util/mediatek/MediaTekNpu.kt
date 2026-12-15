package eu.kanade.tachiyomi.util.mediatek

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import logcat.LogPriority
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.security.MessageDigest

// KMK -->
/**
 * Garasu's MediaTek NPU option for the AI sharpening, from Mihon Upscale
 * (github.com/HaoweiLi97/mihon_img_upscale, Apache-2.0): Google's LiteRT compiles the FP16 model for the
 * device's NPU on first use (kept in a cache afterwards), and the native upscaler runs it.
 *
 * Experimental: the NPU must run the whole model, or the page is left as it is (no switch to the GPU).
 * The class and method names must stay as they are: the native code is bound to them by name.
 */
object MediaTekNpu {

    const val REAL_CUGAN_MODEL = "realcugan-se-x2-conservative"
    private const val CACHE_VERSION = "garasu-1"
    private const val RUNTIME_VERSION = "2.3.0"

    /** Why the NPU couldn't be used, shown in the settings (Compose state, so they update live). */
    var lastError: String? by mutableStateOf(null)
        private set

    private val failedModels = mutableSetOf<String>()

    /** An arm64 MediaTek device on Android 12+ (the NPU runtime's requirement). */
    fun isDeviceSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
        (
            Build.SOC_MANUFACTURER.contains("mediatek", ignoreCase = true) ||
                Build.HARDWARE.startsWith("mt", ignoreCase = true)
            )

    /** Whether this build carries the NPU model. */
    fun hasModel(context: Context, modelName: String = REAL_CUGAN_MODEL): Boolean = try {
        context.assets.list("litert-models")?.contains("$modelName.tflite") == true
    } catch (_: Exception) {
        false
    }

    /**
     * Gets [modelName] ready on the NPU: copies it out of the APK, compiles it for this device the first
     * time (this can take a while) and loads it. A model that failed isn't tried again until [retry].
     */
    @Synchronized
    fun initialize(context: Context, modelName: String): Boolean {
        if (modelName in failedModels) return false
        return try {
            check(isDeviceSupported()) { "This device has no supported MediaTek NPU" }
            val manifest = JSONObject(
                context.assets.open("litert-models/manifest.json").bufferedReader().use { it.readText() },
            )
            check(manifest.has(modelName)) { "This build doesn't include the NPU model" }
            val modelHash = manifest.getString(modelName)
            val identity = listOf(
                CACHE_VERSION,
                RUNTIME_VERSION,
                modelHash,
                Build.FINGERPRINT,
                Build.SUPPORTED_ABIS.first(),
            ).joinToString("|")
            val key = sha256(identity.toByteArray()).take(32)
            val directory = File(context.noBackupFilesDir, "mediatek-npu/$modelName/$key")
            check(directory.isDirectory || directory.mkdirs()) { "Unable to create the model folder" }

            val model = File(directory, "model.tflite")
            if (!model.isFile || sha256(model) != modelHash) {
                val pending = File(directory, "model.tflite.partial")
                try {
                    context.assets.open("litert-models/$modelName.tflite").use { input ->
                        pending.outputStream().use { input.copyTo(it) }
                    }
                    check(sha256(pending) == modelHash) { "NPU model checksum mismatch" }
                    check(!model.exists() || model.delete()) { "Unable to replace the model" }
                    check(pending.renameTo(model)) { "Unable to save the model" }
                } finally {
                    pending.delete()
                }
            }

            // Compile for this NPU (cached after the first time), then load
            var error = configure(context, model, prepareOnly = true)
            check(error.isEmpty()) { error }
            error = configure(context, model, prepareOnly = false)
            check(error.isEmpty()) { error }
            check(nativeIsActive()) { "The NPU didn't take the whole model" }

            // Models compiled for an older firmware or version
            directory.parentFile?.listFiles()?.filter { it.isDirectory && it != directory }
                ?.forEach { it.deleteRecursively() }
            lastError = null
            true
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "MediaTek NPU: couldn't prepare $modelName" }
            lastError = e.message ?: e.javaClass.simpleName
            failedModels += modelName
            false
        }
    }

    /** The NPU ran, but its pages came out wrong: stop using it until [retry]. */
    @Synchronized
    fun reportBroken(reason: String) {
        lastError = reason
        failedModels += REAL_CUGAN_MODEL
    }

    /** Lets a model that failed be tried again. */
    @Synchronized
    fun retry() {
        failedModels.clear()
        lastError = null
    }

    private fun configure(context: Context, model: File, prepareOnly: Boolean): String {
        val cache = File(model.parentFile, "compiler-cache")
        check(cache.isDirectory || cache.mkdirs()) { "Unable to create the compiler cache" }
        return nativeInitialize(
            model.absolutePath,
            cache.absolutePath,
            context.applicationInfo.nativeLibraryDir,
            2,
            18,
            false,
            prepareOnly,
        )
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("LongParameterList")
    private external fun nativeInitialize(
        model: String,
        cache: String,
        libraries: String,
        scale: Int,
        padding: Int,
        cpuTest: Boolean,
        prepareOnly: Boolean,
    ): String

    private external fun nativeIsActive(): Boolean
}
// KMK <--
