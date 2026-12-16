# UpChord rename and CI releases

This document records what the rename changed, what it deliberately left alone,
and how a release is produced. It complements `CHANGELOG.md`, which is written
for users.

## Scope of the rename

| Area | Before | After |
|---|---|---|
| Android application id | `com.music.bitchord` | `com.serdarkavri.upchord` |
| Dev flavor id | `com.dev.bitchord` | `com.serdarkavri.upchord.dev` |
| TV id | `com.music.bitchord.tv` | `com.serdarkavri.upchord.tv` |
| Kotlin packages | `com.music.bitchord.*` | `com.serdarkavri.upchord.*` |
| JNI symbols | `Java_com_music_bitchord_*` | `Java_com_serdarkavri_upchord_*` |
| Gradle root project | `BitChord` | `UpChord` |
| Version properties | `bitchordVersion*` | `upchordVersion*` |
| Web packages | `@bitchord/*` | `@upchord/*` |
| Electron app id | `in.bitchord.desktop` | `in.upchord.desktop` |
| Backup tag | `bitchord` | `upchord` (old tag still accepted) |
| Native libraries | `libbitchord_*.so` | `libupchord_*.so` |
| C++ namespaces | `bitchord::*` | `upchord::*` |
| String resource keys | `*_bitchord*` | `*_upchord*` |
| Gradle properties | `bitchord.bundleWear`, `bitchord.wearDebuggable` | `upchord.bundleWear`, `upchord.wearDebuggable` |
| Baseline profile rules | `com/music/bitchord/**` | `com/serdarkavri/upchord/**` |

The Kotlin source trees were moved with `git mv` so history follows the files.
Every text reference to the old package, JNI prefix and Gradle property name was
rewritten in the same change.

The second group (native libraries through baseline profile) was renamed in a
later pass. None of those names is stored on a device or sent to another party.
The baseline profile still named the pre-rename package, so it matched none of
the app's classes until that pass.

## What was not renamed, and why

- **Stored and exchanged identifiers.** These keep `bitchord` because a
  rename would lose data or break a peer:
  - the `bitchord://watch` and `bitchord://source` track URIs saved in the
    library, downloads and queue snapshots;
  - the addon manifest field `bitchordAuth`, the `bitchord-addon-proof/v1`
    signing context and the `x-bitchord-*` headers, which addons and the auth
    server already implement;
  - Wear OS capability names (`bitchord_phone`, `bitchord_watch`), Data Layer
    paths (`/bitchord/...`) and the `bitchord-wear` scheme;
  - the `BITCHORD_LYRICS` tag written into downloaded files;
  - Android Keystore aliases and encrypted preference files: the file name is
    part of the encryption's associated data, so a renamed file cannot be read.
- **Native copyright headers.** They attribute the original adaptation and must
  stay intact under the GPL.
- **Internal preference file names.** `bitchord_settings`,
  `bitchord_last_played`, `bitchord_local_playlists` and
  `bitchord_offline_playlists` hold existing users' data. Renaming a preference
  file is indistinguishable from deleting it.
- **Hostnames and deployment.** `bitchord.in`, `bitchord-8bw.pages.dev` and the
  `BITCHORD_SITE_ORIGINS` build variable are live infrastructure. They can move
  later, with redirects and a deploy.
- **Automix model URL.** It pointed at the upstream repository's releases
  until 2026-12-13. The app now downloads the ONNX models from this
  repository's `automix-models-v1` release.

## Signing

A new release key was generated for UpChord because the application id changed;
the old key signed a different package and cannot be reused meaningfully.

- The keystore is PKCS#12 (`upchord-release.p12`), alias `upchord`.
- It lives outside the repository. The private copy used to create it is at
  `~/.config/upchord/` on the maintainer machine.
- GitHub Actions reads it from the `KEYSTORE_BASE64` secret, with
  `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.
- `app/build.gradle.kts` sets `storeType` from the keystore extension, because a
  PKCS#12 file named `.jks` is rejected as an invalid JKS.

Back up the keystore and passwords. Losing them means no future build can
update an installed UpChord without an uninstall.

## Release workflow

`.github/workflows/release-apk.yml` runs on every push to `main` and can be run
manually.

1. Checks out the repository with full history (generated notes need it).
2. Writes `local.properties` from optional secrets.
3. Decodes the keystore and writes `keystore.properties`.
4. Computes `versionCode = 44 + run_number`, `versionName = 2.0.<run_number>`,
   tag `v2.0.<run_number>`.
5. Runs `./gradlew assembleProdRelease` with both version properties.
6. Copies the universal APK to `UpChord-<version>.apk`.
7. Creates or updates the GitHub release, attaching the APK and generated
   release notes.

`versionCode` must increase for every published build. The run number does that
without a manual bump. Do not reuse a tag for a different APK.

The existing `android.yml` workflow builds the same `assembleProdRelease`
and uploads phone, TV and watch artifacts. It uses the same PKCS#12 keystore,
so both workflows sign with one key. It runs only when started by hand, since
`release-apk.yml` already builds the phone APK on every push to `main`.

## Backup schema 2

`data/stats/Backup.kt` moved from schema 1 to schema 2.

New fields:

- `playlists`: account playlists made on this device.
- `offlinePlaylists`: playlists of files in the Local Music folder.
- `queue`: the bounded queue snapshot, with index and position.

Rules:

- The new fields are nullable. `null` means the file predates schema 2 and says
  nothing about the library, so an import leaves the device's library alone.
- An empty list is a real empty library and replaces the device's library.
- Playlist and queue rows are copied whole (`BackupSong`), not as ids. Order,
  local file URIs and queue metadata survive.
- Importing a queue writes the restart snapshot only. It does not start
  playback; the service reads it on the next cold start, the same path a
  process death takes.
- A schema 1 build refuses a schema 2 file. This is the existing policy: a
  newer file is refused whole rather than partially read.

Drive backup (`DriveBackup`, `ReplaySync`) still carries settings and listening
months. Library sync through Drive is the next step of this work.

## Verification

Local builds need JDK 17 and the Android SDK. CI is the source of truth:

```bash
gh run list --repo serdarkavri/UpChord --limit 5
gh run watch --repo serdarkavri/UpChord
```

The `Check` workflow runs `testDevDebugUnitTest` and `assembleDevDebug`. The
`Release APK` workflow publishes the signed prod APK.
