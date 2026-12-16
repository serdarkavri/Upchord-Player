# Memory.md — UpChord Player project memory

## v1.0.0 — UpChord Player (Sadece Yerel Müzik & Video Oynatıcı Sürümü)
- **YouTube & YouTube Music Desteği Kaldırıldı**: Ana Sayfa, Keşfet, Radyo sekmeleri, YouTube hesap girişi/onboarding ekranı, YouTube arama/öneri akışları, Spotify ve eklenti kaynakları devre dışı bırakıldı.
- **Sadece Yerel Müzik & Video Oynatıcı**:
  - Alt gezinme çubuğu yalnızca **Kitaplık (Yerel Müzikler & Çalma Listeleri)**, **Videolar (Cihaz Videoları)** ve **Ara (Yerel Müzik + Video Arama)** sekmelerinden oluşur.
  - `LocalMediaRepository.getLocalVideos` ile cihazdaki tüm videolar `MediaStore.Video.Media` üzerinden taranır (`READ_MEDIA_VIDEO` izni eklendi); klasör filtreleri, çözünürlük etiketi, süre rozeti ve 16:9 donanım hızlandırmalı önizleme kartlarıyla listelenir.
  - `MusicVideoEngine` yerel `content://` video dosyalarını doğrudan oynatır; ses akışı Rust DSP / Ekolayzer / Uzamsal Ses / Bit-Perfect USB DAC / Dinamik Ada desteğiyle senkron çalışır.
- **Bağımsız Paket & Telegramsız Release CI**: Paket adı `com.serdarkavri.upchord.player`, uygulama adı `UpChord Player` yapıldı (UpChord ile yan yana kurulabilir). `telegram-announce.yml` ve `release-apk.yml` içindeki Telegram bildirimi tamamen kaldırıldı; `KEYSTORE_BASE64` tanımlı olmasa bile otomatik imzalı Release APK üretip GitHub Releases'a yayınlar.

## v2.0.91 — Dinamik Ada Kapanışta Sola Sıçrama (Resize Jump) Düzeltmesi
- **Dinamik Ada (`DynamicIsland.kt`, `IslandPill.kt`)**: Açık Dinamik Ada kapanırken tek pencerenin genişliğini küçültmek Android/One UI SurfaceFlinger'da kapsülün 1–2 kareliğine ekranın sol üst kenarına sıçrayıp merkeze dönmesine yol açıyordu. Sabit boyutlu iki ayrı overlay penceresi (`compactView` + `expandedView`) ile sıfır-boyutlandırmalı devir (handoff) mimarisine geçildi; böylece kapanışta ve açılışta ada yerinden hiç kıpırdamadan sabit kalır. Ayrıca `dynamicIslandBarAnim` değişikliği canlı yeniden yerleşim (`relayout`) listesine eklendi.

## v2.0.90 — Dinamik Ada iOS Dalga & Yan Animasyonlar, Sesli/Gradyan Söz Videosu, İçerik Tercihleri & Özel Video Kategorileri, Ayrı Müzik/Video MiniPlayer Hafızası
- **Dinamik Ada (`IslandPill.kt`, `IslandConfig.kt`, `IslandSetupActivity.kt`, `SettingsSheet.kt`)**: Kamera kapsülüne ince koyu-cam dış çerçeve ve ortalanmış **6 çubuklu iOS dalga animasyonu** (`•|‖|••`) eklendi; **iOS Dalga (6 çubuk)**, **Klasik (3 çubuk)**, **Nabız Noktaları** ve **Parıltı Halkası** yan animasyon stilleri (canlı Rust 16-bant spektrum desteğiyle) seçilebilir hale getirildi.
- **Şarkı Sözü Video Paylaşımı (`AndroidLyricsShareSheet.kt`, `LyricsShareVideo.kt`)**: Video modu tüm şarkılar için (senkron söz veya Canvas klibi olmasa bile) aktif edildi; **Sesli / Sessiz** ses anahtarı eklendi (Sesli açıkken şarkının gerçek sesi MP4 içine aktarılır); klibi olmayan şarkılarda hem canlı önizlemede hem de dışa aktarılan MP4 videoda **akıcı animasyonlu bulanık gradyan arka plan** üretilir.
- **İçerik Tercihleri, Arama Filtreleri ve Özel Video Kategorileri (`ContentFilter.kt`, `ContentPreferencesDialogs.kt`, `Innertube.kt`, `YoutubeVideos.kt`, `VideosScreen.kt`, `SearchScreen.kt`, `MainViewModel.kt`, `SettingsSheet.kt`)**:
  - `Ayarlar → İçerik Tercihleri` altına **Ülkeye Göre İçerik Tercihi** (`gl` bölge geçersiz kılma + `Accept-Language` uyumu), **Yasaklı Kelimeler / Sözcük Filtresi** ve **Aramalarda Yapay Zeka (AI) Filtresi** eklendi.
  - **Ara** sekmesine anlık **AI Gizle**, **Kelime Filtresi** ve **Ülke** hızlı filtre çipleri eklendi.
  - **Videolar** sekmesine **Kategori ekle** (`+`) özelliği eklendi; kullanıcı kendi kategorisini adlandırıp hazır konu listesinden veya kendi eklediği konulardan seçerek özel sekme oluşturabiliyor, düzenleyebiliyor ve silebiliyor.
