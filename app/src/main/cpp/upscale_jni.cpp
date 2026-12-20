// Garasu: runs Real-ESRGAN's anime video model (realesr-animevideov3, 2x; BSD-3-Clause, by Xintao Wang)
// with ncnn (BSD-3-Clause, Tencent) on the GPU through Vulkan, or on the CPU when there's no Vulkan.
// The page is done in tiles with a 10-pixel overlap, mirrored at the edges, as in Real-ESRGAN-ncnn-vulkan.

#include <jni.h>
#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <android/log.h>

#include <algorithm>
#include <cstdlib>
#include <cstdint>
#include <mutex>
#include <string>

#include "gpu.h"
#include "net.h"

#define TAG "GarasuUpscale"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace {

constexpr int kScale = 2;
constexpr int kPad = 10;

std::mutex gLock;
ncnn::Net* gNet = nullptr;
bool gGpu = false;
std::string gDevice;

inline int mirror(int v, int size) {
    if (size == 1) return 0;
    v = std::abs(v);
    return (size - 1) - std::abs(v - (size - 1));
}

inline uint8_t toByte(float v) {
    const float scaled = v * 255.f + 0.5f;
    return static_cast<uint8_t>(std::min(255.f, std::max(0.f, scaled)));
}

}  // namespace

// ncnn's Android build includes LLVM OpenMP. On some Android kernels, cores going offline between its CPU
// count and its topology discovery trip an assertion that ends the whole app (SIGABRT). Turn its affinity
// handling off before anything can start it (as in Mihon Upscale, Apache-2.0).
extern "C" void kmp_set_defaults(char const* defaults);

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    setenv("KMP_AFFINITY", "disabled", 1);
    setenv("KMP_TOPOLOGY_METHOD", "flat", 1);
    setenv("OMP_PROC_BIND", "false", 1);
    unsetenv("OMP_PLACES");
    kmp_set_defaults("KMP_AFFINITY=disabled|KMP_TOPOLOGY_METHOD=flat");
    return JNI_VERSION_1_6;
}

// Sets up Vulkan (once); true if there's a GPU to use.
extern "C" JNIEXPORT jboolean JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuUpscaler_nativeCreateGpu(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(gLock);
    static bool created = false;
    static bool hasGpu = false;
    if (!created) {
        ncnn::create_gpu_instance();
        hasGpu = ncnn::get_gpu_count() > 0;
        created = true;
    }
    gGpu = hasGpu;
    gDevice = gGpu ? ncnn::get_gpu_info(ncnn::get_default_gpu_index()).device_name() : "CPU";
    LOGI("GPU: %s", gDevice.c_str());
    return gGpu ? JNI_TRUE : JNI_FALSE;
}

