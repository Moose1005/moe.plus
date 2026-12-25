# Moe+

A self-changing live wallpaper for Android. Moe+ swaps the wallpaper while the
screen is off. A new image waits at every unlock.

Moe+ is a fork of [WallpaperMoe](https://github.com/LeeeeT/WallpaperMoe) by
LeeeeT. The fork adds motion wallpapers (MP4/GIF). It keeps the light,
event-driven engine of the original.

## Status

1.0 is in development. The base is upstream v2.1.0.

## Motion design (1.0 target)

- Hardware decode only: MediaCodec to HardwareBuffer to the existing
  RenderNode pipeline. Brightness, contrast, blur, and crossfades still apply.
- Poster-first swaps: every motion asset carries a still poster frame. The
  screen-off swap stays instant. The poster fades into motion at unlock.
- Per-screen motion: each screen is still or animated, independently. All four
  lock/home combinations work. Each screen keeps its own source.
- Fold-aware: a fold or unfold re-crops to the new surface and re-enters
  through the poster. No black flash.
- Loop treatment: the prepare stage can crossfade the loop seam. Ping-pong
  playback is a per-source option.
- The lightweight contract: 0 fps when idle, screen off, or hidden. Heavy work
  runs once at prepare time under WorkManager constraints. Playback stops the
  instant the wallpaper is not visible.

## Features (from upstream)

- Sources: Wallhaven, pixiv, Unsplash, Nekos.best, Pandora, device folders,
  favorites, Save for later, and Combine (mix sources randomly, in turn, or as
  fallbacks).
- Separate home and lock screen settings: source, change frequency,
  brightness, contrast, blur, parallax.
- Prefetch of the next wallpapers. History of the last 20. Reorderable
  favorites. Swipe/zoom viewer. Quick Settings tile. Material You colors from
  the wallpaper. Backup and restore.
- No ads, no analytics, no tracking. Your collection stays on your device.

## Build

JDK 21 and the Android SDK (compileSdk 37). Then:

```bash
./gradlew :app:assembleDebug
```

## License

MPL-2.0 (see LICENSE). Upstream code was received under the MIT License and
remains available under those terms (see NOTICE).