- **Ayrı Müzik & Video MiniPlayer Hafızası (`TabMediaMemory.kt`, `MainActivity.kt`)**: **Videolar** sekmesine geçildiğinde alttaki MiniPlayer en son izlenen videoyu (kaldığı süreyle), **Ana Sayfa / Müzik** sekmelerine geçildiğinde ise en son dinlenen şarkıyı (kaldığı süreyle) ayrı ayrı korur; dokunulduğunda ilgili kuyruğu kaldığı saniyeden devam ettirir.

Durable context for coding agents. This file records decisions and failure
modes that are expensive to rediscover. It is not a changelog. Read
`AGENTS.md` for the repository map, commands, release workflow and
conventions.

## Product identity

- UpChord is an independent, community-driven third-party YouTube Music
  client. Not affiliated with Google, YouTube, Spotify, Discord or Telegram.
- GPLv3. Every dependency must be GPLv3-compatible.
- The repository directory may be named `UpChord`; the product, packages and
  Gradle root project are named `UpChord`.
- Release line at the time of writing: `2.0.x`, versionCode managed by CI
  (`44 + run number`).
- Platforms: Android phone, Android TV, Wear OS remote, web player, browser
  extension, Electron desktop.

## Decisions that must not be reopened casually

### Naming

- The user-added HTTP source protocol is always an **addon**, in code, UI and
  docs. Never "Eclipse". Do not rename it.
- UI must feel native on each platform; the web player deliberately replicates
  the Apple Music web player's layout and motion.

### Playback

- Media3/ExoPlayer is the Android player. Audio is progressive by default;
  HLS and DASH support exist because addons and Apple canvas artwork need them.
- FFmpeg decoding is added as the *last* audio renderer so a platform decoder
  wins wherever one exists. The Java half is vendored; `libffmpegJNI.so` is
  built from librempeg, the only FFmpeg line with an AC-4 decoder.
- Automix analysis is split: native DSP extracts features, ONNX models run in
  Kotlin. The ONNX assets stay in `app/src/main/assets` for desktop/release
  hosting but are excluded from the APK and downloaded on first use.
- Bit-perfect USB output is a userspace USB Audio Class path on libusb, not
  Android's mixer. Oboe is built with format/rate conversion compiled out: a
  stream that needs conversion is rejected, not silently converted.
- Watch as speaker is a receiver, like Cast. The phone keeps the queue and
  decides tracks; the watch plays what it is told.

### No project server

- Listen Together, the open-app presence ping and the Go party server under
  `backend/` were removed on 2026-12-13. The fork had no server of its own:
  release builds talked to upstream's party host, and the deploy workflow
  failed on every push for want of secrets. The apps now run without any
  UpChord-operated server. Bringing a server feature back means running and
  paying for that server first.
- Old party preference files stay excluded in `backup_rules.xml` and
  `data_extraction_rules.xml`, so a device upgraded from a party build never
  uploads its party secrets.

### Web

- No PWA, no service worker, no manifest install, for now.
- Vite + React 19 + TypeScript strict, React Router with lazy routes, Zustand
  for player/queue, TanStack Query for fetches, CSS Modules and Apple Music
  design tokens. No component library.
- Shaka Player handles YouTube SABR and DASH addon streams; a plain `<audio>`
  element handles progressive addon URLs. Both route through one Web Audio
  graph for volume, crossfade and EQ.
- The Kotlin implementation is the specification. Port behaviour faithfully
  before simplifying. Lines that look redundant have more than once been the
  actual fix.
- Probe real responses and save them under `web/fixtures/` before writing a
  parser. A lenient JSON parser turns a wrong envelope into an empty list.
- The extension exists because a page cannot do the required networking and
  sign-in work. Chromium uses direct `externally_connectable`; Firefox uses a
  content-script page relay.
- The dev extension id is pinned by `extension/dev-key/`. The site trusts
  `http://localhost:5173` exactly (`strictPort`).
- Desktop Electron reuses the extension's request handling through a browser
  shim; it needs no extension installed.

## Project memory index (from the web build brief)

These facts were established before the web port and remain reference points:

- Lyric clock dates readings by sample time.
- `am-lyrics` is the lyric benchmark.
- `lrc.red` is Bini's backend.
- vivi's YouTube client is InnerTubeX.
- Sources are user-added HTTP addons.
- Say "addon", never "Eclipse".
- UI must feel native.
- Coil inline `ImageRequest` restarts; the same lesson applies to React effects.

## Build and release memory

- `bitchordVersionCode` and `bitchordVersionName` live in the root
  `build.gradle.kts`, shared by phone and watch. The watch is installed and
  updated from the phone APK, so its version must move with the phone.
- `bitchordBetaSuffix` marks a sideloaded test build as a pre-release.
  `AppUpdateChecker.isNewer()` treats any `-suffix` as older than a clean
  release of the same number. Blank it before cutting a real release.
