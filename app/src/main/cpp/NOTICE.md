# Garasu's AI sharpening (native code)

From [Mihon Upscale](https://github.com/HaoweiLi97/mihon_img_upscale) by HaoweiLi97 (Apache License 2.0),
GPU (Vulkan) path only. Its Qualcomm and MediaTek NPU backends are left out; `npu_stubs.cpp` reports them
as unavailable.

It builds on:

- [ncnn](https://github.com/Tencent/ncnn) by Tencent (BSD 3-Clause), downloaded at build time.
- [waifu2x-ncnn-vulkan](https://github.com/nihui/waifu2x-ncnn-vulkan) and
  [realcugan-ncnn-vulkan](https://github.com/nihui/realcugan-ncnn-vulkan) by nihui (MIT).
- [Real-CUGAN](https://github.com/bilibili/ailab/tree/main/Real-CUGAN) by Bilibili AI Lab (MIT) for the model.
- [Anime4K](https://github.com/bloc97/Anime4K) by bloc97 (MIT) for the line-restore shaders.
