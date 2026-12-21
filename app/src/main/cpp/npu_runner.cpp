// Garasu: runs an upscaling model on the NPU with Google's LiteRT (MediaTek's NPU through NeuroPilot), a tile
// at a time, in up to three lanes at once (each with its own models and thread; see Lane). LiteRT is loaded at
// run time from the app's native libraries (Maven: litert and litert-npu-runtime-mediatek); the model is compiled
// for this NPU the first time and cached. A model the accelerator can't take whole isn't run at all (no CPU
// behind it), and the reason is kept. Adapted from the earlier NPU backend, itself from Mihon Upscale
// (github.com/HaoweiLi97/mihon_img_upscale, Apache-2.0).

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
#include <cstddef>
#include <cstdint>
#include <chrono>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <condition_variable>
#include <functional>
#include <thread>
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
    X(LiteRtGetQuantizationTypeId)                                                                                \
    X(LiteRtGetPerTensorQuantization)                                                                             \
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

// How values cross one end of the model: floats from 0 to 1, or bytes (uint8 or int8) with a scale and zero point.
// Both ends are turned into lookup tables over the 256 byte values of a pixel channel.
struct Port {
    LiteRtElementType type = kLiteRtElementTypeFloat32;
    float scale = 1.f;
    int64_t zeroPoint = 0;

    bool quantized() const { return type != kLiteRtElementTypeFloat32; }
};

struct Slot {
    LiteRtTensorBuffer input = nullptr;
    LiteRtTensorBuffer output = nullptr;
};

// One LiteRT environment for every model loaded (its compiler cache holds them all), and the folders it was given
// (kept for as long as it lives)
LiteRtEnvironment gEnvironment = nullptr;
std::string gEnvironmentLibraries;
std::string gEnvironmentCache;

