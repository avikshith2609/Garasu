// Garasu: runs an upscaling model on the NPU with Google's LiteRT (MediaTek's NPU through NeuroPilot), a tile
// at a time. LiteRT is loaded at run time from the app's native libraries (Maven: litert and
// litert-npu-runtime-mediatek); the model is compiled for this NPU the first time and cached. Only the NPU is
// used: a model the NPU can't take whole isn't run at all (no CPU or GPU behind it), and the reason is kept.
// Adapted from the earlier NPU backend, itself from Mihon Upscale (github.com/HaoweiLi97/mihon_img_upscale,
// Apache-2.0).

#include <android/bitmap.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <litert/c/litert_compiled_model.h>
#include <litert/c/litert_environment.h>
#include <litert/c/litert_model.h>
#include <litert/c/litert_options.h>
#include <litert/c/litert_tensor_buffer.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "GarasuNpu"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

#define API_FUNCTIONS(X)                                                                                          \
    X(LiteRtCreateEnvironment)                                                                                    \
    X(LiteRtDestroyEnvironment)                                                                                   \
    X(LiteRtCreateOptions)                                                                                        \
    X(LiteRtDestroyOptions)                                                                                       \
    X(LiteRtSetOptionsHardwareAccelerators)                                                                       \
    X(LiteRtCreateModelFromFile)                                                                                  \
    X(LiteRtDestroyModel)                                                                                         \
    X(LiteRtGetModelSignature)                                                                                    \
    X(LiteRtGetNumSignatureInputs)                                                                                \
    X(LiteRtGetNumSignatureOutputs)                                                                               \
    X(LiteRtGetSignatureInputTensorByIndex)                                                                       \
    X(LiteRtGetSignatureOutputTensorByIndex)                                                                      \
    X(LiteRtGetRankedTensorType)                                                                                  \
    X(LiteRtCreateCompiledModel)                                                                                  \
    X(LiteRtDestroyCompiledModel)                                                                                 \
    X(LiteRtCompiledModelIsFullyAccelerated)                                                                      \
    X(LiteRtGetCompiledModelInputBufferRequirements)                                                              \
    X(LiteRtGetCompiledModelOutputBufferRequirements)                                                             \
    X(LiteRtCreateManagedTensorBufferFromRequirements)                                                            \
    X(LiteRtDestroyTensorBuffer)                                                                                  \
    X(LiteRtLockTensorBuffer)                                                                                     \
    X(LiteRtUnlockTensorBuffer)                                                                                   \
    X(LiteRtRunCompiledModel)

struct Runtime {
    void* library = nullptr;
#define DECLARE(name) decltype(&name) name##_ = nullptr;
    API_FUNCTIONS(DECLARE)
#undef DECLARE
    LiteRtEnvironment environment = nullptr;
    LiteRtOptions options = nullptr;
    LiteRtModel model = nullptr;
    LiteRtCompiledModel compiled = nullptr;
    LiteRtTensorBuffer input = nullptr;
    LiteRtTensorBuffer output = nullptr;
    int tile = 0;
    int scale = 2;
    std::string path;
    std::string error;
    std::string libraries;
    std::string cache;

    bool fail(const std::string& message) {
        error = message;
        LOGE("%s", message.c_str());
        return false;
    }

    bool okay(LiteRtStatus status, const char* stage) {
        return status == kLiteRtStatusOk || fail(std::string(stage) + " failed (" + std::to_string(status) + ")");
    }

    void close() {
        if (input) LiteRtDestroyTensorBuffer_(input);
        if (output) LiteRtDestroyTensorBuffer_(output);
        if (compiled) LiteRtDestroyCompiledModel_(compiled);
        if (model) LiteRtDestroyModel_(model);
        if (options) LiteRtDestroyOptions_(options);
        if (environment) LiteRtDestroyEnvironment_(environment);
        input = output = nullptr;
        compiled = nullptr;
        model = nullptr;
        options = nullptr;
        environment = nullptr;
        path.clear();
        tile = 0;
    }

