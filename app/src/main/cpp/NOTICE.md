# Third-party code used by Garasu's page upscaling

- [ncnn](https://github.com/Tencent/ncnn), by Tencent: BSD 3-Clause License. Downloaded by the CI as the Android
  Vulkan SDK and linked in.
- [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN), by Xintao Wang: BSD 3-Clause License. The
  realesr-animevideov3 2x model (ncnn format, from the v0.2.5.0 release) is downloaded by the CI into the app's
  assets. The tiling (10-pixel overlap, mirrored edges) follows
  [Real-ESRGAN-ncnn-vulkan](https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan) (MIT). The CI also converts its
  weights into the LiteRT models pages are upscaled with on the NPU (tools/npu/export_models.py).
- [LiteRT](https://github.com/google-ai-edge/LiteRT), by Google: Apache License 2.0. Its runtime, MediaTek NPU and
  GPU accelerator packages come from Google's Maven repository; its C API headers are in third_party/litert-c-2.2.0.
- [Anime4K](https://github.com/bloc97/Anime4K), by bloc97: MIT License. The Upscale CNN x2 and Upscale+Denoise
  CNN x2 shaders (UL, VL and L) are downloaded by the CI into the app's assets with their LICENSE, and run as they
  are by anime4k_gl.cpp, which implements the parts of mpv's user shader format they use.
- [Pepper&Carrot](https://www.peppercarrot.com), by David Revoy: Creative Commons Attribution 4.0. Pages of the webcomic
  are among the drawings the 8-bit NPU model and the shading model were trained on (tools/train/scenes.py, tools/shade);
  none are in the app.
