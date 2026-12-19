# Third-party code used by Garasu's page upscaling

- [ncnn](https://github.com/Tencent/ncnn), by Tencent: BSD 3-Clause License. Downloaded by the CI as the Android
  Vulkan SDK and linked in.
- [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN), by Xintao Wang: BSD 3-Clause License. The
  realesr-animevideov3 2x model (ncnn format, from the v0.2.5.0 release) is downloaded by the CI into the app's
  assets. The tiling (10-pixel overlap, mirrored edges) follows
  [Real-ESRGAN-ncnn-vulkan](https://github.com/xinntao/Real-ESRGAN-ncnn-vulkan) (MIT).