struct Runtime {
    void* library = nullptr;
#define DECLARE(name) decltype(&name) name##_ = nullptr;
    API_FUNCTIONS(DECLARE)
#undef DECLARE
    LiteRtEnvironment environment = nullptr;
    LiteRtOptions options = nullptr;
    LiteRtModel model = nullptr;
    LiteRtCompiledModel compiled = nullptr;
    // Two sets of buffers: the NPU runs one tile while the next is filled in and the last read out
    Slot slots[2];
    Port in;
    Port out;
    float inFloat[256]{};    // byte -> input float
    uint8_t inByte[256]{};   // byte -> input byte (quantized)
    uint8_t outByte[256]{};  // output byte (quantized, as stored) -> pixel byte
    int tile = 0;
    bool gpu = false;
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
        for (auto& slot : slots) {
            if (slot.input) LiteRtDestroyTensorBuffer_(slot.input);
            if (slot.output) LiteRtDestroyTensorBuffer_(slot.output);
            slot = Slot{};
        }
        if (compiled) LiteRtDestroyCompiledModel_(compiled);
        if (model) LiteRtDestroyModel_(model);
        if (options) LiteRtDestroyOptions_(options);
        // (the environment is shared, and stays)
        compiled = nullptr;
        model = nullptr;
        options = nullptr;
        environment = nullptr;
        path.clear();
        tile = 0;
    }

    // A tile [1, side, side, channels] of floats or bytes; [port] gets its type and quantization
    bool tileOf(LiteRtTensor tensor, const LiteRtRankedTensorType& type, int side, int channels, Port& port) {
        const auto& layout = type.layout;
        if (layout.rank != 4 || layout.has_strides || layout.dimensions[0] != 1 || layout.dimensions[1] != side ||
            layout.dimensions[2] != side || layout.dimensions[3] != channels) {
            return false;
        }
        port = Port{};
        port.type = type.element_type;
        if (port.type == kLiteRtElementTypeFloat32) return true;
        if (port.type != kLiteRtElementTypeUInt8 && port.type != kLiteRtElementTypeInt8) return false;
        LiteRtQuantizationTypeId kind = kLiteRtQuantizationNone;
        LiteRtQuantizationPerTensor q{};
        if (LiteRtGetQuantizationTypeId_(tensor, &kind) != kLiteRtStatusOk || kind != kLiteRtQuantizationPerTensor ||
            LiteRtGetPerTensorQuantization_(tensor, &q) != kLiteRtStatusOk || !(q.scale > 0.f)) {
            return false;
        }
        port.scale = q.scale;
        port.zeroPoint = q.zero_point;
        return true;
    }

    void makeTables() {
        const int low = in.type == kLiteRtElementTypeInt8 ? -128 : 0;
        for (int b = 0; b < 256; b++) {
            inFloat[b] = b / 255.f;
            if (in.quantized()) {
                const long q = std::lround(b / 255.0 / in.scale + static_cast<double>(in.zeroPoint));
                inByte[b] = static_cast<uint8_t>(std::clamp(q, static_cast<long>(low), static_cast<long>(low + 255)));
            }
            if (out.quantized()) {
                // The stored byte, read as the output's type
                const int q = out.type == kLiteRtElementTypeInt8 ? static_cast<int8_t>(b) : b;
                const double v = (q - static_cast<double>(out.zeroPoint)) * out.scale * 255.0 + 0.5;
                outByte[b] = v > 0 ? (v < 255 ? static_cast<uint8_t>(v) : 255) : 0;
            }
        }
    }

    // [useGpu]: LiteRT's GPU accelerator (OpenCL, or OpenGL), otherwise the NPU
    bool load(const std::string& modelPath, const std::string& cacheDir, const std::string& libraryDir, bool useGpu) {
        if (compiled && path == modelPath && gpu == useGpu) return true;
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

        // The compiler plugin and the dispatch library (MediaTek's) are in the app's native library folder. The
        // environment is made once, for every model (the cache folder is the same for all of them).
        libraries = libraryDir;
        cache = cacheDir;
        if (!gEnvironment) {
            gEnvironmentLibraries = libraryDir;
            gEnvironmentCache = cacheDir;
            LiteRtEnvOption environmentOptions[3]{};
            const LiteRtEnvOptionTag tags[] = {
                kLiteRtEnvOptionTagCompilerPluginLibraryDir,
                kLiteRtEnvOptionTagDispatchLibraryDir,
                kLiteRtEnvOptionTagCompilerCacheDir,
            };
            const char* values[] = {
                gEnvironmentLibraries.c_str(),
                gEnvironmentLibraries.c_str(),
                gEnvironmentCache.c_str(),
            };
            for (int i = 0; i < 3; ++i) {
                environmentOptions[i].tag = tags[i];
                environmentOptions[i].value.type = kLiteRtAnyTypeString;
                environmentOptions[i].value.str_value = values[i];
            }
            if (!okay(LiteRtCreateEnvironment_(3, environmentOptions, &gEnvironment), "Setting up LiteRT")) {
                gEnvironment = nullptr;
                return false;
            }
        }
        environment = gEnvironment;
        if (!okay(LiteRtCreateOptions_(&options), "Creating options") ||
            !okay(LiteRtSetOptionsHardwareAccelerators_(options, useGpu ? kLiteRtHwAcceleratorGpu
                                                                        : kLiteRtHwAcceleratorNpu),
                  useGpu ? "Choosing the GPU" : "Choosing the NPU") ||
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
        if (!tileOf(inputTensor, inputType, side, 3, in) || !tileOf(outputTensor, outputType, side, 12, out)) {
            return fail("The model must take a square RGB tile and return its 2x sub-pixels");
        }
        makeTables();

        if (!okay(LiteRtCreateCompiledModel_(environment, model, options, &compiled),
                  useGpu ? "Setting up on the GPU" : "Compiling for the NPU")) {
            return false;
        }
        bool whole = false;
        if (!okay(LiteRtCompiledModelIsFullyAccelerated_(compiled, &whole), "Checking the NPU's part")) return false;
        if (!whole) {
            return fail(std::string(useGpu ? "The GPU" : "The NPU") +
                        " can't run the whole model (part of it would fall back to the CPU)");
        }

        LiteRtTensorBufferRequirements inputNeeds = nullptr;
        LiteRtTensorBufferRequirements outputNeeds = nullptr;
        if (!okay(LiteRtGetCompiledModelInputBufferRequirements_(compiled, 0, 0, &inputNeeds), "Input buffer") ||
            !okay(LiteRtGetCompiledModelOutputBufferRequirements_(compiled, 0, 0, &outputNeeds), "Output buffer")) {
            return false;
        }
        for (auto& slot : slots) {
            if (!okay(LiteRtCreateManagedTensorBufferFromRequirements_(environment, &inputType, inputNeeds,
                                                                      &slot.input), "Making an input buffer") ||
                !okay(LiteRtCreateManagedTensorBufferFromRequirements_(environment, &outputType, outputNeeds,
                                                                      &slot.output), "Making an output buffer")) {
                return false;
            }
        }
        tile = side;
        gpu = useGpu;
        path = modelPath;
        LOGI("Ready on the %s: %s (%d px tiles, %s)", useGpu ? "GPU" : "NPU", modelPath.c_str(), tile,
             in.quantized() ? "8-bit" : "float");
        return true;
    }
};

