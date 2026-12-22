cmake_minimum_required(VERSION 3.18)
project(garasu-upscale)

# Garasu: page upscaling. Anime4K's CNN upscaling shaders on OpenGL ES 3 (anime4k_gl.cpp) for reading and
# downloads, Real-ESRGAN's anime video model (realesr-animevideov3, 2x) on ncnn's Vulkan backend for the
# Upscale test, and both as LiteRT models on the NPU (npu_runner.cpp). The CI downloads the ncnn Android Vulkan SDK into third_party/ (see app/build.gradle.kts).

set(CMAKE_CXX_STANDARD 17)

set(NCNN_SDK_DIR "${NCNN_SDK_DIR}" CACHE PATH "Path to the ncnn Android Vulkan SDK")
if(NOT NCNN_SDK_DIR)
    message(FATAL_ERROR "NCNN_SDK_DIR is not set")
endif()

set(ncnn_DIR ${NCNN_SDK_DIR}/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

add_library(garasu-upscale SHARED upscale_jni.cpp anime4k_gl.cpp npu_runner.cpp gradients_jni.cpp)
# (the shading step is all loops over pixels: a fifth faster this way)
set_source_files_properties(gradients_jni.cpp PROPERTIES COMPILE_OPTIONS "-O3")
# LiteRT's C API (headers only: the runtime is loaded from the app's libraries at run time)
target_include_directories(garasu-upscale PRIVATE "${CMAKE_SOURCE_DIR}/../../../../third_party/litert-c-2.2.0/include")
target_link_libraries(garasu-upscale ncnn android log jnigraphics EGL GLESv3)