- Flavor `dev` uses `com.serdarkavri.upchord.dev` and can sit beside `prod`
  (`com.serdarkavri.upchord`). `benchmark` is the release build signed with the
  debug key under its own package.
- R8 is deliberately on for release: Compose runs measurably faster when
  optimized. Obfuscation is off; libraries reached by name are kept whole.
- R8 `8.13.23` is pinned in the root build. AGP 8.10.1's bundled R8
  miscompiles the very large `NowPlayingScreen` during debug dexing and ART
  rejects the class with a `VerifyError`. Release dexing was unaffected, which
  is why only dev crashed.
- NewPipeExtractor ships an `org.schabi.newpipe.extractor.utils.Utils` that
  collides with a patched project copy. Debug keeps dex separate and the
  project copy wins; release merges dex and D8 rejects the duplicate. The
  library jar is stripped by `stripNewPipeExtractorUtils`, and its transitive
  dependencies are declared manually.
- `settings.gradle.kts` includes Android modules only when an SDK is present.
  Do not make desktop configuration depend on Android.
- Local secrets: `local.properties` (`LASTFM_API_KEY`, `LASTFM_SECRET`,
  `ADDON_AUTH_SERVER`) and `keystore.properties`
  plus the keystore. CI supplies them as repository secrets.
- Addon auth on Android uses hardware key attestation. Desktop cannot, so it
  checks in at `POST /v1/attest-desktop` with a fresh P-256 key and receives a
  token whose `sl` claim is `desktop`. Addons that require the phone refuse it.

## Native memory

- Every shared library links with `-Wl,-z,max-page-size=16384` for Android 15+
  16 KB page kernels.
- The analyzer deliberately does not use `-ffast-math`; its log/mel-adjacent
  arithmetic is tuned against exact IEEE behaviour. The loop-mix renderer does
  use fast-math, where nothing depends on exact IEEE behaviour.
- DST is LGPL and kept as its own library (`upchord_dst`) so it can be
  rebuilt or swapped without touching the rest.
- `upchord_exclusive` exports JNI only through `bitperfect/exports.map`; Oboe
  is static and its symbols must not be exported.

## Known failure modes

- A watch build only pairs with a phone build of the same flavor *and* the same
  signing key. A local prod watch APK will not pair with a CI-signed prod
  phone; release watch APKs must come from CI.
- The web app's extension download/version check reads
  `app/public/downloads/extension.json`, written by the extension packaging
  step. Bump `web/extension/package.json` to publish an update.
- `app/src/main/assets/*.onnx` being present does not mean they ship in the
  APK. Packaging excludes `*.onnx` on purpose.
- Audio telemetry proves application-side state only. Do not present it as
  proof of physical hardware behaviour unless that behaviour was measured on
  the hardware.

## Repository hygiene

- No `Co-Authored-By` trailer and no "Generated with Claude Code" line in
  commits or PRs.
- Never commit keystores, `keystore.properties`, `local.properties`, API keys,
  APKs, AABs or build output.
- `.claude/` is local-only. `AGENTS.md` and the per-agent `*.md` files are
  tracked so work from GitHub has the same instructions.
- Keep comments that record measured failure modes; they are part of the
  project's engineering memory.

## UpChord rename (2.0)

- The application id changed from `com.music.bitchord` to
  `com.serdarkavri.upchord`; dev is `com.serdarkavri.upchord.dev` and TV is
  `com.serdarkavri.upchord.tv`. This is a new install, not an upgrade. Existing
  users must export a backup from the old build and import it.
- Kotlin packages, JNI symbols, ProGuard rules, Gradle version properties and
  the Wear OS protocol package moved with the id. A second pass renamed the
  internal names that are neither stored nor exchanged (native libraries, C++
  namespaces, string resource keys, Gradle properties). Preference file names,
  the `bitchord://` track URI scheme, the addon `bitchordAuth` field and proof
  context, Wear capability and Data Layer paths, hostnames and native copyright
  headers keep the old name on purpose; see `docs/UPCHORD_MIGRATION.md`.
- The release key is PKCS#12, alias `upchord`, and lives outside the repository.
  GitHub Actions reads it from `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`,
  `KEY_ALIAS` and `KEY_PASSWORD`. `app/build.gradle.kts` derives `storeType`
  from the file extension; a PKCS#12 file named `.jks` fails to load.
- Every push to `main` runs `.github/workflows/release-apk.yml`, which builds
  `assembleProdRelease` and publishes `UpChord-<version>.apk` with generated
  release notes. `versionCode` is `44 + run_number`; never reuse a tag for a
  different APK.

## Backup schema 2

- `Backup.BackupFile` now carries `playlists`, `offlinePlaylists` and `queue`.
  The three are nullable: `null` means the file predates schema 2 and the
  device's library is left alone. An empty list is a real empty library.
- Rows are copied whole through `BackupSong`, so playlist order, local file
  URIs and queue metadata survive. A dropped URI or tier would change what the
  row does when played.
- Importing a queue writes the `LastPlayed` restart snapshot only. It does not
  start playback; the next cold start restores it.
