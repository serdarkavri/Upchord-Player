<div align="center">

<br/>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="Logo.png" />
  <img src="app/src/main/ic_launcher-playstore.png" alt="UpChord" width="160" />
</picture>

# UpChord

### Rediscover your music — an ad-free, open-source YouTube Music client for Android

<br/>

[![Latest release](https://img.shields.io/github/v/release/serdarkavri/UpChord?style=for-the-badge&labelColor=0d1117)](https://github.com/serdarkavri/UpChord/releases)
[![License](https://img.shields.io/github/license/serdarkavri/UpChord?style=for-the-badge&labelColor=0d1117)](https://github.com/serdarkavri/UpChord/blob/main/LICENSE)
[![Downloads](https://img.shields.io/github/downloads/serdarkavri/UpChord/total?style=for-the-badge&labelColor=0d1117)](https://github.com/serdarkavri/UpChord/releases)

<br/>

[**Download**](#download) · [**Features**](#features) · [**Under the hood**](#under-the-hood) · [**Contributing**](#contributing) · [**Credits**](#credits) · [**Disclaimer**](#disclaimer)

<br/>

<img src="Banner.png" alt="UpChord on Android: home, now playing, moods and library" width="100%" />

</div>

> [!IMPORTANT]
> UpChord is not affiliated with, endorsed by, or connected to YouTube or Google in any way. Use it at your own discretion.

---

## What is UpChord?

UpChord plays YouTube Music on Android without ads, and goes further than a plain client: it can
pull a lossless copy of the same song from a source you add, play it bit-perfect to a USB DAC,
mix tracks into each other like a DJ, and keep everything working offline. It is free software
under the GPLv3, built with Kotlin, Jetpack Compose and Media3.

---

<h2><a id="features"></a>Features</h2>

<table>
  <tr>
    <td width="50%" valign="top">

#### Listening
- **Search, browse and play** anything on YouTube Music, signed in or not.
- **Lossless when it exists** — FLAC/ALAC from an addon or module source, with YouTube Music
  as the fallback. A better copy found after the song has started is swapped in mid-song.
- **Gapless playback and true crossfade**, adjustable from 0 to 12 seconds.
- **Automix [Beta]** — DJ-style transitions with beat matching and tempo stretching.
- **Music videos** — play the video over the audio, with Picture-in-Picture and
  SponsorBlock skipping intros, skits and outros.
- **Videos tab** — search and play any YouTube video, not only music.
- **Offline downloads** with embedded metadata, plus your **local library** on the phone.
- **Replay** — your top songs, artists, albums and genres of the month and the year, as stories.

#### Sources
- **Your own servers** — Jellyfin and Navidrome (and any Subsonic server) as sources, played in
  their original quality.
- **SMB network shares** — stream your music folder straight from a NAS.
- **Spotify** — search its catalogue, or connect your account for your playlists and Liked
  Songs; each track plays through its YouTube Music match.
- **Pluggable addon sources** — add, test and health-check HTTP addons.

    </td>
    <td width="50%" valign="top">

#### Sound
- **Bit-perfect USB output** — lossless tracks reach a USB DAC unchanged, at each track's own
  sample rate and bit depth.
- **Native DSD (DoP)** — with direct USB output on, DSF/DFF can reach a DoP-capable DAC as raw
  1-bit DSD instead of decimated PCM.
- **Dolby Atmos** playback where the device has the decoders, and **DSD** (DSF/DFF) files.
- **APE and WavPack** files play through the bundled FFmpeg decoder alongside FLAC, ALAC and the
  rest.
- **ReplayGain / R128** — local files are levelled from their own tags: FLAC, MP3, M4A, Ogg
  Vorbis and Opus, with a track/album switch and a cache that survives restarts. YouTube's
  loudness figure still takes priority.
- **Equalizer, spatial audio and loudness normalization** in the app's own audio chain, with
  per-output EQ profiles and **AutoEq ParametricEQ/GraphicEQ** import.
- **True-peak limiting** — the chain's limiter reconstructs inter-sample peaks at 4× so a
  full-scale master cannot clip in the DAC's reconstruction filter.
- **Optional high-quality resampling** to the phone's own output rate, and a **TV spatializer**
  that actually attaches to the playback session.
- **Per-network quality** — separate ceilings for Wi-Fi and mobile data.
- **Stats for nerds** — codec, bit depth, sample rate and source on the now-playing screen.

#### Experience
- **Word-synced lyrics** from ten providers, with Apple-style animation.
- **Animated album canvas** and **artwork-driven theming** with frosted-glass bars.
- **Android Auto**, home-screen **widgets**, **Wear OS** remote and backups.
- **Discord Rich Presence** and scrobbling to **Last.fm** and **ListenBrainz**.
- **Sleep timer**, playback speed (0.5×–2.0×) and skip silence.
- **20 languages**, including English, Türkçe, Deutsch, Español, Français, 日本語 and 한국어.

    </td>
  </tr>
</table>

---

<h2><a id="download"></a>Download</h2>

<a href="https://github.com/serdarkavri/UpChord/releases" target="_blank" rel="noopener noreferrer"><img src="https://cdn.jsdelivr.net/gh/JMcrafter26/badges@main/src/assets/supported/android/cozy.svg" alt="Download for Android" height="55"/></a>

Grab the latest signed APK from the [Releases](https://github.com/serdarkavri/UpChord/releases)
page. Every change merged into `main` publishes a new release. UpChord needs Android 8.0
(API 26) or newer. Sideloading requires allowing "Install unknown apps" for whichever app you
download it with.

---

<h2><a id="under-the-hood"></a>Under the hood</h2>

| Layer | What it uses |
|---|---|
| UI | Jetpack Compose, Material 3, Haze for the glass effect |
| Playback | Media3 / ExoPlayer in a foreground media session, with crossfade, Automix and the audio effects in its processor chain |
| YouTube | [InnerTubeX](https://github.com/MetrolistGroup/innertubex) for stream resolution, including SABR streaming, with NewPipe Extractor as the fallback |
| Native | C++ through the NDK for track analysis, DSD decoding and the bit-perfect USB path |
| Shared code | Kotlin Multiplatform modules (`shared`, `sharedUi`) for the data layer and the now-playing UI |

Build a debug APK from the repository root with the Gradle wrapper:

```bash
./gradlew assembleDevDebug           # phone dev APK
./gradlew testDevDebugUnitTest       # unit tests, as CI runs them
```

You need JDK 17 and the Android SDK (compile SDK 37, NDK and CMake for the native code).

---

<h2><a id="contributing"></a>Contributing</h2>

Contributions are welcome. Read the [Contributing Guide](CONTRIBUTING.md) before you open a pull
request; the [Maintainers](MAINTAINERS.md) and [Additional Docs](ADDITIONAL.md) pages cover the
rest. Report security issues as described in [SECURITY.md](SECURITY.md).

### Thanks to all contributors ❤

<a href="https://github.com/serdarkavri/UpChord/graphs/contributors">
  <img src="https://raw.githubusercontent.com/serdarkavri/UpChord/contributors/contributors.svg" />
</a>

---

<h2><a id="credits"></a>Credits</h2>

UpChord is a fork of [BitChord](https://github.com/kushagrasinghx/BitChord) by Kushagra Singh and
its contributors, and stays under the same GPLv3 license.

- Stream resolution: [InnerTubeX](https://github.com/MetrolistGroup/innertubex) and
  [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor).
- Lyrics animation: [binimum](https://github.com/binimum/am-lyrics).
- Lyrics providers: [lrc.red](https://lrc.red), [BiniLyrics](https://github.com/binimum),
  [BetterLyrics](https://github.com/better-lyrics/better-lyrics),
  [LyricsPlus](https://github.com/ibratabian17/YouLyPlus),
  [SimpMusic](https://github.com/maxrave-dev/SimpMusic), [Unison](https://unison.boidu.dev),
  [Megalobiz](https://www.megalobiz.com), [KuGou](https://www.kugou.com),
  [LRCLIB](https://lrclib.net) and [Genius](https://genius.com).
- Bit-perfect USB output reference: [Mornye](https://github.com/mornyeapp/Mornye).

---

<h2><a id="disclaimer"></a>Disclaimer & legal notice</h2>

UpChord is an independent, community-driven third-party audio player and client. It is **not**
associated with Google LLC, YouTube Music, Spotify, Deezer, Telegram, or any of their parent
companies.

* **No media hosting:** UpChord does not host, upload, or store copyrighted music files. It
  plays from local storage, from servers you configure, or streams directly from public or
  user-authenticated APIs.
* **Personal use:** This software is made for personal, research and educational use. You are
  responsible for making sure your use follows your local copyright laws and the terms of the
  services you connect to.
* **No guarantees:** UpChord aims for a clean listening experience but does not guarantee that
  it will keep working against changes made by third-party platforms.
* **Copyleft:** UpChord is free software under the GPLv3. Anyone may sell or redistribute
  copies, but every distribution must come with the Corresponding Source under the same license.

---

<h2><a id="license"></a>License</h2>

UpChord is licensed under the **GNU General Public License v3.0 (GPLv3)**. See the
[LICENSE](LICENSE) file for details.