// One long-lived thread makes every call that sets up, runs or closes a model, so the accelerator always sees the
// same thread (a GPU driver may tie its context to one). The JNI thread fills and reads buffers meanwhile.
class Worker {
public:
    // Starts [job] on the worker; finish() waits for it
    void start(std::function<void()> job) {
        std::unique_lock<std::mutex> lock(mutex_);
        if (!thread_.joinable()) thread_ = std::thread([this] { loop(); });
        job_ = std::move(job);
        done_ = false;
        changed_.notify_all();
    }

    void finish() {
        std::unique_lock<std::mutex> lock(mutex_);
        changed_.wait(lock, [this] { return done_; });
    }

    void run(std::function<void()> job) {
        start(std::move(job));
        finish();
    }

private:
    void loop() {
        std::unique_lock<std::mutex> lock(mutex_);
        for (;;) {
            changed_.wait(lock, [this] { return static_cast<bool>(job_); });
            auto job = std::move(job_);
            job_ = nullptr;
            lock.unlock();
            job();
            lock.lock();
            done_ = true;
            changed_.notify_all();
        }
    }

    std::thread thread_;
    std::mutex mutex_;
    std::condition_variable changed_;
    std::function<void()> job_;
    bool done_ = true;
};

// A place pages are upscaled, beside the others: lane 0 the NPU (every page starts there), lane 1 the NPU again
// (two pages at once, where that's faster), lane 2 the GPU. Each has its own models, its own thread and lock, and
// its own timings, so a page in one doesn't wait for a page in another.
struct Lane {
    std::mutex lock;
    // The two models used last stay loaded (the 16-bit one for pages, and the 8-bit one for a page wanted at once),
    // so going back and forth between them is instant; [current] is the one the calls below use
    Runtime runtimes[2];
    int current = 0;
    // Never destroyed: its thread waits for work for as long as the process lives
    Worker* worker = new Worker();
    // Where the time goes, since the last nativeTimings: tiles, then nanoseconds filling the input, running the
    // model (with handing the buffers over) and reading the output, and tiles of one flat colour (written without
    // the accelerator)
    int64_t tiles = 0;
    int64_t skipped = 0;
    // Of [tiles], those run with the other loaded model (16-bit values, where a tile has soft gradients)
    int64_t precise = 0;
    int64_t fillNs = 0;
    int64_t runNs = 0;
    int64_t readNs = 0;

    Runtime& now() { return runtimes[current]; }
};

constexpr int kLanes = 3;

// Never destroyed, like the workers
Lane* gLanes = new Lane[kLanes];

// Models are set up one at a time, whichever lane they're for (LiteRT's environment and its compiler cache are
// shared)
std::mutex gLoadLock;

// The lane asked for, or null for one that doesn't exist
Lane* laneOf(jint lane) { return lane >= 0 && lane < kLanes ? &gLanes[lane] : nullptr; }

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

// One call's tiles over a page: where each tile sits, and filling and reading a slot's buffers. The NPU's buffers
// may be uncached memory, where touching a byte (or a float) at a time is very slow, so tiles are built and read in
// ordinary memory ([staging]) and moved with one memcpy each way.
struct Tiler {
    Runtime& rt;
    const uint8_t* src;
    size_t srcStride;
    uint8_t* dst;
    size_t dstStride;
    int w;
    int h;
    int padding;
    int core;
    int columns;
    std::vector<int> sourceColumns;
    std::vector<uint8_t> stagingIn;
    std::vector<uint8_t> stagingOut;
    // Smooths away the 8-bit model's grain (see smoothInto)
    bool smooth = false;
    std::vector<uint8_t> planes;
    std::vector<uint16_t> sums;
    std::vector<uint16_t> counts;

    // The smoothing: each value becomes the mean of the values within kSmoothLevels of it in its 5 x 5
    // neighbourhood. Changes of a few levels (the mottled grain the 8-bit model's rounding leaves in gradients and
    // soft shading) go, and every edge and line stays; the neighbours past the part kept come from the tile's
    // overlap, so tiles meet without seams.
    static constexpr int kSmoothRadius = 2;
    static constexpr int kSmoothLevels = 5;

    static uint8_t toByte(float value) {
        const float v = value * 255.f + 0.5f;
        // (written so NaN gives 0)
        return v > 0.f ? (v < 255.f ? static_cast<uint8_t>(v) : 255) : 0;
    }

