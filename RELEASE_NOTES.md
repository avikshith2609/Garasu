### What's new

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
