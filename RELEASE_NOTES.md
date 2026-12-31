### What's new

- **Notifications go away once you've looked:** opening Updates removes the new-chapter notifications, and with them the
  number on Garasu's icon. None are posted while Updates is open. The ones about failed updates and extension updates
  go away when you open their pages, and an extension update is announced once instead of every time Garasu starts.
- **Genres with AND, OR and NOT, on every source with genres:** in a source's filters, pick an operator and tap genres,
  for example Action AND Isekai AND (Magic OR System) NOT Harem. Sites treat several genres differently, and most have
  no such choice, so Garasu finds out what a site does and puts the lists together itself where the site can't. That
  can take a little longer. Saved searches keep the operators, and what you look for is shown above the results.
- **More filters for every source with filters:** hide titles in your library, hide titles you've started, and leave
  out titles with certain words.
- **A filter window that uses the screen:** on a tablet, genres are next to everything else, options are buttons instead
  of menus, and there's a search for genres.
- **Source pages fill the screen:** Browse is a grid that goes on as you scroll, below Latest and your saved searches.
- **Everything from Komikku 1.14.3:** 40 changes, nearly all fixes; the ones you may notice are below. The library
  database changes with this version, so going back to an older one means reinstalling it and restoring a backup.
- **Sources behind Cloudflare:** they pass its check more reliably, also on networks with both IPv4 and IPv6, and no
  longer hang when a check fails.
- **Garasu closing in the background:** the log file it kept open in your Garasu folder could make Android close the
  app. It's now only open while something is written to it.
- **Built-in browser:** a page you already closed can't close another screen anymore.
- **Files:** replacing an exported library, a saved image or a local title's cover with a smaller file no longer leaves
  the end of the old one in it.
- **Incognito, sync, backups and Discord:** merged titles follow the incognito setting of their sources, a restore keeps
  the date a title was added, and many Discord fixes.
- **Fixed: titles missing from Continue reading:** the widget left out every title you were caught up on, so what you
  had just read could be missing while older titles stayed. It now shows the same titles as History, in the same order.
  One without a next chapter says Up to date, and a tap opens its page.
- **Fixed: Continue reading sometimes didn't open:** when Android had cleared Garasu from memory, a tap could open the
  reader before your extensions were loaded; it said "Source not installed" and closed again. The same could happen
  with chapters opened from a notification.
- **Fixed: New chapters and the app icon after Continue reading:** with a chapter opened from the widget, both only led
  back to that chapter. New chapters now opens the title, and going back from the chapter leads to your library instead
  of out of the app.
- **Continue reading keeps up:** the widget is brought up to date as you leave Garasu, also when you close the app right
  after reading.
- **Widgets without a background:** in a widget's settings, turn Background off and only the covers and the text stay,
  right on your wallpaper, as with Samsung's Calendar widget. The text is white with a soft shadow, or dark on a bright
  wallpaper. The settings page now looks like Samsung's too: Background, Opacity in three steps, and Colors (light,
  dark, or matching dark mode).