    // [planes] (three planes of pw x ph, the part kept plus r around it) smoothed into the RGBA rows at [out]
    void smoothInto(int pw, int ph, int r, uint8_t* out, int cw, int ch) {
        sums.resize(cw);
        counts.resize(cw);
        for (int c = 0; c < 3; c++) {
            const uint8_t* plane = planes.data() + static_cast<size_t>(c) * pw * ph;
            for (int y = 0; y < ch; y++) {
                const uint8_t* center = plane + static_cast<size_t>(y + r) * pw + r;
                uint16_t* sum = sums.data();
                uint16_t* count = counts.data();
                std::fill(sum, sum + cw, 0);
                std::fill(count, count + cw, 0);
                for (int dy = -r; dy <= r; dy++) {
                    for (int dx = -r; dx <= r; dx++) {
                        const uint8_t* near = center + static_cast<ptrdiff_t>(dy) * pw + dx;
                        // (one simple loop over the row, so the compiler does it 16 values at a time)
                        for (int x = 0; x < cw; x++) {
                            const int a = center[x];
                            const int b = near[x];
                            const int close = (a - b <= kSmoothLevels) & (b - a <= kSmoothLevels);
                            sum[x] = static_cast<uint16_t>(sum[x] + (close ? b : 0));
                            count[x] = static_cast<uint16_t>(count[x] + close);
                        }
                    }
                }
                uint8_t* px = out + static_cast<size_t>(y) * dstStride + c;
                for (int x = 0; x < cw; x++, px += 4) {
                    px[0] = static_cast<uint8_t>(static_cast<float>(sum[x]) / static_cast<float>(count[x]) + 0.5f);
                }
            }
        }
        for (int y = 0; y < ch; y++) {
            uint8_t* px = out + static_cast<size_t>(y) * dstStride + 3;
            for (int x = 0; x < cw; x++, px += 4) px[0] = 255;
        }
    }

    size_t valueSize(const Port& port) const { return port.quantized() ? 1 : 4; }

    bool fill(Slot& slot, int t) {
        const int tile = rt.tile;
        const int tx = (t % columns) * core;
        const int ty = (t / columns) * core;
        const size_t bytes = static_cast<size_t>(tile) * tile * 3 * valueSize(rt.in);
        if (stagingIn.size() < bytes) stagingIn.resize(bytes);
        void* memory = stagingIn.data();
        for (int x = 0; x < tile; x++) sourceColumns[x] = reflect(tx - padding + x, w) * 4;
        for (int y = 0; y < tile; y++) {
            const uint8_t* row = src + static_cast<size_t>(reflect(ty - padding + y, h)) * srcStride;
            const size_t at = static_cast<size_t>(y) * tile * 3;
            if (rt.in.quantized()) {
                uint8_t* o = static_cast<uint8_t*>(memory) + at;
                for (int x = 0; x < tile; x++, o += 3) {
                    const uint8_t* px = row + sourceColumns[x];
                    o[0] = rt.inByte[px[0]];
                    o[1] = rt.inByte[px[1]];
                    o[2] = rt.inByte[px[2]];
                }
            } else {
                float* o = static_cast<float*>(memory) + at;
                for (int x = 0; x < tile; x++, o += 3) {
                    const uint8_t* px = row + sourceColumns[x];
                    o[0] = rt.inFloat[px[0]];
                    o[1] = rt.inFloat[px[1]];
                    o[2] = rt.inFloat[px[2]];
                }
            }
        }
        void* buffer = nullptr;
        if (!rt.okay(rt.LiteRtLockTensorBuffer_(slot.input, &buffer, kLiteRtTensorBufferLockModeWrite), "Input")) {
            return false;
        }
        std::memcpy(buffer, stagingIn.data(), bytes);
        return rt.okay(rt.LiteRtUnlockTensorBuffer_(slot.input), "Input");
    }

    // Whether tile t's input (with its overlap) is one colour, to within kFlatLevels on each channel: the model
    // gives that colour back, so the tile is written straight away and the accelerator skips it. Webtoon pages have
    // a lot of these (the white or black between panels). [colour]: the colour.
    static constexpr int kFlatLevels = 2;

