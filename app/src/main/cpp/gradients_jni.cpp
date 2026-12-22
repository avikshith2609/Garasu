// Garasu: garasu_gradients.h for the app (GarasuGradients.kt).
#include <android/bitmap.h>
#include <jni.h>
#include <sys/resource.h>

#include "garasu_gradients.h"

namespace {

// The reader is scrolling: work on pages nobody waits for goes gently
std::atomic<bool> gScrolling{false};

// A page nobody waits for gives way to everything on screen (as Android's THREAD_PRIORITY_BACKGROUND). The caller's
// own thread is set, and set back, in Kotlin
void inBackground() { setpriority(PRIO_PROCESS, 0, 10); }

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuGradients_nativeSetScrolling(JNIEnv*, jobject, jboolean scrolling) {
    gScrolling.store(scrolling == JNI_TRUE, std::memory_order_relaxed);
}

// Evens out [bitmap] (ARGB_8888, changeable) in place, in up to [threads] threads; [waitedFor]: a page on screen waits
// for it, so it's done at full speed. Whether it could.
extern "C" JNIEXPORT jboolean JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuGradients_nativeEven(
    JNIEnv* env, jobject, jobject bitmap, jint threads, jboolean waitedFor) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    garasu::GradientOptions options;
    options.threads = threads;
    if (waitedFor != JNI_TRUE) {
        options.started = inBackground;
        options.gently = &gScrolling;
    }
    garasu::Gradients::run(static_cast<uint8_t*>(pixels), info.stride, static_cast<int>(info.width),
                           static_cast<int>(info.height), options);
    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}