- **Home screen widgets in Samsung's style:** two of them, in the widget list under Garasu. **Continue reading** shows
  what you read last; a tap opens the reader at the page where you stopped. **New chapters** shows what's new in your
  library, with a button to check again, and takes the place of the old updates grid. They change with their size: one
  title in a strip, a large cover with your progress, or rows of covers. On Samsung devices (One UI 7 and later) the
  home screen blurs the wallpaper behind them as it does for Samsung's own widgets. Hold a widget and tap Settings for
  the background's color and how see-through it is. With app lock on they show nothing.
  The way to get that blur is from [Blur Widget Demo](https://github.com/thatjoshguy67/blur-widget-demo) by
  Josh Skinner (MIT licence).
- **Fixed: a notification or widget could open the wrong chapter:** with a chapter still open in the reader, tapping
  another one in a notification went back to the open one. It now opens the one you tapped.
- **Downloaded chapters: pages are there when you get to them:** in the long strip a page was only opened when it was
  three quarters of a screen away, so scrolling fast or dragging the page slider showed black pages with a spinner, also
  in downloaded chapters. Their pages are now opened up to four screens ahead (less on devices with little memory), in
  the direction you go. Upscaled pages also open faster: they no longer go through a colour conversion that changed
  nothing in them, and pages you've dragged past aren't opened first any more.
- **Downloads slow down later for heat:** upscaling downloads went at half speed from 85% of Android's heat limit, and
  stopped at 95% until the device was back at 70%, barely warm. Now they run at full speed up to 92%, then ease off
  little by little (half speed at the limit), and only wait at the limit itself, until 95%. The queue shows how close
  the device is. The device can get warmer than before while many chapters download. Pages you're reading are still
  never slowed.
- **Split view: no more dark strip above the pages:** Android keeps the status bar in split view, and the reader kept
  asking to hide it, so the pages started below it with a dark strip behind the clock and battery. They now go on
  behind it, and its icons turn dark over bright pages and light over dark ones.
- **Fixed: read chapters that stayed under On device:** a download is found by its name, so when a site renamed the
  chapter, or a second copy was saved as "… (1)", Delete after reading couldn't find it and the title stayed in the
  list. Garasu now also reads which chapter a download says it is (its link and number are saved in it). If every
  chapter it could be is read, and Delete after reading is on, it's deleted; otherwise it goes back to its chapter. A
  file that still matches nothing is left alone, and the list shows its name. Downloading a chapter again replaces the
  old copy instead of saving a second one.
- **A second, tiny model for shading:** the upscaler only sees a small patch at a time, so in wide dark gradients and
  glows it can't tell faint shading from what a site's compression left. A small model now looks at each finished page
  from further away and corrects just that. On scenes it never saw, the patterns left where the drawing is smooth are
  43% weaker beside something bright (0.25 levels where they were 0.44), half as strong in night scenes (0.19, was
  0.39) and 19% weaker in dark panels (0.22, was 0.27). The changes are faint: look right beside bright drawings and in
  glows. Lines on manhwa pages stay as they were, black between panels stays blacker, and the step takes about a third
  less time than the one it replaces. What it costs: very faint patterns that belong to the drawing come out slightly
  weaker (86% of their strength, was 90%). Trained on made-up scenes, anime frames and pages of
  [Pepper&Carrot](https://www.peppercarrot.com) by David Revoy
  ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)). Online pages are upscaled again; downloaded ones keep
  their look.
- **8-bit model trained on dark scenes and bright drawings over them:** sites compress their pages, which leaves faint
  blocks and tints in dark gradients, worst right beside something bright. The model used to keep them; now it's
  trained to give what the drawing looked like before that. On scenes it never saw, the patterns left in flat parts
  are 19% weaker beside bright drawings (0.78 levels where they were 0.96), 30% on comic pages (0.90, was 1.29), 11%
  in fades to black (0.47, was 0.53) and 8% in dark panels with something bright in them (0.57, was 0.62). Plain dark
  panels stay about as they were, and it's as fast as before. On pieces of manhwa pages it comes 0.7 dB closer to the
  ideal overall, with strong ink lines about the same (0.1 dB further from it; in a few spots one is slightly lighter).
  Pages a site serves uncompressed, which few do, lose a little on lines (0.4 to 0.7 dB). Trained on made-up dark
  scenes, anime frames, and pages of [Pepper&Carrot](https://www.peppercarrot.com) by David Revoy
  ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)). Online pages are upscaled again; downloaded ones keep
  their look.
- **Fixed: scrolling that stuttered while pages ahead were upscaled:** r149's evening out of faint shading took four
  threads at full priority each time a page was done, also while you scrolled. That froze the screen for moments at a
  time, and a swipe could stop dead where you let go instead of gliding on. Now all the heavy work on pages ahead and
  downloads gives way to the screen, and this step uses two threads and slows down while you scroll.
- **Dark, faint shading:** panels that are nearly black, or fade to black, came out with bands and patches with a tint
  of their own. The 8-bit model's last step could only make colours in jumps of 1.9 levels (of 255), which shows most
  in shading a few levels wide; now it's one level, at the same speed. And before a page is saved its faint shading
  is evened out, with very fine noise in dark parts so it survives saving. On made-up dark panels, alone and with
  something bright drawn over them, the patterns left in flat parts are about a fifth weaker (0.54 levels where
  they were 0.69), and pages overall closer to full precision (43.5 dB where they were 42.4). The Upscale test shows
  how long the evening takes on your device. Online pages are upscaled again; downloaded ones keep their look.