    bool flat(int t, uint8_t colour[3]) {
        const int tile = rt.tile;
        const int tx = (t % columns) * core;
        const int ty = (t / columns) * core;
        for (int x = 0; x < tile; x++) sourceColumns[x] = reflect(tx - padding + x, w) * 4;
        int lo[3] = {255, 255, 255};
        int hi[3] = {0, 0, 0};
        for (int y = 0; y < tile; y++) {
            const uint8_t* row = src + static_cast<size_t>(reflect(ty - padding + y, h)) * srcStride;
            for (int x = 0; x < tile; x++) {
                const uint8_t* px = row + sourceColumns[x];
                for (int c = 0; c < 3; c++) {
                    lo[c] = std::min(lo[c], static_cast<int>(px[c]));
                    hi[c] = std::max(hi[c], static_cast<int>(px[c]));
                }
            }
            // (most tiles that aren't flat stop at their first row)
            for (int c = 0; c < 3; c++) {
                if (hi[c] - lo[c] > kFlatLevels) return false;
            }
        }
        for (int c = 0; c < 3; c++) colour[c] = static_cast<uint8_t>((lo[c] + hi[c] + 1) / 2);
        return true;
    }

    // Whether tile t (with its padding) is worth 16-bit values: at least [minGentle] of its 8 x 8 blocks change by a
    // few levels (soft gradients and shading, not one flat colour and not lines or busy detail), and its smooth
    // blocks span at least kPreciseRange levels of brightness. Measured with both models simulated (on soft-gradient
    // crops of pages, glows, skin and hair shading, line art): 16-bit values help shading that changes across the
    // tile, multi-coloured or not, and glows the most; a calm, nearly flat gradient (a clear sky), line art, text
    // and busy detail look the same in 8 bits.
    static constexpr int kGentleBlock = 8;
    static constexpr int kGentleLow = 2;
    static constexpr int kGentleHigh = 10;
    static constexpr int kPreciseRange = 12;

    bool wantsPrecise(int t, float minGentle) {
        if (minGentle <= 0.f) return true;
        const int tile = rt.tile;
        const int tx = (t % columns) * core;
        const int ty = (t / columns) * core;
        for (int x = 0; x < tile; x++) sourceColumns[x] = reflect(tx - padding + x, w) * 4;
        const int blocks = tile / kGentleBlock;
        const int across = std::min(blocks, kMaxBlocks);
        if (blocks <= 0) return false;
        int gentle = 0;
        // Brightness (the sum of the three channels' means, times 64) of the smooth blocks, darkest and brightest
        int darkest = INT32_MAX;
        int brightest = INT32_MIN;
        for (int by = 0; by < blocks; by++) {
            int lo[kMaxBlocks][3];
            int hi[kMaxBlocks][3];
            int sum[kMaxBlocks];
            for (int bx = 0; bx < across; bx++) {
                for (int c = 0; c < 3; c++) {
                    lo[bx][c] = 255;
                    hi[bx][c] = 0;
                }
                sum[bx] = 0;
            }
            for (int y = 0; y < kGentleBlock; y++) {
                const uint8_t* row =
                    src + static_cast<size_t>(reflect(ty - padding + by * kGentleBlock + y, h)) * srcStride;
                for (int bx = 0; bx < across; bx++) {
                    for (int x = 0; x < kGentleBlock; x++) {
                        const uint8_t* px = row + sourceColumns[bx * kGentleBlock + x];
                        for (int c = 0; c < 3; c++) {
                            lo[bx][c] = std::min(lo[bx][c], static_cast<int>(px[c]));
                            hi[bx][c] = std::max(hi[bx][c], static_cast<int>(px[c]));
                            sum[bx] += px[c];
                        }
                    }
                }
            }
            for (int bx = 0; bx < across; bx++) {
                int spread = 0;
                for (int c = 0; c < 3; c++) spread = std::max(spread, hi[bx][c] - lo[bx][c]);
                if (spread > kGentleHigh) continue;
                if (spread >= kGentleLow) gentle++;
                darkest = std::min(darkest, sum[bx]);
                brightest = std::max(brightest, sum[bx]);
            }
        }
        const float share = static_cast<float>(gentle) / static_cast<float>(blocks * across);
        // (sums of 64 pixels' 3 channels: a range of kPreciseRange levels of the mean brightness)
        const int range = brightest > darkest ? brightest - darkest : 0;
        return share >= minGentle && range >= kPreciseRange * 3 * kGentleBlock * kGentleBlock;
    }

    // (tiles up to 1024 px)
    static constexpr int kMaxBlocks = 128;

