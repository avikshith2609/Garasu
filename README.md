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

Get the newest build from [Releases](https://github.com/avikshith2609/Garasu/releases): for most phones and
tablets, `Garasu-r<number>-arm64-v8a.apk` (or the universal APK).

- Requires Android 8.0 or higher. The full Liquid Glass lens needs Android 13+; Android 12 gets frosted
  glass without the lens, and older versions plain translucent surfaces.
- Garasu is its own app (`app.garasu.beta`), so it installs alongside Komikku. Backups move between them
  (Komikku: *More → Data and storage → Create backup*, then restore it in Garasu).

## What Garasu adds

### Liquid Glass

- The same lens as [Prism Player](https://github.com/avikshith2609/NCP-Nuvio-Companion-Player-): what's behind
  the glass blurred, bent at the edges like thick glass, with a colour fringe, vibrancy and a bright rim.
- Glass top bars that the content scrolls under, glass sheets over a blurred app, round glass buttons and
  segmented controls.
- *More → Appearance → Liquid Glass* turns it off (plain translucent surfaces, lighter on older phones).

### Tachimanga's layout

- **Floating glass tab bar** in Tachimanga's order: Library, Updates, History, Downloads, Browse, More.
  Slide a finger along it and a drop of glass follows. On tablets it's a vertical capsule on the right.
- **Downloads tab**: the download queue, and what's on the device by title, with chapter counts and sizes,
  to open or delete.
- **Reading insights** (*More → Reading insights*): reading time for 7 days, 30 days, this year or all time,
  current and longest streaks, reading days, titles and chapters read, the last 12 weeks of activity, your
  most read series and a library overview.
- **More** in rounded groups with coloured icons, with the settings categories right there.
- **Reader** controls float on glass: a round back button, the chapter on a capsule, the page slider between
  round previous/next buttons. On tablets the slider sits on the right-hand side.

### AI sharpening

- *Reader settings → Custom filter → AI sharpening*, for downloaded (and local) chapters. Each chapter is sharpened
  ahead of time: right after it downloads, or when you open it (a progress screen, with *Read now* to skip), and the
  next chapter while you read. Nothing is sharpened or swapped while you scroll; background work pauses while the
  reader scrolls. Chapters read online aren't sharpened.
- Real-CUGAN 2x (conservative) doubles the resolution; Anime4K sharpens the lines at the same size. *Keep original
  colors* (on by default) takes only the brightness from the AI, so colours can't shift.
- Every sharpened page is checked against the original; a broken one is thrown away (the original shows), and
  Real-CUGAN moves to a safer GPU set-up (FP32, then plain ncnn) for GPUs that give broken pages with the fastest.
- Sharpened pages are kept on the device, up to 1, 3 (default) or 10 GB; the settings show how the last chapter went
  and can delete them.
- *Processor* (Real-CUGAN, MediaTek devices on Android 12+): **GPU** (default) or **NPU (experimental)**, which runs
  the model on MediaTek's AI processor through Google's LiteRT: cooler and lighter on the battery. The first page
  takes a while, as the model is prepared for the device (kept afterwards). If the NPU can't run the whole model,
  pages stay as they are and the setting says why.
- Needs an arm64 device (the arm64-v8a or universal APK).

Everything else is Komikku's: see its [feature list](https://github.com/komikku-app/komikku#features).

## Building

```bash
./gradlew assemblePreview    # the APKs land in app/build/outputs/apk/preview/
```

Every push runs [Build Garasu](.github/workflows/garasu_build.yml), which builds the APKs and publishes them as
a release. The branches:

- `garasu`: the app.
- `master`: Komikku as it was forked, to pull Komikku's updates from.

### Signing

The CI signs builds with a key it keeps in its cache, so each build installs over the last one. GitHub drops
caches unused for 7 days, which would change the key (and need an uninstall). To sign with a permanent key,
add these repository secrets: `SIGNING_KEY` (the keystore, base64), `ALIAS`, `KEY_STORE_PASSWORD` and
`KEY_PASSWORD`. The build uses them when they're there.

## Credits

- [Komikku](https://github.com/komikku-app/komikku), [Mihon](https://github.com/mihonapp/mihon) and
  [TachiyomiSY](https://github.com/jobobby04/TachiyomiSY), which Garasu is built on.
- [Tachimanga](https://apps.apple.com/app/tachimanga/id6447486175), whose layout Garasu follows (no code
  from it).
- The Liquid Glass lens is adapted from [Liquid Glass Android](https://github.com/QWEA0/liquid-glass-android)
  by pandadog (MIT licence), by way of Prism Player.
- The ガ in the icon is from Noto Sans CJK JP (SIL Open Font License).
- The AI sharpening is from [Mihon Upscale](https://github.com/HaoweiLi97/mihon_img_upscale) (Apache 2.0), with
  [ncnn](https://github.com/Tencent/ncnn) (BSD), [Real-CUGAN](https://github.com/bilibili/ailab/tree/main/Real-CUGAN)
  (MIT), [Anime4K](https://github.com/bloc97/Anime4K) (MIT) and, for the NPU,
  [LiteRT](https://github.com/google-ai-edge/LiteRT) (Apache 2.0): see `app/src/main/cpp/NOTICE.md`.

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
