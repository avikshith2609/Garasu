<div align="center">

<img width=200px height=200px src="./.github/readme-images/app-icon.png"/>

<h1 align="center">Garasu ガラス</h1>

A manga reader for Android with a Liquid Glass look and Tachimanga's layout.

[![Build Garasu](https://img.shields.io/github/actions/workflow/status/avikshith2609/Garasu/garasu_build.yml?branch=garasu&labelColor=27303D&label=Build)](https://github.com/avikshith2609/Garasu/actions/workflows/garasu_build.yml)
[![Latest release](https://img.shields.io/github/v/release/avikshith2609/Garasu?include_prereleases&labelColor=27303D&color=0D1117&label=Latest)](https://github.com/avikshith2609/Garasu/releases)
[![License: Apache-2.0](https://img.shields.io/github/license/avikshith2609/Garasu?labelColor=27303D&color=0877d2)](/LICENSE)

</div>

*Garasu* (ガラス) is Japanese for glass. It's a fork of [Komikku](https://github.com/komikku-app/komikku)
(itself based on Mihon and TachiyomiSY), so it keeps all of Komikku's sources, extensions, trackers and
features, and dresses them in Liquid Glass with the layout of the iOS reader Tachimanga.

## Download

**[Garasu.apk](https://github.com/avikshith2609/Garasu/releases/latest/download/Garasu.apk)** is always the
newest build, for every device. Each [release](https://github.com/avikshith2609/Garasu/releases) also has a
smaller `Garasu-r<number>-arm64-v8a.apk` for nearly every phone and tablet from the last years.

- Requires Android 8.0 or higher. The full Liquid Glass lens needs Android 13+; Android 12 gets frosted
  glass without the lens, and older versions plain translucent surfaces.
- Every release is signed with the same key, so each one installs over the last.
- Garasu is its own app (`app.garasu.beta`), so it installs alongside Komikku. Backups move between them
  (Komikku: *More → Data and storage → Create backup*, then restore it in Garasu).

## What Garasu adds

### Liquid Glass

- The same lens as [Prism Player](https://github.com/avikshith2609/NCP-Nuvio-Companion-Player-): what's behind
  the glass blurred, bent at the edges like thick glass, with a colour fringe, vibrancy and a bright rim.
- Glass top bars that the content scrolls under, glass sheets over a blurred app, round glass buttons and
  segmented controls. Every dialog blurs what's behind it (Android 12+).
- Panels, dialogs, sheets and menus are neutral glass greys, whatever the theme's colour.
- *More → Appearance → Liquid Glass* turns it off (plain translucent surfaces, lighter on older phones).

### Garasu theme

- The default theme: black, white and greys with a brownish slate accent (*More → Appearance → Theme*).
  Theme based on cover is off by default, so manga pages and the reader keep the same colours.
- The glass ガ (*ga*) tile is the app icon and the start-up screen; ガ is also the notification icon.

### Tachimanga's layout

- **Floating glass tab bar**, a pill, in Tachimanga's order: Library, Updates, History, Downloads, Browse,
  More. Slide a finger along it and a drop of glass follows. On tablets it's a compact capsule in the
  bottom-right corner.
- **Downloads tab**: the download queue, and what's on the device by title, with chapter counts and sizes,
  to open or delete.
- **Reading insights** (*More → Reading insights*): reading time for 7 days, 30 days, this year or all time,
  current and longest streaks, reading days, titles and chapters read, the last 12 weeks of activity, your
  most read series and a library overview.
- **More** in rounded groups with coloured icons, with the settings categories right there.
- **Upscaled pages**: pages are redrawn at twice the resolution with Real-ESRGAN (realesr-animevideov3) on the
  NPU of MediaTek chips LiteRT supports (420 px tiles, 8-bit weights and 16-bit values; a few seconds for a long
  page): as chapters download, and just ahead of where you're reading, so a page is ready before it comes into
  view and never changes on screen. Chapters downloaded before are done while charging. Where the NPU can't
  run, pages stay as they are, or with **Use the GPU when the NPU can't** on, the same network runs on the GPU
  (LiteRT's GPU accelerator). Settings → Downloads → Upscaling. **Upscale test**: long-press a page → Upscale shows
  part of it before and after, with Real-ESRGAN or Anime4K on the NPU or the GPU, and the time taken.
- **Zoom for long strips:** pick a zoom from 100% down to 30% in the reader settings, or pinch in (fingers
  together) to make the pages narrower. The zoom is kept for every series (one for portrait, one for
  landscape). The lock button at the bottom of the reader stops pinches and double taps from zooming;
  scrolling and taps work as usual.
- **Reader** controls float on glass: a round back button, the chapter on a compact capsule (tap for the
  chapter list), three round buttons at the bottom, and a see-through glass page slider between round
  previous/next buttons. On tablets the slider sits on the right-hand side.

Everything else is Komikku's: see its [feature list](https://github.com/komikku-app/komikku#features).

Found a bug or have an idea? [Open an issue](../../issues/new/choose): there's a form for each.

## Building

```bash
./gradlew assemblePreview    # the APKs land in app/build/outputs/apk/preview/
```

Every push runs [Build Garasu](.github/workflows/garasu_build.yml). Builds of `garasu` are published as a
release (with `RELEASE_NOTES.md` as its text); other branches keep the APKs as a build artifact. The branches:

- `garasu`: the app.
- `master`: Komikku as it was forked, to pull Komikku's updates from.

### Signing

Every release is signed with the same key, kept in the build's cache. [Keep the signing key](.github/workflows/keep-signing-key.yml)
uses it twice a week so GitHub never drops it, a build fails rather than sign with any other key, and each
build's summary shows the key's fingerprint. To sign with a key of your own instead, add these repository
secrets: `SIGNING_KEY` (the keystore, base64), `ALIAS`, `KEY_STORE_PASSWORD` and `KEY_PASSWORD`. (Changing the
key means uninstalling once.)

## Credits

- [Komikku](https://github.com/komikku-app/komikku), [Mihon](https://github.com/mihonapp/mihon) and
  [TachiyomiSY](https://github.com/jobobby04/TachiyomiSY), which Garasu is built on.
- [Tachimanga](https://apps.apple.com/app/tachimanga/id6447486175), whose layout Garasu follows (no code
  from it).
- The Liquid Glass lens is adapted from [Liquid Glass Android](https://github.com/QWEA0/liquid-glass-android)
  by pandadog (MIT licence), by way of Prism Player.
- The ガ in the icon is from Noto Sans CJK JP (SIL Open Font License).

### Disclaimer

The developer(s) of this application does not have any affiliation with the content providers available,
and this application hosts zero content.

## License

    Copyright 2015 Javier Tomás

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.

The upscale test uses [ncnn](https://github.com/Tencent/ncnn) (BSD) and [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN)'s
anime video model (BSD): see `app/src/main/cpp/NOTICE.md`.
