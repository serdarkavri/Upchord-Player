# Changelog

Notable changes to UpChord. The GitHub Releases page carries the same notes for
each published APK.

## Unreleased

### Changed

- **A new app icon and logo.** The mark is now three nested U arches in white on
  the same red gradient. It replaces the old wordmark everywhere the app draws
  it: the launcher icon in every style, the themed and notification icons, the
  Home heading, the Mixes tiles, the Top Picks corners, the Replay cards and
  stories, and the welcome page. Because the new mark is nearly square where the
  old one was wide, those places were resized to match.
- **The YouTube extraction library is updated.** InnerTubeX moves from 0.7.0 to
  0.13.2, five months of fixes to the client catalogue, the signature solver, PoToken
  handling and SABR, which is the transport YouTube's web player uses. Nothing in
  the app asks for SABR yet; this only brings the library, and the Ktor and
  serialization versions it needs, up to date.
- **Convert to audio on a Videos tab video keeps its own sound.** It used to
  search YouTube Music for a song by the video's title, which for an ordinary
  video found nothing or a stranger's song. Now the picture is dropped and the
  video's thumbnail is shown as its cover, with the sound carrying on
  uninterrupted. Convert to video brings the picture back. Music videos found
  through Search still switch to their song as before.

### Fixed

- **Videos from the Videos tab start sooner.** They went through everything a
  song does before playing: offered by title to every source ranked above
  YouTube and raced against them, and, with "Prefer music-only version" on,
  held for up to 15 s while YouTube Music was searched for a song an ordinary
  video does not have. They now play straight from YouTube. The picture is
  also looked up the moment a video is tapped, alongside its audio, instead of
  only after the audio has started. With "Prefer music-only version" on, these
  videos now show their picture too.
- **Convert to video no longer sits for up to a minute.** Switching a song to
  its music video, when YouTube does not pair the two officially, measures how
  the two recordings line up. That wait was allowed 20 s to fetch and 30 s to
  measure, with only a sheen on the bar to show for it. It is now capped at
  6 s and 8 s, after which the video opens with no shift, and a "Preparing the
  video…" notice shows while it works.

### Added

- **Local files are loudness-normalised from their own tags.** A FLAC, MP3, M4A,
  Ogg Vorbis or Opus carrying ReplayGain (or R128) is read once, off the audio
  thread, and the existing normalization switch now applies it. The track
  figure is used by default; "Use album gain" switches to album figures where
  the file has them, falling back to track gain, and resolved values are cached
  across restarts. YouTube's own figure still wins when a track has one, and a
  file with no tag is left untouched.
- **The limiter now catches inter-sample peaks.** A 4× cubic reconstruction
  looks between samples instead of only at them, so a full-scale master whose
  true peak lands in the gap can no longer clip in a DAC's reconstruction
  filter. It costs a few multiplies per sample and adds no latency.
- **The equaliser can remember a curve per output.** Settings → Equalizer has
  "Remember for this output": each speaker, headset or DAC is keyed by its kind
  and product name, so the same device gets its curve back after reconnecting.
- **AutoEq profiles can be imported.** A ParametricEQ or GraphicEQ text file is
  parsed into up to ten extra filters and shown against the equaliser's own
  curve. The profile is tagged with the output it was imported for, so a
  headphone correction is not applied to the phone speaker.
- **The vocal-clash separation now dips the presence band.** On top of the
  complementary low-pass and high-pass, the leaving track's 2 kHz band is taken
  down by up to 6 dB while both tracks have vocals. The amount comes from the
  open-unmix vocal mask the transition planner already measures.
- **TV Spatial Audio actually reaches the session.** The Virtualizer was written
  but never attached; it now follows `AudioSessionId` and is released with the
  activity.
- **WavPack and Monkey's Audio (APE) files play.** New Media3 extractors hand
  FFmpeg whole WavPack blocks and APE frames, and the FFmpeg decoder set gains
  both codecs. APE 3.98 and later is supported; seeking is offered from each
  container's own frame table.
- **DSD can reach a DAC as DoP.** With bit-perfect output on, "Native DSD (DoP)"
  packs the raw 1-bit stream into 24-bit DoP frames at one sixteenth the DSD
  rate instead of decimating it to PCM. If the output cannot carry it exactly,
  playback refuses rather than sending DoP bytes to an ordinary sink.