- Drive backup still carries settings and listening months. Library sync
  through Drive is not implemented yet.

## GitHub-first workflow (2026-12-13)

- Work is pushed to `serdarkavri/UpChord` and verified by GitHub Actions; the
  maintainer works without a local Android SDK. Release APKs come only from
  `release-apk.yml` on push to `main`. See `AGENTS.md` for the procedure.
- The repository is a fork of `kushagrasinghx/BitChord`. Upstream's donation
  links, badges and contact details were removed on 2026-12-13; the README
  Credits section, `MAINTAINERS.md`, the copyright headers and the developer
  credit in Settings keep the attribution GPLv3 and courtesy ask for.
- Automix models download from this repository's `automix-models-v1` release
  (`AutomixModels.kt`), not from upstream. That release is a pre-release never
  marked latest, because the update checker reads `releases/latest`.
  Publishing any release fires `desktop.yml`'s `release` trigger; cancel that
  run for a models release. New weights need a new tag and new sizes and
  hashes in `AutomixModels.kt`.
- As of this date the repository holds only the four release-signing secrets.
  `LASTFM_*`, `ADDON_AUTH_SERVER`, `BITCHORD_ADDON_AUTH_URL` and
  `DEBUG_KEYSTORE_BASE64` are unset, so CI release APKs ship without Last.fm
  keys or addon auth. Without a Last.fm key the app hides the Last.fm sign-in
  row; ListenBrainz scrobbling needs no app key (each user pastes a token),
  and Replay genres come from MusicBrainz, which needs none either.
- `feat/ymusic-features` branched before the UpChord rename. It uses
  `com.music.bitchord` packages, application id `com.upchord.app`, version
  1.10.1, and publishes pre-releases tagged `upchord-v1.10.1-<run>` from its own
  `android.yml`. It is a different app id from `main`'s
  `com.serdarkavri.upchord`; the two install side by side and do not update
  each other. It also adds lowercase `memory.md`/`agent.md`, which collide with
  `Memory.md` on case-insensitive filesystems (Android shared storage, Windows,
  macOS). Port its features onto `main` rather than merging it as is.

## Değişiklik günlüğü
- **2026-12-15 (Rust DSP canlı durumu & CI LocaleStringsTest düzeltmesi):** `RustDsp.logHeaderLine` ile native kütüphane (`libupchord_dsp.so`) ve efekt durumu `Uygulama günlüğünü kopyala` üst bilgisine eklendi, `Ayarlar › Ses` altına canlı `Rust DSP motoru` durum satırı eklendi ve tüm 19 dil kataloğundaki eksik string anahtarları tamamlanarak `Check` (`LocaleStringsTest`) testleri yeşile geçirildi.

Her değişiklik buraya, aynı PR içinde yazılır (kullanıcının isteği, 2026-12-14).
Kullanıcının haberi olmadan değişiklik yapılmaz.

### 2026-12-14
- PR #33: Dinamik Ada v4 (birleşti).
- PR #34: Dinamik Ada v5. Kapanınca orantılı kapsül, açılınca medya kartı.
  Kurulum ekranı uygulama temasında ve cam görünümlü. Videolar visionOS ile
  geliyor (Ayarlar > "Videoları visionOS ile yükle", varsayılan açık).
  Reddedilen video bağlantısı tekrar denenmiyor. PO-token 20 dk önbellekte.
  JioSaavn önbelleği eklendi. Sistem adası YouTube Music gibi medya oturumunu
  kullanıyor. Ada oynat/duraklat düğmesi gerçek oynatıcı durumunu gösteriyor.
  Expressive+ oynatıcıda "Şimdi Çalınıyor" başlığı, kalite çipi, söz kartı ve
  küçültülmüş düğmeler (commit 5af47408). Kullanıcı bu oynatıcı değişikliğini
  geri istedi.
- PR #35: Mesaj bildirimi sesi çalarken Duraklat/Başlat artık ters çalışmıyor
  (`setShowPlayButtonIfPlaybackIsSuppressed(false)`).
- PR #36: Ada açılıp kapanırken yapılan dokunuş artık müziği başlatıp
  durdurmuyor (düğmeler 450 ms sonra etkin).
- PR #37: Ada penceresi şekilleri (Hafif yuvarlak, Yumuşak köşe, Oval
  varsayılan, Kapsül). Ada temaları (Genel, Sade, Expressive, Liquid).
  errorpill.mp4 hataları: düz kenarlar, açılırken kayan ve kesilen içerik,
  taşan yaylanma, gerilen kapak arka planı, zayıf karartma.
### 2026-12-15
- PR (player-revert-audio-mode): Material 3 Expressive oynatıcı mt.jpg'deki
  eski haline döndü (5af47408 geri alındı: "Şimdi Çalınıyor" başlığı, kalite
  çipi, söz kartı ve küçük düğmeler kalktı).
- Aynı PR: Video sekmesindeki şarkılarda video kutusunun köşesinde "Ses moduna
  geç" düğmesi (nota simgesi). Dokununca video kalkar, videonun kapağı şarkı
  kapağı gibi görünür; kapağın köşesindeki "Videoya dön" (kamera simgesi)
  videoya geri döndürür. Sadece o video için, uygulama açık kaldığı sürece
  geçerli. Müzik sekmesindeki şarkılarda düğme yok.