    // Tile t's part of the page, in one colour
    void writeFlat(int t, const uint8_t colour[3]) {
        const int tx = (t % columns) * core;
        const int ty = (t / columns) * core;
        const int cw = std::min(core, w - tx) * 2;
        const int ch = std::min(core, h - ty) * 2;
        for (int y = 0; y < ch; y++) {
            uint8_t* px = dst + static_cast<size_t>(ty * 2 + y) * dstStride + tx * 2 * 4;
            for (int x = 0; x < cw; x++, px += 4) {
                px[0] = colour[0];
                px[1] = colour[1];
                px[2] = colour[2];
                px[3] = 255;
            }
        }
    }

    // Output pixel (2y + i, 2x + j) is at sub-pixel tile (y, x), channels (i * 2 + j) * 3 to + 2
    bool read(Slot& slot, int t) {
        const int tile = rt.tile;
        const int tx = (t % columns) * core;
        const int ty = (t / columns) * core;
        const int cw = std::min(core, w - tx) * 2;
        const int ch = std::min(core, h - ty) * 2;
        // The smoothing reads r more pixels around the part kept, from the tile's overlap
        const int r = smooth && padding >= 1 ? kSmoothRadius : 0;
        // Only the rows needed (the tile's middle), in one copy
        const int firstOut = 2 * padding - r;
        const int firstRow = firstOut >> 1;
        const int lastRow = (firstOut + ch + 2 * r - 1) >> 1;
        const size_t rowBytes = static_cast<size_t>(tile) * 12 * valueSize(rt.out);
        const size_t rows = static_cast<size_t>(lastRow - firstRow + 1);
        if (stagingOut.size() < rows * rowBytes) stagingOut.resize(rows * rowBytes);
        void* buffer = nullptr;
        if (!rt.okay(rt.LiteRtLockTensorBuffer_(slot.output, &buffer, kLiteRtTensorBufferLockModeRead), "Output")) {
            return false;
        }
        std::memcpy(stagingOut.data(), static_cast<const uint8_t*>(buffer) + firstRow * rowBytes, rows * rowBytes);
        rt.LiteRtUnlockTensorBuffer_(slot.output);
        const void* memory = stagingOut.data();
        uint8_t* kept = dst + static_cast<size_t>(ty * 2) * dstStride + tx * 2 * 4;
        if (r > 0) {
            // Into planes (the part kept and r around it), then smoothed into the page
            const int pw = cw + 2 * r;
            const int ph = ch + 2 * r;
            const size_t planeSize = static_cast<size_t>(pw) * ph;
            if (planes.size() < planeSize * 3) planes.resize(planeSize * 3);
            for (int y = 0; y < ph; y++) {
                const int oy = firstOut + y;
                const size_t line = static_cast<size_t>((oy >> 1) - firstRow) * tile * 12 + (oy & 1) * 6;
                uint8_t* red = planes.data() + static_cast<size_t>(y) * pw;
                for (int x = 0; x < pw; x++) {
                    const int ox = 2 * padding - r + x;
                    const size_t at = line + static_cast<size_t>(ox >> 1) * 12 + (ox & 1) * 3;
                    for (int c = 0; c < 3; c++) {
                        red[c * planeSize + x] = rt.out.quantized()
                            ? rt.outByte[static_cast<const uint8_t*>(memory)[at + c]]
                            : toByte(static_cast<const float*>(memory)[at + c]);
                    }
                }
            }
            smoothInto(pw, ph, r, kept, cw, ch);
            return true;
        }
        for (int y = 0; y < ch; y++) {
            uint8_t* px = dst + static_cast<size_t>(ty * 2 + y) * dstStride + tx * 2 * 4;
            const size_t line = static_cast<size_t>(y >> 1) * tile * 12 + (y & 1) * 6;
            if (rt.out.quantized()) {
                const uint8_t* values = static_cast<const uint8_t*>(memory) + line;
                for (int x = 0; x < cw; x++, px += 4) {
                    const uint8_t* o = values + static_cast<size_t>(padding + (x >> 1)) * 12 + (x & 1) * 3;
                    px[0] = rt.outByte[o[0]];
                    px[1] = rt.outByte[o[1]];
                    px[2] = rt.outByte[o[2]];
                    px[3] = 255;
                }
            } else {
                const float* values = static_cast<const float*>(memory) + line;
                for (int x = 0; x < cw; x++, px += 4) {
                    const float* o = values + static_cast<size_t>(padding + (x >> 1)) * 12 + (x & 1) * 3;
                    for (int c = 0; c < 3; c++) px[c] = toByte(o[c]);
                    px[3] = 255;
                }
            }
        }
        return true;
    }
};

}  // namespace