- **Optional high-quality resampling.** On the phone and wired outputs,
  UpChord can resample to the output's own rate with its Kaiser-windowed sinc
  kernel instead of leaving it to AudioFlinger. Off by default, and not used
  while a crossfade or Automix is configured.

- **Material 3 Expressive+.** With the Expressive look on, a second switch carries
  it past the pages: the player gets a plain tonal page, the cover as a rounded
  card, a wavy seek bar in the accent that waves while the music plays, and
  Expressive transport buttons whose play button turns from a circle into a
  rounded square as it plays. The tab bar gets Material's pill indicator, the mini
  player a solid accent card, and switches Material's own style. Liquid glass
  stands down while it is on.
- **Material 3 Expressive look.** Settings → Appearance has a new "Material 3
  Expressive" switch. It turns on rounder shapes and tonal surfaces, and lets you pick
  the background colour (black, graphite, plum, navy, forest, cream or white) and the
  accent colour that buttons, toggles and highlights are drawn in. On Android 12 and
  later the accent can follow the wallpaper. A background you pick decides by itself
  whether the app is drawn light or dark, so text and status-bar icons stay readable.
- **Tracks YouTube only serves over SABR now play.** When no client hands out a
  plain stream URL, the resolver asks for a SABR session before it falls back to the
  slow page scrape, and a new data source reads the session's bytes for the
  player. SABR is the protocol YouTube's own web player streams with; more clients
  are being moved onto it, and a track they would only offer that way used to sit on
  "Loading lossless" until the scrape gave up. Tracks that already resolve to a URL
  are untouched.
- **Your own Jellyfin or Navidrome server as a source.** Settings → Sources has
  a new "Add Jellyfin or Navidrome" row: type the server's address, username
  and password, and UpChord finds out which kind it is and signs in. Navidrome
  and any other server speaking the Subsonic API are supported. The server sits
  in the source list with your addons, so with Lossless chosen, a song queued
  from anywhere — YouTube, a Spotify search, a playlist — plays from your
  server when it holds that song, FLAC included. Its songs also appear under
  Addons in Search. Jellyfin keeps only the access token it issues; a Subsonic
  server needs the password itself to sign each request, which is kept in the
  same encrypted store as the rest of the source list.
- **Spotify in Search.** A fourth source next to YouTube, Library and Addons
  searches Spotify's catalogue with your Spotify sign-in. Each row carries a
  small Spotify mark and is matched to its YouTube Music song, which is what
  plays; a lossless source, if you have one set up, can upgrade it as with
  any other song. No audio comes from Spotify.
- **A Videos tab** between Library and Search. It lists videos from all of
  YouTube, not only music videos: a row of subjects (trending, music, gaming,
  news, sports, podcasts) to start from, and a search field in the bar for
  anything else. Tapping a video plays it with the rest of the list behind it.
  The list loads more as you scroll. It asks YouTube anonymously, with no
  account, and the rows have the same menu as any other song: queue, save,
  hide, share.
- **SponsorBlock for music videos** (Settings › Content Preferences, off by
  default). A music video playing its own audio skips the spans the
  SponsorBlock community marked as not music: intros, skits, outros, sponsor
  reads. The lookup sends only the first four hex digits of the video id's
  SHA-256, so the service never learns which video is playing. Songs, addon
  copies and local files are never skipped, since segments are drawn on the
  video's own timeline.
- **Edit song info for files on the device.** A local file's menu has Edit
  song info for its title, artist and album. Corrections are kept in UpChord
  and shown everywhere the app lists the file; the file itself is never
  written, so nothing can be damaged and Reset undoes it.
- **Crash reports** (Settings › Miscellaneous). A crash writes a report to the
  app's private storage: build, device, stack trace and the last 200 lines of
  the track log, with tokens and signed URLs redacted. Nothing is sent; tapping
  the row shares the newest report through the share sheet. The newest five
  are kept, and they are left out of backups.

- **Picture-in-Picture for music videos.** Going home while a music video
  plays with its picture opens a floating window with the video alone;
  expanding it returns to the app as it was left. Android 12+ enters on its
  own; Android 8–11 enter on the home gesture. A paused video, a song, or a
  video shown as artwork under Prefer music-only leaves the ordinary way.