- Dinamik Ada pencere kesilmesi ve hizalama düzeltmesi: `IslandHost` pencere
  boyutları `WRAP_CONTENT` yerine açık piksel boyutlarıyla güncelleniyor
  (Android `ViewRootImpl`'in `WRAP_CONTENT` pencereleri `320 dp` ile
  sınırlayıp açık kartın sol/sağ kenarlarını kesmesi ve açılırken yatay
  sıçrama yapması giderildi). Oval pencere iç boşluğu (`padX`) köşe eğrisine
  uyumlu hale getirildi ve açık kart içeriğinin açılma/kapanma ortasında
  kesilmeden belirmesi için solma eşiği geciktirildi.
- İlk kurulum ve uygulama içi tanıtım: Kurulum ekranındaki "Girişi atla"
  düğmesi kaldırıldı, Google ile giriş zorunlu oldu. Girişten sonra temel
  ayarların (tema, Material Expressive, Dinamik Ada, SponsorBlock, sessizliği
  atla) seçildiği kurulum adımı eklendi. Kurulum bitince canlı uygulama
  üzerinde 4 adımlı tanıtım (`InAppTourOverlay`) açılır; her adım 5 sn
  sürer ve kullanıcı beklemek istemezse 5 sn içinde (veya dilediği an)
  iptal edip normal kullanıma geçebilir.
- Genel uygulama günlüğü kopyalama: `Ayarlar › Diğer` bölümüne "Uygulama
  günlüğünü kopyala" (`copy_app_log`) satırı eklendi. `DebugLog` üzerine
  gizli bilgileri temizleyen sınırlı bellek tamponu, `TrackLog.forApp`
  üzerine de cihaz/sürüm bilgisiyle birlikte genel uygulama ve oynatma
  kayıtlarını tek metinde toplayan dışa aktarım eklendi.
- Sistem Dinamik Adası Canlı Güncelleme (Android 16+): `IslandLiveUpdate`
  Canlı Güncelleme (`setRequestPromotedOngoing`) gönderimi geri getirildi
  ve Sistem Adası altına `dynamicIslandLiveUpdate` anahtarı eklendi.
  Samsung cihazlarda Now Bar ile çift kart çıkmaması için varsayılan kapalı,
  Vivo OriginOS ve diğer Android 16+ cihazlarda sistem adasının çalışması
  için varsayılan açık olarak başlar.
- Rust ses DSP çekirdeği (`native/upchord_dsp`): `TruePeakLimiter`'ın 4x
  aşırı örneklemeli 16-tap windowed-sinc gerçek tepe (true-peak) hesabı
  Android telefonlar için Rust JNI (`libupchord_dsp.so`) ile hızlandırıldı.
  `RustDsp` köprüsü JVM testlerinde otomatik Kotlin yedeğine düşer;
  `release-apk.yml` derleme öncesinde Rust testlerini çalıştırıp
  `arm64-v8a`, `armeabi-v7a` ve `x86_64` için 16 KB sayfa hizalı `.so`
  üretir.
- Rust DSP Pro (`native/upchord_dsp` v0.2.0): `EqualizerProcessor`'ın
  trapezoidal SVF filtre döngüsü Rust JNI (`nativeEqSvfSubBlock`) çekirdeğine
  taşındı. Ayrıca `DspChain` içine `AudioEnhancerProcessor` eklendi:
  uyarlanabilir çift bantlı gürültü engelleme, DC engelleyici + 3 örnekli
  cızırtı/çıtırtı bastırıcı ve +12 dB'e kadar yumuşak dizli kompresör +
  analog `tanh` tavan korumalı Audio Booster (Ayarlar › Ses altında,
  kapalıyken bit-exact geçiş korunur).
