### What's new

- **Pages are upscaled with Real-ESRGAN on the NPU:** downloads, the pages just ahead of where you're reading,
  and older downloads in the background now use Real-ESRGAN on the NPU (420 px tiles). Only the NPU, unless the
  GPU fallback below is on: where it can't run, pages stay as they are. The first page takes a few seconds more
  while the NPU compiles the model.
  "Clean up compression" is gone (it was Anime4K's). The Upscale test opens on Real-ESRGAN · NPU.
- **Pages are upscaled with the smoothed 8-bit Real-ESRGAN:** as good as the 16-bit-values version to the eye,
  about three times as fast (a 9-page chapter in about 15 s instead of 45 s on the Tab S11 Ultra). Pages already
  upscaled stay as they are; the pages ahead of where you're reading are done again with it.
- **Upscale test: 8-bit Real-ESRGAN, smoothed:** the 8-bit version's grain in gradients and soft shading (skies,
  glows, hair) is smoothed away as its tiles are read: each value becomes the mean of the nearby values within 5
  levels of it, so changes of a few levels go and every edge and line stays. In a simulation it ends up with less
  grain than the 16-bit-values version, at 8-bit speed (the smoothing runs while the NPU does the next tile).
- **Upscale test: 8-bit Real-ESRGAN, fine-tuned:** the 8-bit version is now trained a little (on the build
  machine) to give the full-precision result with its own 8-bit rounding, which removes most of its grain in flat
  colour. Pages stay on the 16-bit-values version, which still cleans up noise better.
- **Fixed: soft pages while reading online.** Pages upscaled while reading were kept in a cache that older builds
  had filled with Anime4K's softer pages, and those were shown again (with the plain "Upscaled" badge). Each engine
  now keeps its own pages, so they're upscaled again with Real-ESRGAN; the same goes for half-done chapters in
  the background.
- **Where a page was upscaled:** the reader's badge now says **Upscaled · NPU** or **Upscaled · GPU** (just
  "Upscaled" for pages upscaled before this version), and Settings → Downloads → Upscaling has a **Runs on** line.
  Pages are only ever upscaled with Real-ESRGAN (Anime4K is left in the Upscale test, for comparison).
- **GPU fallback (optional):** Settings → Downloads → Upscaling → **Use the GPU when the NPU can't** (off by
  default). Where the NPU isn't supported, or fails to load the model, pages are upscaled with the same
  Real-ESRGAN on the GPU instead, through LiteRT's GPU accelerator (OpenCL, or OpenGL) rather than the old ncnn
  path: the same models, tiles and overlapped copying as on the NPU. **Real-ESRGAN · GPU** in the Upscale test now
  runs this, in 256 and 420 px tiles, with the time per tile.
- **Upscale test: 8-bit Real-ESRGAN, tuned:** the 8-bit version's channels are evened out (the network computes
  the same) and its ranges leave out the rarest extreme values, so its 256 steps go where pages are: in a
  simulation it has about half the error of the blotchy one. Tap its line in the test to compare it with the
  others; it's still only in the test.
- **NPU test (MediaTek):** the Upscale test can now run on the NPU as well as the GPU: **Anime4K · GPU**, **Anime4K · NPU**, **Real-ESRGAN · NPU** and **Real-ESRGAN · GPU**. The NPU runs only on the
  NPU (no fallback); if it can't run a model, the test says why. The first NPU run compiles the model for this
  chip, which can take a while. For Anime4K on the NPU it also shows how far the result is from the GPU's (the same
  network, so they should match).
- **Upscaling that keeps up:** pages are now upscaled with Anime4K (a small network made for real-time video)
  instead of Real-ESRGAN: a fraction of a second per page on the GPU instead of about 16 seconds, with far less
  power and memory.
  - **New downloads come out upscaled:** each page is upscaled as it arrives, while the next ones download.
  - **While reading:** the next 3 pages are upscaled ahead of the one you're on, so they're ready before they
    come into view, for chapters read online too. To keep scrolling smooth, a page on screen never changes, the
    work is done in small pieces that step aside while you scroll, and pages are JPEGs, which decode faster.
  - **Older downloads** are done in the background only while charging.
  - **Clean up compression** (Settings → Downloads → Upscaling, on by default) also smooths out JPEG blocks.
  - The Upscale test compares Anime4K, Anime4K with clean-up, and Real-ESRGAN.
- **Large pages upscaled too:** pages over 10 million pixels used to keep their originals; now every page is
  upscaled (a page only stays original if it's animated, or if the device runs out of memory for it).
- **Upscaled badge:** the page number capsule at the bottom of the reader says whether the page you're on is
  **Upscaled** (a sparkle in the accent colour) or still the **Original**. On an original page of the chapter
  being upscaled it shows how far that is (for example "Original · upscaling 12 of 43"), or that it's paused.
  It shows for downloaded chapters, even with page numbers turned off.
- **More:** the second Downloads row is gone (the Downloads tab is in the tab bar; Settings → Downloads stays).
- **Upscaled chapters:** every downloaded chapter is redrawn at twice the resolution with the AI model (Real-ESRGAN
  anime), so lines stay clean on a big screen. It runs in the background (a notification shows its progress) and
  never while you scroll: it pauses whenever the page moves, on low battery or battery saver (unless charging) and
  when the device runs hot. The chapter you open goes first, starting just ahead of where you are, then the next
  chapter, then new downloads, then the rest (unread first). Pages that are done show while the rest is upscaled;
  once a whole chapter is done, its upscaled pages replace the originals (deleting and downloading it again
  brings them back). Each page is checked, and the set-up that works on this device is used. About 16 s a page on
  a Mali-G925. Switch and status: **Settings → Downloads → Upscaling**.
- **Upscale test, broken result fixed:** on some GPUs (the Mali-G925 among them) the upscaler's default half-precision
  maths overflowed and covered the page in black blocks. It now uses full-precision maths, checks every result
  against the original page, and if it still comes out wrong moves to a safer set-up (full-precision GPU, then the
  CPU), remembering the one that works. Switch between **Fast GPU**, **Full-precision GPU** and **CPU** under the
  comparison to see each one's look and time.
- **Upscale test, crash fixed:** the crash wasn't the upscaler. Reading a page of a downloaded chapter (CBZ)
  the way the test did could hand back more data than asked for, which overran memory and closed the app. Reading
  from downloaded chapters now never returns more than asked, and the test loads the page into memory first.
  If something still closes the app, opening the test again shows the step it was on, with **Try again** and
  **Try on the CPU (slower)**.
- **Upscale test:** long-press a page and tap **Upscale**. Garasu redraws a band from the middle of that page at
  twice the resolution with an anime upscaling model (Real-ESRGAN's anime video model) on the GPU, then shows it
  next to the page as the reader draws it now: slide to compare, pinch or double-tap to zoom in on the lines.
  It also says how long it took, and about how long a whole page and the chapter would take. Nothing changes
  while you read: this is a test to see whether upscaling chapters in the background is worth it.