- **8-bit model trained on anime:** the 8-bit model trained on about 5,500 frames of four anime films (Ghibli,
  Shinkai, Paprika, Summer Wars) as well as the made-up tiles it learned from before, for about 3,000 steps. Scored
  against the full-precision model on frames from the end of each film that it never saw: blotches in flat areas
  0.30 levels where they were 0.51 (16-bit: 0.46), in dark frames 0.31 where they were 0.49 (16-bit: 0.34), on
  dark scenes 0.32 where they were 0.43 (16-bit: 0.29), and pages overall sharper, 43.4 dB where they were 42.3
  (16-bit: 45.6); line art and your earlier test pages 45.5 dB where they were 44.3. As fast as before. Pages
  upscaled before keep their look (online ones are upscaled again).
- **Fixed: pages read online kept their old look after an update:** pages upscaled while reading are kept for the
  chapter you're reading and the one before, and they stayed as they were after an update that trained the model
  again, or after changing Saved quality, so a chapter read online before r141 still showed the old model's pages,
  saved at 92. Now they're upscaled again with the current model and quality, the same as downloads.
- **Fewer blotches in dark areas:** the 8-bit model is trained a second time, on dark, near-flat areas (dark coats,
  boots, night skies) and against blotches rather than fine grain. On dark scenes the blotches are about a quarter
  weaker, which is half of the way to 16-bit (0.45 levels, where they were 0.61; 16-bit 0.29), and pages overall come
  out closer to the full-precision model (46.2 dB, where it was 45.1; line art 40.1, where it was 38.5). It's as fast
  as before. Pages downloaded before keep the look they were upscaled with.
- **Saved quality:** the stair steps in dark, near-flat areas came from saving upscaled pages as JPEG at quality 92,
  not from the model. Upscaled pages are now saved at 97, where the steps are about half as strong, in bigger files.
  Settings → Downloads → Upscaling → **Saved quality** picks 92, 95, 97 or 99, and the Upscale test measures each on
  your device: the size of a page, how long saving and opening it take with the reader's own decoder, and how far it
  is from the result before saving. Tap a line to see your page saved at that quality.
- **A cleaner 8-bit model:** fine-tuned again on soft gradients and shading as well as line art, with the grain in
  flat areas counted more: a little less grain in skies, glows and hair (44.7 dB against the full-precision model,
  where the last one was 44.5; 16-bit values were 47.0). Pages downloaded before keep the look they were upscaled
  with.
- **8-bit, with 16-bit where it shows:** pages are upscaled with the 8-bit model, and only the parts with soft
  shading that changes across them (glows, skin, hair, coloured skies) with 16-bit values, where 8 bits show grain.
  Line art, text, flat areas and calm gradients stay 8-bit, so a page costs between the two: on a page with 40% of
  such parts, about 1.7 times faster than all 16-bit. Pages say **Upscaled · NPU · 8 + 16-bit** when they used both.
  Settings → Downloads → Upscaling → **16-bit for soft shading** turns it off (all 8-bit, fastest); the Upscale test
  shows how many of a page's parts went 16-bit.
- **Cooler:** downloads and background upscaling slow down as the device warms (one page at a time when warm,
  rests between pages when hot, a wait when too hot), and the queue says so; pages you're reading are never slowed.
  The background no longer upscales chapters you've already read.
- **Read and deleted downloads leave On device:** when a source changes a chapter (a new link or scanlator), its
  download stopped matching it: the chapter showed as not downloaded, Delete after reading couldn't find it, and the
  title stayed under Downloads → On device. Such downloads are now given back to their chapter, and deleted if
  they're read and Delete after reading says so. On device counts only a title's chapters, and anything else in its
  folder apart. The background upscaler no longer brings back a chapter deleted while it was rewriting it.
- **Upscaling outside the app:** upscaling now runs with Android's media processing allowance (Android 15 and up),
  so a long run of it no longer uses up the time Android gives downloads outside the app each day. Settings →
  Downloads → Upscaling → **Outside the app** shows how long a page takes with Garasu open and outside it, whether
  Android stopped the work (and why), and turns battery optimization off for Garasu if it's on.
- **Upscaling doesn't wait for the battery:** chapters downloaded before are upscaled in the background whenever
  there's something to do, plugged in or not, on low battery and with battery saver on. It still pauses while you
  scroll, and when the device gets hot enough to throttle hard.
- **Fixed: downloads that went on part-way finish upscaled:** a download that stopped (the app updated or closed, or
  the queue was paused) and went on later left the pages it already had as they were, and only upscaled new ones.
  Now it upscales those pages too as it goes on, and chapters already left that way are finished in the background.