- Rust Yapay Zeka Temiz & Tok Ses (`native/upchord_dsp` v0.3.0): `nnnoiseless` (saf Rust 48 kHz RNNoise GRU sinir ağı, BSD-3-Clause) `AudioEnhancerState` içine eklendi. Faz hizalı müzik-dostu gürültü engellemenin ardından 28 Hz alt-bas temizliği, 110 Hz harmonik tok bas güçlendirici, 280 Hz çamur temizliği, 3.2 kHz vokal netliği, 10.5 kHz hava parlaklığı ve yumuşak dizli kompresör uygular. Ayarlar › Ses altına `Yapay Zeka Temiz & Tok Ses` anahtarı ve günlük başlığına `ai=true/false` bilgisi eklendi.
- Dinamik Ada açılma/kapanma ve dokunma düzeltmesi: `islandHorizontalOffsets` ve `collapsedShiftX` ile kapalı kapsülün açılış anında yana sıçraması giderildi; alt kontrol butonları açılış yüksekliğiyle birlikte hareket edecek şekilde bağlanarak yarım kesilme düzeltildi; kapalı kapsül oranları Samsung Now Bar ile çakışmayacak şekilde daraltıldı (`CAPSULE_RATIO=3.05f`); Erişilebilirlik servisi kapalıyken durum çubuğunun hemen altına 8 dp dokunma alanı eklendi ve `IslandBackdrop` 1.24x ölçekle 16:9 kapak kenarlarındaki gri şeritler temizlendi.
- Rust Yapay Zekâ Şarkı Engelleyici (`native/upchord_dsp` v0.4.0 + `AiSongGuard`): `Ayarlar › Ses` altına `Yapay Zekâ Şarkı Engelleyici (Rust)` anahtarı eklendi. Açık olduğunda önce başlık/sanatçı/albüm metadatasındaki açık AI/Suno/Udio/RVC işaretlerini anında yakalar; etiket yoksa `AudioEnhancerProcessor` üzerinden sesi değiştirmeden (salt-okunur) saf Rust `AiTrackAnalyzer` çekirdeğine ilk ~5 sn PCM besleyerek mikro-dinamik düzlük, üst frekans vocoder kesimi ve stereo faz anomalisini puanlar. Eşiği aşan parçaları `PlaybackService` otomatik atlar ve ardışık atlama korumasıyla (en fazla 5) sonsuz döngüyü önler.
- Rust NFC Dokundur & Paylaş + Liquid Glass (`native/upchord_dsp` v0.5.0, `UpChordBeamService`, `UpChordBeamManager`, `LiquidGlassBeamOverlay`): İki UpChord telefonunun üst kenarları birbirine değdiğinde NFC HCE + ReaderMode üzerinden Rust `UCRD` CRC-32 ikili paketi aktarılır. YouTube Music parçaları kaldığı saniyeden anında açılır; yerel ses dosyaları ise tek kullanımlık jetonlu yerel Wi-Fi TCP akışıyla aktarılır. Gelen parça Android 13+ AGSL `RuntimeShader` Liquid Glass üst kenar dalga animasyonu ve titreşimle açılır.
- **NFC Derleme Düzeltmesi + AI Şarkı Engelleyici v2**: `UpChordBeam.kt` (`song.localUri` cross-module smart cast) ve `MainActivity.kt` (`c?.currentPosition ?: 0L`) Kotlin derleme hataları giderildi; `AiSongGuard` arama sonuçlarını (`MainViewModel`) filtreleyecek, YouTube video açıklamasındaki (`SongInfoRepository.fetchDescription`) `Suno`/`Udio`/`Yapay Zeka` beyanlarını yakalayacak, tek şarkılık kuyrukta oynatmayı duraklatacak ve Ayarlar'dan seçilebilir Hassas Rust ses eşiği (`rustAiBlockStrict`) sunacak şekilde güncellendi.
- **AI Şarkı Engelleyici Geri Dönme (Re-play) Düzeltmesi**: `PlaybackService.checkAiTrackGuard` engellenen AI parçayı sonraki şarkıya geçtikten sonra kuyruktan da çıkarır (`removeMediaItem`), `AiSongGuard` ise `lastSkippedId` kalıcı muafiyeti yerine oturum içi `blockedTracks` belleği ve 1.5 sn geçiş debounce'u kullanır; böylece Geri (`|<<`) tuşuyla veya Son Aramalar'dan tekrar açılsa bile AI engelleyici açıkken parça çalmaz.
- **Dinamik Ada Ön Plan Koruması + Sistem Adası Anahtarı**: UpChord ön plandayken (`DynamicIsland.inForeground` / `MainActivity.onResume`–`onPause`) şarkı açarken/değiştirirken Dinamik Ada'nın otomatik büyümesi (`IslandPill.kt`) kapatıldı; Ayarlar → Dinamik Ada içine Android 16+ cihazlarda telefonun kendi **Sistem Adası (Canlı Güncelleme)** özelliğini tek dokunuşla açıp kapatma anahtarı (`island_system_toggle`) eklendi.
- **Dinamik Ada Kapsüle Dönüş Süresi (Varsayılan 3 sn + Ayarlanabilir 1–10 sn)**: `IslandPill.kt` içindeki sabit 6 saniyelik `OPEN_MS` kaldırılarak `IslandConfig.autoCollapseSec` (varsayılan `3 sn`, `1–10 sn` arası) eklendi; hem `Dinamik Ada'yı özelleştir` ekranında sürgü (`SetupSlider`) hem de Ayarlar → Dinamik Ada içinde hızlı süre satırı olarak ayarlanabilir.
- **Sistem Adası Ekolayzır / Süre Seçeneği (`IslandLiveUpdate.kt`)**: OriginOS / Android 16+ sistem dinamik adasında kronometre (`02:48`) varsayılan olarak kapatılıp yerine ~1.1 sn ritimli ufak ekolayzır çubukları (`▂▆▄▇` vb.) eklendi; Ayarlar → Sistem Adası altındaki **Sistem adasında kalan süreyi göster** (`dynamicIslandLiveShowTimer`) seçeneğiyle istenirse süreye geri dönülebilir.
- **Ayarlar › Performans UI Hızlandırma Seçenekleri (`agslMeshShader`, `baselineProfileOptimization`, `limitHazeBlur`)**: Performans kategorisine 3 yeni seçenek eklendi: (1) Android 13+ tek geçişli AGSL `RuntimeShader` mesh arka planı (`PlayerPlatformUi.android.kt` + `MeshGradient.kt`), (2) genişletilmiş `baseline-prof.txt` + `androidx.profileinstaller:profileinstaller:1.4.1` (`:app` & `:tv`) ve canlı durumlu `BaselineProfileOptimizer`, (3) `HazePerformance.limitBlur` ile tüm `optimizedHazeEffect` ve `TopFadeBlur` yüzeylerinde örnekleme ölçeğini (`0.33f → 0.16f`) ve blur yarıçapını (`12 dp` tavan) sınırlayan Haze bütçesi. Tüm 20 dil kataloğu güncellendi.
- **Rust AI Şarkı & AI Cover Engelleyici v3 (`native/upchord_dsp` v0.6.0, `AiSongGuard`, `AiBlockStore`, sıfır sızıntılı arama filtresi)**: `AiTrackAnalyzer` saf Rust 1024-noktalı çift kanallı (Mid/Side) FFT motoruna yükseltildi; enstrümantal introyu atlayarak 40 sn'ye kadar vokal-aktif pencerelerde Mid-vs-Side üst frekans dikişi (cover seam), HiFi-GAN metalik tarak artefaktı ve formant akı katılığıyla AI Cover (`cover_score`) + tam üretim (`gen_score`) ayrı puanlanıyor. `SongInfoRepository.fetchAiSignals` YouTube gizli `keywords` etiketlerini ve resmi `Altered or synthetic content` beyanını okuyor. `AiBlockStore` engellenen şarkı ve tekrarlayan AI kanallarını kalıcı saklıyor; ana arama, canlı typeahead dropdown, arama önerileri, Videolar sekmesi, Spotify araması, Addon araması ve AutoPlay/Radyo tamamen filtreleniyor (şüpheli cover satırları arka planda derin doğrulamadan geçiriliyor). Ayarlar › Ses altına "Öğrenilen AI engellerini temizle" satırı ve `AiSongGuardTest` eklendi.
- **Rust AI Cover Yanlış Pozitif Kalibrasyonu (v3.1)**: Gerçek albüm kayıtlarında (`audio/opus @ 145 kbps`, ör. `Sen Allahın Bir Lütfusun — Ceren Sagu`, `score=62%`) tek bir uzun vokal notası yüzünden yaşanan yanlış pozitif giderildi: minimum vokal penceresi `40` (~0.42 sn) → `160` (~1.7 sn) + `active_hops >= 420` çıkarıldı, `comb`/`seam`/`flux` eşikleri stüdyo de-esser ve parlak kadın vokallere göre yeniden kalibre edildi, resmi albüm parçaları + `"Provided to YouTube"` etiketli resmi yayınlar için ayrı yüksek eşik eklendi, sezgisel Rust skorlarının diske kalıcı yazılması kapatıldı (eski `rust-*` kayıtları açılışta otomatik temizlenir) ve kullanıcının sezgisel olarak atlanan parçayı elle tekrar seçmesi oturum içi izin (override) sayılır.
- **Rust DSP v0.7.0 — 4 Yeni Modül + 6 Bağımsız Ayar (`spectrum.rs`, `resampler.rs`, `karaoke.rs`, `audiophile.rs`)**: Her biri Ayarlar › Ses altından bağımsız açılıp kapatılabilen 6 yeni Rust DSP özelliği eklendi: (1) `rustLiveSpectrum` — 1024-pt FFT 16-bant canlı spektrum + bas ritmi (`RustSpectrumFeed`, Dinamik Ada `IslandPill`, Android 16 Sistem Adası `IslandLiveUpdate` ve AGSL `MeshGradient` ritim nefesi), (2) `rustResampler` — NEON SIMD 128-tap polyphase Kaiser-sinc yeniden örnekleyici (`StreamingResampler`), (3) `rustKaraokeMode` — 75% bindirmeli STFT Karaoke/vokal azaltıcı (`<190 Hz` bas ve stereo eşlik korumalı), (4) `rustCrossfeed` (Bauer/Meier kulaklık crossfeed), `rustNightMode` (dinamik aralık sıkıştırıcı) ve `rustStudioReverb` (4-hatlı Householder FDN stereo yankı). Tüm 20 dil kataloğu güncellendi.

