### What's new

- **Upscale test, finding the crash:** the test now notes each step it takes (starting the upscaler, setting
  up the GPU, loading the model, upscaling). If it closes the app, opening it again shows the step it was on,
  with **Try again** and **Try on the CPU (slower)**.
- **Upscale test:** long-press a page and tap **Upscale**. Garasu redraws a band from the middle of that page at
  twice the resolution with an anime upscaling model (Real-ESRGAN's anime video model) on the GPU, then shows it
  next to the page as the reader draws it now: slide to compare, pinch or double-tap to zoom in on the lines.
  It also says how long it took, and about how long a whole page and the chapter would take. Nothing changes
  while you read: this is a test to see whether upscaling chapters in the background is worth it.