// Loads the model in one of three set-ups (GarasuUpscaler.MODE_*): 0 the GPU with half-precision storage and
// full-precision maths (Real-ESRGAN-ncnn-vulkan's own set-up), 1 the GPU at full precision with its matrix units
// off, 2 the CPU at full precision. Half-precision maths (ncnn's default) overflows on some GPUs, which leaves
// black blocks all over the result. Modes 0 and 1 fall back to the CPU if there's no GPU (after nativeCreateGpu).
extern "C" JNIEXPORT jboolean JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuUpscaler_nativeLoadModel(
    JNIEnv* env, jobject, jobject assetManager, jstring paramPath, jstring modelPath, jint mode) {
    std::lock_guard<std::mutex> lock(gLock);
    AAssetManager* assets = AAssetManager_fromJava(env, assetManager);
    if (assets == nullptr) return JNI_FALSE;

    delete gNet;
    gNet = nullptr;

    const bool gpu = mode != 2 && gGpu;
    if (!gpu) gDevice = "CPU";

    auto* net = new ncnn::Net();
    net->opt.use_vulkan_compute = gpu;
    net->opt.num_threads = 2;
    const bool halfStorage = gpu && mode == 0;
    net->opt.use_fp16_packed = halfStorage;
    net->opt.use_fp16_storage = halfStorage;
    net->opt.use_fp16_arithmetic = false;
    net->opt.use_bf16_storage = false;
    net->opt.use_bf16_packed = false;
    net->opt.use_int8_inference = false;
    net->opt.use_int8_packed = false;
    net->opt.use_int8_storage = false;
    net->opt.use_int8_arithmetic = false;
    if (gpu && mode == 1) {
        net->opt.use_cooperative_matrix = false;
        net->opt.use_shader_local_memory = false;
    }

    const char* param = env->GetStringUTFChars(paramPath, nullptr);
    const char* model = env->GetStringUTFChars(modelPath, nullptr);
    const int paramResult = net->load_param(assets, param);
    const int modelResult = net->load_model(assets, model);
    env->ReleaseStringUTFChars(paramPath, param);
    env->ReleaseStringUTFChars(modelPath, model);

    if (paramResult != 0 || modelResult != 0) {
        LOGE("Couldn't load the model (param %d, model %d)", paramResult, modelResult);
        delete net;
        return JNI_FALSE;
    }
    gNet = net;
    gGpu = gpu;
    LOGI("Ready on %s (mode %d)", gDevice.c_str(), gpu ? mode : 2);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuUpscaler_nativeDevice(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(gLock);
    return env->NewStringUTF(gDevice.c_str());
}

// Fills dst (twice src's size, both ARGB_8888) with src upscaled, tiles firstTile to firstTile + tileCount - 1
// (tileSize squares, row by row from the top left), so a caller can pause between tiles. 0 on success.
extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuUpscaler_nativeUpscale(
    JNIEnv* env, jobject, jobject src, jobject dst, jint tileSize, jint firstTile, jint tileCount) {
    std::lock_guard<std::mutex> lock(gLock);
    if (gNet == nullptr) return -1;

    AndroidBitmapInfo srcInfo;
    AndroidBitmapInfo dstInfo;
    if (AndroidBitmap_getInfo(env, src, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dst, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return -2;
    }
    if (srcInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || dstInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        dstInfo.width != srcInfo.width * kScale || dstInfo.height != srcInfo.height * kScale) {
        return -3;
    }

    void* srcPixels = nullptr;
    void* dstPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, src, &srcPixels) != ANDROID_BITMAP_RESULT_SUCCESS) return -4;
    if (AndroidBitmap_lockPixels(env, dst, &dstPixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, src);
        return -4;
    }

    const int w = static_cast<int>(srcInfo.width);
    const int h = static_cast<int>(srcInfo.height);
    const int tile = std::max(32, static_cast<int>(tileSize));
    int result = 0;

    const int columns = (w + tile - 1) / tile;
    const int rows = (h + tile - 1) / tile;
    const long long total = static_cast<long long>(columns) * rows;
    const long long first = std::max(0, static_cast<int>(firstTile));
    const long long last = std::min(total, first + std::max(0, static_cast<int>(tileCount)));

    for (long long t = first; t < last && result == 0; t++) {
        {
            const int tx = static_cast<int>(t % columns) * tile;
            const int ty = static_cast<int>(t / columns) * tile;
            const int tw = std::min(tile, w - tx);
            const int th = std::min(tile, h - ty);
            const int pw = tw + 2 * kPad;
            const int ph = th + 2 * kPad;

            // RGB from 0 to 1, one plane per channel, mirrored past the page edges
            ncnn::Mat in(pw, ph, 3);
            float* r = in.channel(0);
            float* g = in.channel(1);
            float* b = in.channel(2);
            for (int y = 0; y < ph; y++) {
                const int sy = mirror(ty - kPad + y, h);
                const auto* row = static_cast<const uint8_t*>(srcPixels) + static_cast<size_t>(sy) * srcInfo.stride;
                for (int x = 0; x < pw; x++) {
                    const int sx = mirror(tx - kPad + x, w);
                    const uint8_t* px = row + sx * 4;
                    const int i = y * pw + x;
                    r[i] = px[0] / 255.f;
                    g[i] = px[1] / 255.f;
                    b[i] = px[2] / 255.f;
                }
            }

            ncnn::Mat out;
            {
                ncnn::Extractor ex = gNet->create_extractor();
                ex.input("data", in);
                if (ex.extract("output", out) != 0 || out.c < 3 || out.w != pw * kScale || out.h != ph * kScale) {
                    LOGE("Tile %d,%d failed", tx, ty);
                    result = -5;
                    break;
                }
            }

            const float* outR = out.channel(0);
            const float* outG = out.channel(1);
            const float* outB = out.channel(2);
            const int outW = out.w;
            for (int y = 0; y < th * kScale; y++) {
                const int dy = ty * kScale + y;
                auto* row = static_cast<uint8_t*>(dstPixels) + static_cast<size_t>(dy) * dstInfo.stride;
                const auto* srcRow =
                    static_cast<const uint8_t*>(srcPixels) + static_cast<size_t>(dy / kScale) * srcInfo.stride;
                const int oy = y + kPad * kScale;
                for (int x = 0; x < tw * kScale; x++) {
                    const int dx = tx * kScale + x;
                    const int oi = oy * outW + x + kPad * kScale;
                    uint8_t* px = row + dx * 4;
                    px[0] = toByte(outR[oi]);
                    px[1] = toByte(outG[oi]);
                    px[2] = toByte(outB[oi]);
                    px[3] = srcRow[(dx / kScale) * 4 + 3];
                }
            }
        }
    }

    AndroidBitmap_unlockPixels(env, dst);
    AndroidBitmap_unlockPixels(env, src);
    return result;
}
