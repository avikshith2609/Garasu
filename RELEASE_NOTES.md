### What's new

- **Upscale test, fixed:** tapping Upscale closed the reader. The upscaling engine's multi-threading part trips
  over some tablets' CPU setup and ended the app; it's now set up so it doesn't. If the test ever closes the app
  again, the next try says which step it was on.
- **Upscale test:** long-press a page and tap **Upscale**. Garasu redraws a band from the middle of that page at
  twice the resolution with an anime upscaling model (Real-ESRGAN's anime video model) on the GPU, then shows it
  next to the page as the reader draws it now: slide to compare, pinch or double-tap to zoom in on the lines.
  It also says how long it took, and about how long a whole page and the chapter would take. Nothing changes
  while you read: this is a test to see whether upscaling chapters in the background is worth it.