### 2026-12-16
- **Anında Güncelleme Denetimi + Ayarlar Altbilgi Markalaması**: `AppUpdateChecker` önbelleksiz (`Cache-Control: no-cache`, `User-Agent`) GitHub API isteğine ek olarak CGNAT/rate-limit durumlarında anında çalışan kotasız `github.com/serdarkavri/UpChord/releases/latest` 302 yönlendirme yedeği ve canlı `CheckState` akışı kazandı. `MainActivity` uygulama öne her geldiğinde (`onResume`, 2 dk bekleme) ve ön planda her 5 dakikada bir güncelleme tarıyor, sürüm bazlı (`lastPromptedUpdateVersion`) pencere açıyor. Ayarlar sonuna manuel "Güncellemeleri denetle" satırı ile yeni altbilgi (`UpChord <sürüm>`, `https://github.com/serdarkavri/UpChord/`, `https://t.me/upchordapp`) eklendi.
- **Sistem Dinamik Adası Tam Özelleştirme + UpChord Ada Kapak Seçeneği + Şarkı Bitince Otomatik Kapanma**: Android 16+ Sistem Dinamik Adası (`IslandLiveUpdate`) için tasarım stili (Sistem / Material 3 Expressive / UpChord / Sade), durum çubuğu göstergesi (Canlı Ekolayzır / Kalan Süre / Nota / Başlık), kontrol butonları (Tam / Oynat / Yok), albüm kapağı stili (Kapalı / Kare / Yuvarlak / UpChord Çerçeveli) ve renk seçimi (Sistem / Albüm Paleti / 8 Özel Renk) eklendi; UpChord Dinamik Adası'na albüm kapağı göster/gizle (`dynamicIslandShowArt`) anahtarı konuldu. `PlaybackService`, `IslandPlayer` ve `DynamicIsland` içinde `STATE_ENDED`/`STATE_IDLE` sonrası `playWhenReady=true` takılması giderilerek şarkı bitince her iki Dinamik Ada'nın da otomatik kapanması sağlandı. Tüm 20 dil kataloğu güncellendi.

