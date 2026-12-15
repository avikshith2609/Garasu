# Garasu's AI sharpening (native code)

From [Mihon Upscale](https://github.com/HaoweiLi97/mihon_img_upscale) by HaoweiLi97 (Apache License 2.0):
the GPU (Vulkan) path and the MediaTek NPU backend (`litert_backend.cpp`). Its Qualcomm NPU backend is left
out; `npu_stubs.cpp` reports it as unavailable.

It builds on:

- [ncnn](https://github.com/Tencent/ncnn) by Tencent (BSD 3-Clause), downloaded at build time.
- [waifu2x-ncnn-vulkan](https://github.com/nihui/waifu2x-ncnn-vulkan) and
  [realcugan-ncnn-vulkan](https://github.com/nihui/realcugan-ncnn-vulkan) by nihui (MIT).
- [Real-CUGAN](https://github.com/bilibili/ailab/tree/main/Real-CUGAN) by Bilibili AI Lab (MIT) for the model.
- [Anime4K](https://github.com/bloc97/Anime4K) by bloc97 (MIT) for the line-restore shaders.
- [LiteRT](https://github.com/google-ai-edge/LiteRT) by Google (Apache License 2.0) and MediaTek's NeuroPilot
  runtime for the NPU option: the runtime comes from Google's Maven repository; its public C headers are in
  `third_party/litert-c-2.2.0`. The NPU model is made at build time from the Real-CUGAN model above
  (`tools/npu`).