- **Launcher shortcuts.** Long-pressing the app icon offers Continue playing,
  Search, Library and Downloads.
- **Hide songs and artists from recommendations.** A song's menu offers
  "Don't recommend this song" and "Don't recommend this artist". Hidden
  entries are left out of AutoPlay, stations and the Home feed, and still play
  when picked by hand. Settings › Content Preferences lists them for undoing.
- **Download format** (Settings › Downloads). Finished downloads can be
  converted to M4A (AAC, through Media3 Transformer) or MP3 (192 kbps, through
  the pure-Java LAME port jump3r). MP3s get an ID3v2.3 tag with title,
  artist, album, lyrics and cover. A failed conversion keeps the original,
  and a hi-res source above 48 kHz is not converted to MP3.

## 2.0.6

### Changed

- **Replay genres come from MusicBrainz.** The genre chart asked Last.fm,
  which needs an API key that release builds do not have, so the chart never
  appeared. It now reads the artist's tags from a MusicBrainz search, which
  needs no key. As before, only the artist's name is sent.
- **Last.fm sign-in is only offered when the build has a Last.fm API key.**
  Without one the sign-in could not work. An account that is already signed in
  keeps its row so it can sign out. ListenBrainz is unaffected.

## 2.0.5

### Changed

- **Automix models come from UpChord's own release.** The app downloads the
  two ONNX models from this repository's `automix-models-v1` release instead
  of upstream's latest release. The files and their checksums are unchanged,
  so installs that already have them download nothing.

## 2.0.4

### Removed

- **Listen Together.** The party feature is gone from the phone, TV, web and
  desktop apps, with its settings row, invite links, QR codes, the party
  server address build setting and the onboarding nickname page. UpChord runs
  no party server, and release builds were talking to upstream's.
- **Open-app presence ping.** The phone, desktop and web apps no longer post
  an "app is open" ping for upstream's live listener count.
- **The Go party server** under `backend/` and its deploy workflow, which
  failed on every push for want of deploy secrets.

## 2.0.0

First release under the UpChord name.

### Renamed

- Product name is UpChord everywhere it is shown: app label, notification
  titles, widget labels, settings copy, TV and Wear OS labels, README, desktop
  product name, web package names.
- Android application id is `com.serdarkavri.upchord` (dev flavor
  `com.serdarkavri.upchord.dev`, TV `com.serdarkavri.upchord.tv`). Kotlin
  packages, JNI symbol names, ProGuard rules and the Wear OS protocol package
  moved with it.
- Gradle root project is `UpChord`; version properties are
  `upchordVersionCode`, `upchordVersionName` and `upchordBetaSuffix`.
- Web workspace packages are `@upchord/*`; the Electron app id is
  `in.upchord.desktop`.
- Backup files are written with the `upchord` app tag and named
  `upchord-backup-<date>.json`. Backups written before the rename (`bitchord`
  tag) still import.

### Added

- **Backup schema 2.** A backup now carries account playlists, Local Music
  folder playlists and the current queue, in addition to settings and listening
  history. Rows are copied whole so order and local-file URIs survive. A schema
  1 file still imports and leaves the library on the device untouched.
- **CI release pipeline.** Every push to `main` builds a signed prod APK and
  publishes it, with generated release notes, to GitHub Releases. The version
  code increases with the workflow run number.
- `LocalPlaylistStore.replaceAll` and `OfflinePlaylists.replaceAll` for restore.
- `BackupSongTest` covering the playlist and queue row round trip.

### Kept deliberately

- C++ namespaces `bitchord::*` and the native copyright headers, which record
  upstream attribution and are not user-visible.
- Internal preference file names (`bitchord_settings`, `bitchord_last_played`,
  and so on). Renaming them would silently drop every existing user's settings.
- Hostnames `bitchord.in`, `bitchord-8bw.pages.dev` and the party server
  deployment, which are live infrastructure.
- The Automix model download URL, which still points at the upstream release
  that hosts the ONNX models.

### Upgrade notes

The application id changed, so this installs as a new app. Android does not
migrate data between different application ids. Export a backup from the old
build first, then import it in UpChord.