- **A tidier queue on tablets:** on wide screens each download keeps its titles on the left and its bars in a
  column on the right, the same width on every row, with their counts lined up, instead of bars across the screen.
- **Downloads finish in order:** the NPU takes the first chapter in the queue's pages first, so chapters finish one
  after another instead of all creeping along together. Several still download at once.
- **The GPU beside the NPU, if it's faster:** downloads can also upscale pages on the GPU at the same time
  (Settings → Downloads → Upscaling → **Use the GPU too**). The Upscale test switches it on only where the two
  together give more pages: on some devices the GPU slows the NPU down more than it adds. It waits while you scroll,
  turns itself off if it ever closes the app, and its pages say **Upscaled · GPU · 32-bit**.
- **Two pages at once on the NPU, if it's faster:** the Upscale test (Real-ESRGAN on the NPU) now also times two
  pages at once, and the NPU and the GPU together, and downloads use whichever gives the most pages (two at once
  from 1.25 times as many). Settings → Downloads shows what it found.
- **Fixed: finished downloads ending in an error** (r119): the file noting each page's upscaling was counted as a
  page, so a chapter with every page downloaded and upscaled was taken as failed and stayed in the queue. Resume the
  queue and those chapters finish (their pages aren't downloaded or upscaled again).
- **Chapters upscaled all the way:** a page a download couldn't upscale (the NPU failed on it, or the app restarted
  mid-download) is now done in the background afterwards, and the chapter only counts as upscaled once every page
  is. Chapters downloaded before with such pages are found and finished too. A page that can't be upscaled at all
  says why in the reader's badge (animated, too large, or couldn't be read).
- **The page you're reading comes first:** a page on screen waiting to be upscaled takes the NPU from downloads and
  background work between tiles (within about half a second), instead of waiting for their whole page; the pages
  ahead come next. Each page's picture is also written after the NPU is handed on.
- **Blank areas skipped:** parts of a page in one flat colour (the white or black between panels) don't go through
  the model, which speeds up both models and downloads. The Upscale test says how many tiles it skipped.
- **Several chapters at once:** Settings → Downloads → **Chapters at once per source** (3 by default) downloads more
  than one chapter of a source at a time. Their pages share the NPU.
- **Upscaled badges:** the Downloads tab says which titles' chapters are upscaled ("Upscaled", or "3 of 6
  upscaled"), and a series' chapter list marks each upscaled chapter, or how far one being upscaled in the
  background has got.
- **A clearer download queue:** a chapter that's upscaled as it downloads has two bars of the same size, each with
  its icon and its own count: the download (an arrow) and the upscaling (a sparkle, in the second colour).
- **Older upscales, redone:** chapters an older version upscaled (with Anime4K, or before pages said where they were
  upscaled) say "Upscaled · older version". Their original pages were replaced, so Settings → Downloads →
  Upscaling → **Upscaled by an older version** downloads them again, to be upscaled with Real-ESRGAN on the NPU.
- **What's new after an update:** the first time Garasu opens after an update, this sheet lists what changed since
  you last looked. The update notification says "Garasu updated" with the release number, as About does.
- **16-bit pages, with a quick 8-bit stand-in:** pages are upscaled with the 16-bit Real-ESRGAN again. A page you
  jump or scroll to before it's ready (reading online) is first upscaled with the 8-bit one, three times as fast,
  and swapped for its 16-bit version once you stop scrolling; the pages after it are done in 16 bits. Both models
  stay loaded on the NPU, so going between them costs nothing. The reader's badge says which you're looking at:
  **Upscaled · NPU · 8-bit** or **16-bit**.
- **Upscaled chapters:** every downloaded chapter is redrawn at twice the resolution: as it downloads, just ahead of
  where you're reading for chapters read online, and in the background for chapters downloaded before (pausing
  while you scroll or when the device gets hot). Settings → Downloads → Upscaling.
- **Upscaled badge in the reader:** the page number capsule says whether the page you're on is upscaled, and where:
  **Upscaled · NPU** or **Upscaled · GPU**.
- **GPU fallback (optional):** Settings → Downloads → Upscaling → **Use the GPU when the NPU can't** upscales with
  the same Real-ESRGAN on the GPU where the NPU isn't supported or fails (off by default).
- **Fixed: soft pages while reading online.** Pages an older version upscaled were kept in a cache and shown again;
  each version now keeps its own.
- **Upscale test:** long-press a page and tap **Upscale** to compare the versions side by side, zoomed in, with
  their timings.