// Gets [model] ready in [lane] (compiling it the first time); "" when ready, otherwise why it can't run.
extern "C" JNIEXPORT jstring JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeLoad(
    JNIEnv* env, jobject, jint laneIndex, jstring model, jstring cache, jstring libraries, jboolean useGpu) {
    Lane* lane = laneOf(laneIndex);
    if (!lane) return env->NewStringUTF("No such lane");
    std::lock_guard<std::mutex> lock(lane->lock);
    const char* m = env->GetStringUTFChars(model, nullptr);
    const char* c = env->GetStringUTFChars(cache, nullptr);
    const char* l = env->GetStringUTFChars(libraries, nullptr);
    const std::string modelPath(m);
    const std::string cacheDir(c);
    const std::string libraryDir(l);
    env->ReleaseStringUTFChars(model, m);
    env->ReleaseStringUTFChars(cache, c);
    env->ReleaseStringUTFChars(libraries, l);
    bool ok = false;
    std::string error;
    const bool gpu = useGpu == JNI_TRUE;
    Runtime* runtimes = lane->runtimes;
    int& current = lane->current;
    lane->worker->run([&] {
        // Loaded already: it becomes the current one
        for (int i = 0; i < 2; i++) {
            if (runtimes[i].compiled && runtimes[i].path == modelPath && runtimes[i].gpu == gpu) {
                current = i;
                ok = true;
                return;
            }
        }
        std::lock_guard<std::mutex> loading(gLoadLock);
        // Otherwise in place of the one not in use, keeping the current one loaded
        const int slot = runtimes[current].compiled ? 1 - current : current;
        ok = runtimes[slot].load(modelPath, cacheDir, libraryDir, gpu);
        if (!ok && slot != current) {
            // Maybe no room for two: the current one goes, and this one takes its place
            runtimes[slot].close();
            runtimes[current].close();
            ok = runtimes[current].load(modelPath, cacheDir, libraryDir, gpu);
            if (ok) return;
            error = runtimes[current].error;
            runtimes[current].close();
            return;
        }
        if (ok) {
            current = slot;
        } else {
            error = runtimes[slot].error;
            runtimes[slot].close();
        }
    });
    return env->NewStringUTF(ok ? "" : error.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeTileSize(JNIEnv*, jobject, jint laneIndex) {
    Lane* lane = laneOf(laneIndex);
    if (!lane) return 0;
    std::lock_guard<std::mutex> lock(lane->lock);
    return lane->now().compiled ? lane->now().tile : 0;
}

// Upscales tiles firstTile to firstTile + count - 1 of src (ARGB_8888) into dst (twice its size), in [lane]. Each
// tile covers tile - 2 * padding pixels of the page, and reads padding more on each side (mirrored past the edges).
// While the accelerator runs a tile (on the worker thread), the next one is filled in and the one before read out
// ([smooth]: and smoothed, see Tiler::smoothInto). With [gentleShare] at 0 or more, tiles with at least that share
// of soft shading that changes across them (Tiler::wantsPrecise; 0: every tile that isn't flat) go through the
// lane's other loaded model instead (16-bit values, not smoothed), which must take tiles of the same size. How many
// tiles went through it (0 or more), or an error (less than 0).
extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeUpscaleTiles(
    JNIEnv* env, jobject, jint laneIndex, jobject src, jobject dst, jint firstTile, jint count, jint padding,
    jboolean smooth, jfloat gentleShare) {
    Lane* lane = laneOf(laneIndex);
    if (!lane) return -1;
    std::lock_guard<std::mutex> lock(lane->lock);
    Runtime& rt = lane->now();
    if (!rt.compiled) return -1;
    Runtime& other = lane->runtimes[1 - lane->current];
    const bool mixed = gentleShare >= 0.f;
    if (mixed && (!other.compiled || other.tile != rt.tile)) return -7;

    AndroidBitmapInfo srcInfo;
    AndroidBitmapInfo dstInfo;
    if (AndroidBitmap_getInfo(env, src, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dst, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return -2;
    }
    const int w = static_cast<int>(srcInfo.width);
    const int h = static_cast<int>(srcInfo.height);
    const int core = rt.tile - 2 * padding;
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
    const int first = std::max(0, static_cast<int>(firstTile));
    const int last = std::min(columns * rows, static_cast<int>(firstTile + count));
    Tiler tiler{rt, static_cast<const uint8_t*>(srcPixels), srcInfo.stride, static_cast<uint8_t*>(dstPixels),
                dstInfo.stride, w, h, static_cast<int>(padding), core, columns, std::vector<int>(rt.tile), {}, {}};
    tiler.smooth = smooth == JNI_TRUE;
    Tiler preciseTiler{other, static_cast<const uint8_t*>(srcPixels), srcInfo.stride,
                       static_cast<uint8_t*>(dstPixels), dstInfo.stride, w, h, static_cast<int>(padding), core,
                       columns, std::vector<int>(rt.tile), {}, {}};
    // Tiles of one flat colour are written straight away; soft gradients go through the other model, where mixed;
    // the rest through this one
    std::vector<int> work;
    std::vector<int> preciseWork;
    work.reserve(std::max(0, last - first));
    int64_t started = now();
    for (int t = first; t < last; t++) {
        uint8_t colour[3];
        if (tiler.flat(t, colour)) {
            tiler.writeFlat(t, colour);
            lane->skipped++;
        } else if (mixed && tiler.wantsPrecise(t, gentleShare)) {
            preciseWork.push_back(t);
        } else {
            work.push_back(t);
        }
    }
    lane->fillNs += now() - started;

    // The tiles of [list] through [model], two slots at a time
    auto runAll = [&](Runtime& model, Tiler& into, const std::vector<int>& list) -> int {
        const int busy = static_cast<int>(list.size());
        if (busy == 0) return 0;
        int result = 0;
        started = now();
        if (!into.fill(model.slots[0], list[0])) result = -5;
        lane->fillNs += now() - started;
        for (int k = 0; k < busy && result == 0; k++) {
            Slot& running = model.slots[k & 1];
            Slot& spare = model.slots[(k + 1) & 1];
            LiteRtStatus status = kLiteRtStatusOk;
            int64_t runNs = 0;
            lane->worker->start([&] {
                const int64_t start = now();
                status = model.LiteRtRunCompiledModel_(model.compiled, 0, 1, &running.input, 1, &running.output);
                runNs = now() - start;
            });
            // Meanwhile: the next tile in, the one before out (both in the other slot)
            bool ok = true;
            started = now();
            if (k + 1 < busy) ok = into.fill(spare, list[k + 1]);
            const int64_t filled = now();
            if (ok && k > 0) ok = into.read(spare, list[k - 1]);
            lane->fillNs += filled - started;
            lane->readNs += now() - filled;
            lane->worker->finish();
            lane->runNs += runNs;
            if (!ok) {
                result = -5;
            } else if (!model.okay(status, "Running on the NPU")) {
                result = -6;
            } else {
                lane->tiles++;
            }
        }
        if (result == 0) {
            started = now();
            if (!into.read(model.slots[(busy - 1) & 1], list[busy - 1])) result = -5;
            lane->readNs += now() - started;
        }
        return result;
    };
    int result = runAll(rt, tiler, work);
    if (result == 0 && !preciseWork.empty()) {
        result = runAll(other, preciseTiler, preciseWork);
        if (result == 0) {
            lane->precise += static_cast<int64_t>(preciseWork.size());
            result = static_cast<int>(preciseWork.size());
        }
    }

    AndroidBitmap_unlockPixels(env, dst);
    AndroidBitmap_unlockPixels(env, src);
    return result;
}

// Where the time went in [lane] since the last call: [tiles, ns filling inputs, ns running, ns reading outputs,
// tiles skipped (flat), tiles run with the other model (soft gradients, where mixed)]; resets.
extern "C" JNIEXPORT jlongArray JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeTimings(JNIEnv* env, jobject, jint laneIndex) {
    Lane* lane = laneOf(laneIndex);
    if (!lane) return env->NewLongArray(0);
    std::lock_guard<std::mutex> lock(lane->lock);
    const jlong values[] = {lane->tiles, lane->fillNs, lane->runNs, lane->readNs, lane->skipped, lane->precise};
    lane->tiles = lane->fillNs = lane->runNs = lane->readNs = lane->skipped = lane->precise = 0;
    jlongArray array = env->NewLongArray(6);
    if (array) env->SetLongArrayRegion(array, 0, 6, values);
    return array;
}

// How many tiles a w x h page takes in [lane].
extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuNpu_nativeTileCount(
    JNIEnv*, jobject, jint laneIndex, jint w, jint h, jint padding) {
    Lane* lane = laneOf(laneIndex);
    if (!lane) return 0;
    std::lock_guard<std::mutex> lock(lane->lock);
    const Runtime& rt = lane->now();
    const int core = rt.tile - 2 * padding;
    if (!rt.compiled || core <= 0) return 0;
    return ((w + core - 1) / core) * ((h + core - 1) / core);
}
