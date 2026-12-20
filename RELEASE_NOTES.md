### What's new

- **Upscaled badges:** the Downloads tab says which titles' chapters are upscaled ("Upscaled", or "3 of 6
  upscaled"), and a series' chapter list marks each upscaled chapter, or how far one being upscaled in the
  background has got.
- **Upscaling in the download queue:** a chapter that's upscaled as it downloads gets a second, thinner bar, and
  its count says how many pages are upscaled ("12/30 · 10 upscaled").
- **Older upscales, redone:** chapters an older version upscaled (with Anime4K, or before pages said where they were
  upscaled) say "Upscaled · older version". Their original pages were replaced, so Settings → Downloads →
  Upscaling → **Upscaled by an older version** downloads them again, to be upscaled with Real-ESRGAN on the NPU.
- **What's new after an update:** the first time Garasu opens after an update, this sheet lists what changed since
  you last looked. The update notification says "Garasu updated" with the release number, as About does.
- **Faster upscaling on the NPU:** pages are upscaled with Real-ESRGAN in 8 bits, fine-tuned for its own rounding
  and smoothed as it's read: as good as the 16-bit version to the eye, and about three times as fast (a 9-page
  chapter in about 15 s on the Tab S11 Ultra).
- **Upscaled chapters:** every downloaded chapter is redrawn at twice the resolution: as it downloads, just ahead of
  where you're reading for chapters read online, and in the background for chapters downloaded before (pausing
  while you scroll, on low battery or when the device gets hot). Settings → Downloads → Upscaling.
- **Upscaled badge in the reader:** the page number capsule says whether the page you're on is upscaled, and where:
  **Upscaled · NPU** or **Upscaled · GPU**.
- **GPU fallback (optional):** Settings → Downloads → Upscaling → **Use the GPU when the NPU can't** upscales with
  the same Real-ESRGAN on the GPU where the NPU isn't supported or fails (off by default).
- **Fixed: soft pages while reading online.** Pages an older version upscaled were kept in a cache and shown again;
  each version now keeps its own.
- **Upscale test:** long-press a page and tap **Upscale** to compare the versions side by side, zoomed in, with
  their timings.