    // A float tile [1, side, side, channels]
    static bool tileOf(const LiteRtRankedTensorType& type, int side, int channels) {
        const auto& layout = type.layout;
        return type.element_type == kLiteRtElementTypeFloat32 && layout.rank == 4 && !layout.has_strides &&
               layout.dimensions[0] == 1 && layout.dimensions[1] == side && layout.dimensions[2] == side &&
               layout.dimensions[3] == channels;
    }

    bool load(const std::string& modelPath, const std::string& cacheDir, const std::string& libraryDir) {
        if (compiled && path == modelPath) return true;
        close();
        error.clear();
        if (!library) {
            library = dlopen("libLiteRt.so", RTLD_NOW | RTLD_LOCAL);
            if (!library) return fail(std::string("LiteRT didn't load: ") + dlerror());
#define LOAD(name)                                                                       \
    name##_ = reinterpret_cast<decltype(name##_)>(dlsym(library, #name));                \
    if (!name##_) return fail("LiteRT is missing " #name);
            API_FUNCTIONS(LOAD)
#undef LOAD
        }

        // The compiler plugin and the dispatch library (MediaTek's) are in the app's native library folder
        libraries = libraryDir;
        cache = cacheDir;
        LiteRtEnvOption environmentOptions[3]{};
        const LiteRtEnvOptionTag tags[] = {
            kLiteRtEnvOptionTagCompilerPluginLibraryDir,
            kLiteRtEnvOptionTagDispatchLibraryDir,
            kLiteRtEnvOptionTagCompilerCacheDir,
        };
        const char* values[] = {libraries.c_str(), libraries.c_str(), cache.c_str()};
        for (int i = 0; i < 3; ++i) {
            environmentOptions[i].tag = tags[i];
            environmentOptions[i].value.type = kLiteRtAnyTypeString;
            environmentOptions[i].value.str_value = values[i];
        }
        if (!okay(LiteRtCreateEnvironment_(3, environmentOptions, &environment), "Setting up LiteRT") ||
            !okay(LiteRtCreateOptions_(&options), "Creating options") ||
            !okay(LiteRtSetOptionsHardwareAccelerators_(options, kLiteRtHwAcceleratorNpu), "Choosing the NPU") ||
            !okay(LiteRtCreateModelFromFile_(environment, modelPath.c_str(), &model), "Reading the model")) {
            return false;
        }

        LiteRtSignature signature = nullptr;
        LiteRtParamIndex inputs = 0;
        LiteRtParamIndex outputs = 0;
        LiteRtTensor inputTensor = nullptr;
        LiteRtTensor outputTensor = nullptr;
        LiteRtRankedTensorType inputType{};
        LiteRtRankedTensorType outputType{};
        if (!okay(LiteRtGetModelSignature_(model, 0, &signature), "Reading the signature") ||
            !okay(LiteRtGetNumSignatureInputs_(signature, &inputs), "Counting inputs") ||
            !okay(LiteRtGetNumSignatureOutputs_(signature, &outputs), "Counting outputs")) {
            return false;
        }
        if (inputs != 1 || outputs != 1) return fail("The model needs one input and one output");
        if (!okay(LiteRtGetSignatureInputTensorByIndex_(signature, 0, &inputTensor), "Finding the input") ||
            !okay(LiteRtGetSignatureOutputTensorByIndex_(signature, 0, &outputTensor), "Finding the output") ||
            !okay(LiteRtGetRankedTensorType_(inputTensor, &inputType), "Reading the input") ||
            !okay(LiteRtGetRankedTensorType_(outputTensor, &outputType), "Reading the output")) {
            return false;
        }
        const int side = static_cast<int>(inputType.layout.dimensions[1]);
        // In: an RGB tile. Out: its 2x upscale as sub-pixels, channel (i * 2 + j) * 3 + c being colour c of output
        // pixel (2y + i, 2x + j); they're spread out here, while turning them into bytes
        if (!tileOf(inputType, side, 3) || !tileOf(outputType, side, 12)) {
            return fail("The model must take a square RGB tile and return its 2x sub-pixels");
        }

        if (!okay(LiteRtCreateCompiledModel_(environment, model, options, &compiled), "Compiling for the NPU")) {
            return false;
        }
        bool whole = false;
        if (!okay(LiteRtCompiledModelIsFullyAccelerated_(compiled, &whole), "Checking the NPU's part")) return false;
        if (!whole) return fail("The NPU can't run the whole model (part of it would fall back to the CPU)");

        LiteRtTensorBufferRequirements inputNeeds = nullptr;
        LiteRtTensorBufferRequirements outputNeeds = nullptr;
        if (!okay(LiteRtGetCompiledModelInputBufferRequirements_(compiled, 0, 0, &inputNeeds), "Input buffer") ||
            !okay(LiteRtGetCompiledModelOutputBufferRequirements_(compiled, 0, 0, &outputNeeds), "Output buffer") ||
            !okay(LiteRtCreateManagedTensorBufferFromRequirements_(environment, &inputType, inputNeeds, &input),
                  "Making the input buffer") ||
            !okay(LiteRtCreateManagedTensorBufferFromRequirements_(environment, &outputType, outputNeeds, &output),
                  "Making the output buffer")) {
            return false;
        }
        tile = side;
        path = modelPath;
        LOGI("Ready on the NPU: %s (%d px tiles)", modelPath.c_str(), tile);
        return true;
    }
};

std::mutex gLock;
Runtime gRuntime;

// Where the time goes, since the last nativeTimings: tiles, then nanoseconds filling the input, running the model
// (with handing the buffers over) and reading the output
int64_t gTiles = 0;
int64_t gFillNs = 0;
int64_t gRunNs = 0;
int64_t gReadNs = 0;

inline int64_t now() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(
               std::chrono::steady_clock::now().time_since_epoch()).count();
}

