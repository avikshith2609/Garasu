// Garasu: garasu_gradients.h for the app (GarasuGradients.kt).
#include <android/bitmap.h>
#include <jni.h>

#include "garasu_gradients.h"

// Evens out [bitmap] (ARGB_8888, changeable) in place, in up to [threads] threads. Whether it could.
extern "C" JNIEXPORT jboolean JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuGradients_nativeEven(JNIEnv* env, jobject, jobject bitmap, jint threads) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    garasu::GradientOptions options;
    options.threads = threads;
    garasu::Gradients::run(static_cast<uint8_t*>(pixels), info.stride, static_cast<int>(info.width),
                           static_cast<int>(info.height), options);
    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}