## 2026-12-16 — Şarkı/Video Kart Paylaşımı, Sekmeleri Ayarla ve Video Söz Ses Kesilme Düzeltmesi
- **Apple / Spotify / Gradyan Şarkı & Video Paylaşım Kartı:** `TrackShareCard.kt` ve `AndroidTrackShareSheet.kt` eklendi. Şarkı ve video menüsündeki **Paylaş** eylemi artık doğrudan ham link yerine Gradyan / Apple / Spotify kart stilleri, Hikâye/Kart geçişi, UpChord logosu anahtarı, Galeriye Kaydet, Görsel Paylaş ve tek dokunuşla Bağlantıyı Paylaş seçeneklerini sunan paylaşım sayfasını açar (`MainActivity.kt`).
- **Ayarlar → Görünüm → Sekmeleri Ayarla:** `AppSettings.kt` içine `NavTab`, `navTabOrder` ve `navTabHidden` kalıcı ayarları eklendi. `SettingsSheet.kt` altında tüm sekmelerin yukarı/aşağı sıralanabildiği, `Ana sayfa` ve `Keşfet` sabit (kaldırılamaz) kalarak `Radyo`, `Kitaplık`, `Videolar` ve `Ara` sekmelerinin eklenip kaldırılabildiği alt sayfa oluşturuldu ve `MainActivity.kt` (`GlassNavBar` ve `FloatingBottomBar`) ile bağlandı.
- **Video Modunda Sözlere Tıklayınca Ses Kesilmesi Düzeltmesi:** `MusicVideoPlayer.kt` içindeki sessiz video `ExoPlayer` örneğine açıkça `setAudioAttributes(AudioAttributes.DEFAULT, false)` ve `setHandleAudioBecomingNoisy(false)` eklendi; `PlaybackService.kt` içindeki `SessionPlayer.seekTo` sırasında crossfade dışında `volume` değerinin sıfırda kalması engellendi ve `updateAudioEffectSession` yenilendi.

- **Rust AiLyrics (Çevrimdışı Whisper):** `native/upchord_dsp/src/whisper.rs` üzerinden saf Rust GGML Whisper çıkarım motoru (Tiny ~44 MB / Base ~82 MB indirilebilir modeller), `AiLyricsModels`, `AiLyricsEngine`, `AiLyricsCoordinator` ve Ayarlar > Görünüm > AiLyrics yönetim ekranı eklendi.
- **Rust Shazam (Şarkı Tanıma):** `native/upchord_dsp/src/shazam.rs` ile saf Rust FFT takımyıldızı parmak izi + `RustShazamEngine` (önbellek indeksleme + çevrimdışı Whisper söz arama yedeği) + `ShazamSheet` ve üst çubuk kısayolu eklendi.
- **Rust Shazam v5 Hızlı Şarkı Tanıma**: `shazam.rs` içine sıfır bağımlılıklı Shazam v5 akustik imza (2048-pt Hann FFT + 4 bant tepe noktası + CRC32/Base64) eklendi; `RustShazamEngine` 3.2 saniyede hızlı eşleşme ve YouTube Music çözümlemesi yapar, `UNPROCESSED`/`VOICE_RECOGNITION` mikrofon kaynağıyla müzik harmoniklerini korur.
- **NFC Gönder / Al ve Paylaş Kısayolu**: `UpChordBeam` içinde `CardEmulation.setPreferredService`, NFC-A + NFC-B `ReaderMode` ve `ON_RESUME`/`ON_PAUSE` yaşam döngüsü düzeltmeleri yapıldı; `NfcBeamSheet` (Gönder / Al sekmeleri), müzik paylaşım menüsüne "NFC ile Gönder" butonu ve üst çubuğa NFC kısayolu eklendi.