inline int reflect(int v, int size) {
    if (size == 1) return 0;
    const int period = 2 * (size - 1);
    v = std::abs(v) % period;
    return v < size ? v : period - v;
}

}  // namespace

// Gets [model] ready on the NPU (compiling it the first time); "" when ready, otherwise why it can't run.
extern "C" JNIEXPORT jstring JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeLoad(
    JNIEnv* env, jobject, jstring model, jstring cache, jstring libraries) {
    std::lock_guard<std::mutex> lock(gLock);
    const char* m = env->GetStringUTFChars(model, nullptr);
    const char* c = env->GetStringUTFChars(cache, nullptr);
    const char* l = env->GetStringUTFChars(libraries, nullptr);
    const bool ok = gRuntime.load(m, c, l);
    env->ReleaseStringUTFChars(model, m);
    env->ReleaseStringUTFChars(cache, c);
    env->ReleaseStringUTFChars(libraries, l);
    if (!ok) gRuntime.close();
    return env->NewStringUTF(ok ? "" : gRuntime.error.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeTileSize(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(gLock);
    return gRuntime.compiled ? gRuntime.tile : 0;
}

// Upscales tiles firstTile to firstTile + count - 1 of src (ARGB_8888) into dst (twice its size). Each tile
// covers tile - 2 * padding pixels of the page, and reads padding more on each side (mirrored past the edges).
// 0 on success.
extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeUpscaleTiles(
    JNIEnv* env, jobject, jobject src, jobject dst, jint firstTile, jint count, jint padding) {
    std::lock_guard<std::mutex> lock(gLock);
    Runtime& rt = gRuntime;
    if (!rt.compiled) return -1;

    AndroidBitmapInfo srcInfo;
    AndroidBitmapInfo dstInfo;
    if (AndroidBitmap_getInfo(env, src, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dst, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return -2;
    }
    const int w = static_cast<int>(srcInfo.width);
    const int h = static_cast<int>(srcInfo.height);
    const int tile = rt.tile;
    const int core = tile - 2 * padding;
    if (srcInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || dstInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        static_cast<int>(dstInfo.width) != w * 2 || static_cast<int>(dstInfo.height) != h * 2 || core <= 0) {
        return -3;
    }

    void* srcPixels = nullptr;
    void* dstPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, src, &srcPixels) != ANDROID_BITMAP_RESULT_SUCCESS) return -4;
    if (AndroidBitmap_lockPixels(env, dst, &dstPixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, src);
        return -4;
    }

    const int columns = (w + core - 1) / core;
    const int rows = (h + core - 1) / core;
    const int last = std::min(columns * rows, static_cast<int>(firstTile + count));
    std::vector<int> sourceColumns(tile);
    int result = 0;
    for (int t = std::max(0, static_cast<int>(firstTile)); t < last && result == 0; t++) {
        const int tx = (t % columns) * core;
        const int ty = (t / columns) * core;
        const int64_t started = now();

        void* memory = nullptr;
        if (!rt.okay(rt.LiteRtLockTensorBuffer_(rt.input, &memory, kLiteRtTensorBufferLockModeWrite), "Input")) {
            result = -5;
            break;
        }
        for (int x = 0; x < tile; x++) sourceColumns[x] = reflect(tx - padding + x, w) * 4;
        auto* in = static_cast<float*>(memory);
        constexpr float kToUnit = 1.f / 255.f;
        for (int y = 0; y < tile; y++) {
            const int sy = reflect(ty - padding + y, h);
            const auto* row = static_cast<const uint8_t*>(srcPixels) + static_cast<size_t>(sy) * srcInfo.stride;
            float* o = in + static_cast<size_t>(y) * tile * 3;
            for (int x = 0; x < tile; x++, o += 3) {
                const uint8_t* px = row + sourceColumns[x];
                o[0] = px[0] * kToUnit;
                o[1] = px[1] * kToUnit;
                o[2] = px[2] * kToUnit;
            }
        }
        const int64_t filled = now();
        if (!rt.okay(rt.LiteRtUnlockTensorBuffer_(rt.input), "Input") ||
            !rt.okay(rt.LiteRtRunCompiledModel_(rt.compiled, 0, 1, &rt.input, 1, &rt.output), "Running on the NPU") ||
            !rt.okay(rt.LiteRtLockTensorBuffer_(rt.output, &memory, kLiteRtTensorBufferLockModeRead), "Output")) {
            result = -6;
            break;
        }
        const int64_t ran = now();
        // Output pixel (2y + i, 2x + j) is at sub-pixel tile (y, x), channels (i * 2 + j) * 3 to + 2
        const auto* out = static_cast<const float*>(memory);
        const int cw = std::min(core, w - tx) * 2;
        const int ch = std::min(core, h - ty) * 2;
        for (int y = 0; y < ch; y++) {
            auto* row = static_cast<uint8_t*>(dstPixels) + static_cast<size_t>(ty * 2 + y) * dstInfo.stride;
            const float* line = out + static_cast<size_t>(padding + (y >> 1)) * tile * 12 + (y & 1) * 6;
            uint8_t* px = row + tx * 2 * 4;
            for (int x = 0; x < cw; x++, px += 4) {
                const float* o = line + static_cast<size_t>(padding + (x >> 1)) * 12 + (x & 1) * 3;
                for (int c = 0; c < 3; c++) {
                    const float v = o[c] * 255.f + 0.5f;
                    // (written so NaN gives 0)
                    px[c] = v > 0.f ? (v < 255.f ? static_cast<uint8_t>(v) : 255) : 0;
                }
                px[3] = 255;
            }
        }
        rt.LiteRtUnlockTensorBuffer_(rt.output);
        gTiles++;
        gFillNs += filled - started;
        gRunNs += ran - filled;
        gReadNs += now() - ran;
    }

    AndroidBitmap_unlockPixels(env, dst);
    AndroidBitmap_unlockPixels(env, src);
    return result;
}

// Where the time went since the last call: [tiles, ns filling inputs, ns running, ns reading outputs]; resets.
extern "C" JNIEXPORT jlongArray JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeTimings(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(gLock);
    const jlong values[] = {gTiles, gFillNs, gRunNs, gReadNs};
    gTiles = gFillNs = gRunNs = gReadNs = 0;
    jlongArray array = env->NewLongArray(4);
    if (array) env->SetLongArrayRegion(array, 0, 4, values);
    return array;
}

// How many tiles a w x h page takes.
extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeTileCount(JNIEnv*, jobject, jint w, jint h, jint padding) {
    std::lock_guard<std::mutex> lock(gLock);
    const int core = gRuntime.tile - 2 * padding;
    if (!gRuntime.compiled || core <= 0) return 0;
    return ((w + core - 1) / core) * ((h + core - 1) / core);
}
