# iOS port: progress

Read this at the start of every session. Update it at the end of every task.
Keep it short: move finished tasks to the Log as one line, keep only the last 10 log lines.

## Current state

- Phase: 5 (the rest); phase 4 done
- Android build: passes (assembleDebug, 2026-12-15)
- iOS build: every shared module compiles for iosSimulatorArm64; iosApp shows the real app: Home, search, artist/album/playlist/mood pages load with images (no playback); on-device cipher (QuickJS) runs on iOS; PoTokens mint in a hidden WKWebView; a stream self-test resolves a song's AAC URL and AVFoundation calls it playable; the shared `MediaServiceHandlerImpl` drives `AvPlayerAdapter` (AVPlayer): queue, next/previous, auto-advance and autoplay pass a self-test; audio session (category playback) + background audio mode: playback continues in the background (self-test); lock screen / Control Center show the song (title, artist, artwork, duration, position) and play, pause, next, previous and scrubbing work (self-test); all of the above confirmed by hand on the iPhone (15 Pro Max, UDID 00008130-0001705A3C90001C), 4.5b; app icon (4.7); unsigned Release .ipa for SideStore via `scripts/build-ipa.sh` (4.8); full player cheaper to draw (4.9, branch `energy-fix`)
- In progress: none

## Next up

The first unchecked task below, unless "In progress" says otherwise.

## Tasks

Each task should fit in one session. If one turns out bigger, split it here before starting.

### Phase 0: setup (done by hand)
- [x] 0.1 Android baseline builds: `./gradlew :androidApp:assembleDebug`

### Phase 1: iOS targets, module by module
Add `iosArm64()` + `iosSimulatorArm64()`, replace Java-only APIs in commonMain, stub iOS actuals with `TODO()`.
Done when: the module compiles for iosSimulatorArm64 AND the Android build still passes.
- [x] 1.1 core/common
- [x] 1.2 core/domain
- [x] 1.4 core/service/ktorExt (Darwin engine for iOS; no project deps, so it goes first)
- [x] 1.3 lastfm
- [x] 1.5 core/service/kotlinYtmusicScraper (needs common, domain, ktorExt; stub the iOS `Extractor` actual for now)
- [x] 1.6 core/service/lyricsService (needs common, domain, ktorExt; stub romanization on iOS)
- [x] 1.7 core/service/discord, listenTogether, autoEqService (need common, ktorExt; discord also domain)
- [x] 1.8 core/data (needs every module above; media3 is androidMain-only. Room + DataStore on iOS, stub the media service handler)
- [x] 1.9 composeApp (needs all of the above; media3/cast-empty are androidMain-only): replace java.* / OkHttp / Guava in commonMain (coil-network-okhttp -> coil-network-ktor)
- [x] 1.10 composeApp: iOS actuals for every `expect`, stubbed

### Phase 2: the app launches
- [x] 2.1 iosApp Xcode project showing the Compose UI via `ComposeUIViewController`
  - Use XcodeGen: write `iosApp/project.yml`, run `xcodegen generate` (installed via Homebrew). Keep the generated `.xcodeproj` out of git (add it to .gitignore).
  - Bundle ID: `com.raymond.limusic`. Test on the iPhone 18 Pro simulator (iOS 27.2).
- [x] 2.2 Koin and app startup on iOS; app opens in the simulator without crashing
  - Start Koin on iOS (iosMain helper called from iOSApp.swift `init`), then make `MainViewController` show `App()` instead of the placeholder.
- [x] 2.3 Home, search and browse load, with images

### Phase 3: streams
- [x] 3.1 iOS `actual class Extractor` on top of the shared cipher / QuickJS code
  - AVPlayer can't play WebM/Opus, so on iOS stream selection must prefer the AAC .m4a formats (itag 141, then 140) and never choose WebM; Android keeps its current order. Done as an iOS-only filter: `playsWebmAudio` (expect/actual in extractor/AudioTrackOrder.kt, false on iOS) makes `playableAudio` drop `audio/webm` formats in YouTube.readyStreams, so StreamRepositoryImpl's wanted itag (251/250) is missing and its highest-bitrate fallback picks 141, then 140 (774 → its twin 141 directly). A client with no AAC audio counts as "no playable audio" and the chain tries the next client.
- [x] 3.2 PoToken minting with WKWebView (port of WebPoTokenMinter)
- [x] 3.3 A playable stream URL is logged for a test song

### Phase 4: playback
- [x] 4.1 AVPlayer implementation of `MediaPlayerInterface`: play, pause, seek
- [x] 4.2 Queue, next/previous, wired into the media service handler
- [x] 4.3 AVAudioSession (playback) + Background Modes: Audio
- [x] 4.4 Lock screen: MPNowPlayingInfoCenter + MPRemoteCommandCenter
- [x] 4.5a Builds, signs (Personal Team) and installs on a real iPhone
- [x] 4.5b Launches on the iPhone and keeps playing with the screen locked; by-ear/by-hand checks from Known issues (seek position, song not cut short, lock screen + AirPods buttons, interruptions, headphones out, PoToken/WEB_REMIX on device)
  - Confirmed on the iPhone (2026-12-14): launch; background playback; auto-advance while locked; lock screen play/pause/next/previous/scrub; seeks land where YouTube's do; songs play to their real end; AirPods buttons; interruptions (timer, Siri, calls) pause and resume; unplugging headphones pauses; PoToken/WEB_REMIX works on device.
- [x] 4.6 Synced lyrics in step with the vocals (they trailed by a constant fraction of a second, same on speaker and AirPods)
  - Cause: the handler's progress loop (the position lyrics read) ticks every 50 ms only while `AppVisible` is true, else once a second. Only Android's MainActivity set it, so on iOS lyrics got a new position once a second. The 250 ms adapter poll isn't on that path: `currentPosition` reads AVPlayer's clock on each call. No outputLatency compensation.
  - Fix: composeApp iosMain `AppVisibility.kt` (`trackAppVisibility()`, called in `startLimusic()`) sets `AppVisible` true on did-become-active / will-enter-foreground, false on did-enter-background. Foreground: 50 ms ticks; background: 1 s (as on Android). Android unchanged.
- [x] 4.7 App icon: Android `app_icon.png` centred on black (#000000, as `ic_launcher_background`), logo ~70% of the width, opaque 1024×1024, in iosApp `Assets.xcassets/AppIcon`
- [x] 4.8 `scripts/build-ipa.sh`: xcodegen generate, unsigned Release build (CODE_SIGNING_ALLOWED=NO), Payload/ zipped to `Limusic.ipa` in a gitignored folder, for SideStore
- [x] 4.9 Energy: the Release build warmed the iPhone while open and playing, most on the full player (background was fine). Profiled with Instruments, fixed what was avoidable; Android unchanged, lyrics still in sync
  - Measured on the iPhone, Release, Classic full player, 20 s: before (word-synced lyrics on screen) the app used 13.7 s of CPU and the GPU was 71% busy at 120 fps. After, with lyrics: 11.5 s CPU, GPU 50%, still 120 fps. After, no lyrics on screen: 5.3 s CPU, GPU 18%, ~39 fps. Thermal state stayed Nominal in every 20 s run.
  - What it was and what changed (composeApp):
    - The player shell (`NowPlayingScreenContent`) read the 50 ms position at its top, so the whole page recomposed 20×/s. `NowPlayingContentState` now holds `State`s for the position, slider and lyric line (`timelineState`, `sliderValue`, `currentLyricLineIndex` are getters), the shell follows them with `snapshotFlow`, `WavySeekBar` takes `progressFraction: () -> Float` (read in draw/layout), Classic's time row is its own composable, M3's collapsed toolbar reads only `loading`. Recomposition 1.14 s → 0.56 s.
    - The phone mini player stays composed under the full player and read the position at its top: its progress line now reads it in draw.
    - Classic's frosted cover was a live 80dp full-screen blur redrawn every frame. On iOS it is now pre-blurred once (`preBlurClassicFrost`), via a real iOS `coverPreBlurTransformation` (Skia: crop/mirror into an RGBA bitmap, then the shared `CoverPreBlur.render`). That also fixes Immersive's backdrop, which was unblurred on iOS. App GPU fragment time 59% → 25%.
    - The lyric sweep re-laid out paragraphs every frame (Skia rebuilds a paragraph whenever its paint changes): the word brush, the glow's fading shadow colour, and the held-note halo drawn twice from one layout with two shadows. On iOS (`sweepLyricsWithMask`) the sung word is the text drawn as is under a DstIn gradient mask in an offscreen layer, and glows keep one paint and fade through a `saveLayer` alpha (`drawTextShadow`); the outer halo has its own layout. Paragraph layout 943 ms → 34 ms.
    - The wavy seek bar asks for 30 fps on iOS (`Modifier.preferredFrameRate`, Compose 1.12 implements it on iOS); with nothing else animating the player drew ~39 frames/s instead of 120.
    - Platform switches are in `expect/ui/RenderCost.kt`; Android's actuals keep the old drawing exactly.
  - Left (next energy pass): with lyrics on screen the app still renders a full frame 120×/s, and each frame costs ~2.9 s/20 s of render-thread CPU. `preferredFrameRate(60f)` on the sung line had no effect (tried, removed); probably the sweep playhead's `withFrameNanos` loop and the per-word glow animations aren't tied to a layer, so Compose runs at the display's rate. Next to try: pace the playhead loop on iOS, and/or don't draw the screen under the fully open, settled player (it is redrawn every frame, Home's live 40dp header blur included).

- [x] 4.10 No song played in the LiveContainer install of the 4.9 .ipa: every client refused (WEB_REMIX and TVHTML5_SIMPLY 403 at googlevideo, VISIONOS 400 FAILED_PRECONDITION at /player)
  - Cause: the visitor id. About 1 in 20 fresh ids from sw.js_data are refused by VISIONOS for every video (measured from the Mac, 2026-12-15), and the app keeps its first id for good (#115), so an unlucky install never gets its only working fallback. The phone's id failed from the Mac too; fresh ones, an empty one and the default worked.
  - Fix (shared, Android too): `YouTube.visionOsPlayer` replaces the id once on 400 FAILED_PRECONDITION and retries; `onVisitorDataRenewed` (set in CommonRepositoryImpl) saves the new one. Checked in the simulator with the phone's bad id planted: replaced, VISIONOS played, new id saved. On the iPhone (4.10 .ipa via SideStore, fresh data) playback works, but that install drew a good id, so the renewal itself has only run in the simulator.
  - Logs inside LiveContainer: `xcrun devicectl device copy from --device <udid> --domain-type appDataContainer --domain-identifier com.kdt.livecontainer.AXX867TWB4 --source "Documents/Data/Application/<LCDataUUID>/Library/Application Support/logs/app.log" --destination app.log` (LCDataUUID from `Documents/Applications/com.raymond.limusic.app/LCAppInfo.plist`).

### Phase 5: the rest (reorder as you like)
- [x] 5.1 Sign-in (WKWebView cookies)
- [ ] 5.1b Sign in on the iPhone by hand: no "browser may not be secure", channel picker if several, signed-in Home/library load, Add account starts clean, Sign out/in again goes straight through
- [ ] 5.2 Lyrics
- [ ] 5.3 Open URL, share, clipboard
- [ ] 5.4 Downloads
- [ ] 5.5 File pickers / Spotify import

### Out of scope for now
CarPlay, home-screen widget, Cast/AirPlay, QR scanner, in-app updater, equalizer, crossfade.

## Notes and decisions

- `synchronized` isn't in commonMain; use `withLock(lock) {}` from `:common` (expect/actual, NSRecursiveLock on iOS) in other modules' ordering. Only `:common` exposes it as `internal`; make it public if another module needs it.
- Module Gradle name is `:common` (dir core/common).
- `withLock` in `:common` is now public; `:data` uses it (SpotifyImport aliases it `as synchronized` to keep the diff small).
- Room: `MusicDatabase` has `@ConstructedBy(MusicDatabaseConstructor)`; manual migrations + open callback live in commonMain `MusicDatabaseMigrations.kt`, shared by both builders. iOS files (DB, DataStore, fileDir) go in Application Support.
- composeApp: Coil uses OkHttp on Android (androidMain) and coil-network-ktor3 + Darwin on iOS (iosMain). Locale formatting, Unicode text queries, the bare Ktor client and full-screen DialogProperties are expect/actual in `composeApp/.../expect/` (LocalizedFormat, TextUnicode, PlainHttpClient, ui/FullScreenDialog); Android actuals keep the old java.* code, iOS ones use Foundation. Zip/file-size helpers moved to androidMain `extension/FileExt.android.kt`. The 1.10 list: run `./gradlew :composeApp:compileKotlinIosSimulatorArm64` and stub every "has no 'actual'" (~60).
- `:common`'s inline `withLock` is built for JVM 21 and can't be inlined into composeApp (JVM 17); use something else there (NetworkFirstInterceptor uses a MutableStateFlow set).
- `Dispatchers.IO` in commonMain needs `import kotlinx.coroutines.IO` (Native). Module `:domain` is dir core/domain.

- iosApp: `cd iosApp && xcodegen generate`, then build/run the `iosApp` scheme (or `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -destination 'platform=iOS Simulator,name=iPhone 18 Pro' -derivedDataPath iosApp/build build`; install with `xcrun simctl install`). A pre-build script runs `:composeApp:embedAndSignAppleFrameworkForXcode`; the framework is static `ComposeApp`, linked with `-lsqlite3`. Entry point: `composeApp/src/iosMain/.../MainViewController.kt` (`ComposeUIViewController { App() }`). Deployment target iOS 17, iPhone only.
- iOS startup: `startLimusic()` in composeApp iosMain `Startup.kt` (Swift: `StartupKt.startLimusic()` from `iOSApp.init`) does file logging, Last.fm keys and `startKoin` with an AppIdentity from NSBundle. Android's MainActivity first-run language/location migration isn't ported; DataStore defaults apply.
- iOS `loadMediaService()` (core/data iosMain Loader.ios.kt) provides what Android's Media3ServiceModule provides to shared code: the `SERVICE_SCOPE` CoroutineScope, plus idle `DownloadHandler` and `CacheRepository`. Phase 4/5.4 replace the idle ones.
- UI walkthrough (no Simulator window needed): `iosApp/iosAppUITests/WalkthroughUITests.swift` taps Home → search "Pentatonix" → artist, album (Albums filter), Home playlist, Chill mood, and attaches screenshots. Run `xcodebuild test ... -resultBundlePath iosApp/build/ui.xcresult` (full command in project.yml), then `xcrun xcresulttool export attachments --path iosApp/build/ui.xcresult --output-path <dir>`. Add steps there for later tasks. Wait ~8 s after a swipe before tapping: iOS fling momentum eats the first tap.
- iOS `Logger.d` goes nowhere visible (not console, not app.log); app.log only has info and up. Ktor request/response logging does reach `simctl launch --console-pty`.
- Shared UI often uses `getPlatform() == Platform.Android` to mean "phone". SearchScreen now uses `!= Platform.Desktop`; others remain (SettingScreen, NowPlaying* player styles, ImmersiveShared/OutputSheet) and should get the same treatment when their phase comes up (mostly phase 4).
- Home card subtitles that look clipped/shifted are basicMarquee mid-scroll (same on Android); they rest aligned after 3 runs.
- iOS-only tests: `./gradlew :kotlinYtmusicScraper:iosSimulatorArm64Test` (src/iosTest, e.g. QuickJsIosTest). No network.
- PoToken self-test: `SIMCTL_CHILD_LIMUSIC_SELFTEST_POT=1 xcrun simctl launch --console-pty booted com.raymond.limusic` mints a pair 3 s after start (iOS Extractor.init) and logs `PoToken self-test: ...` to app.log (Application Support/logs). No `timeout` on macOS: wrap with `perl -e 'alarm 45; exec @ARGV'`. Extend the same hook for 3.3.
- Stream self-test (3.3): `SIMCTL_CHILD_LIMUSIC_SELFTEST_STREAM=1` (or `=<videoId>`) runs composeApp iosMain `StreamSelfTest.kt` 3 s after start: `StreamRepository.getStream` as the player calls it, then a 4 KB GET (expects HTTP 200 + `ftyp`) and an `AVURLAsset` playable check. app.log gets `Stream self-test: PLAYABLE (...)`, plus the full URL in debug builds. Reuse it to check stream changes before 4.1 lands.
- AVPlayer (4.1): `AvPlayerAdapter` in core/data iosMain `mediaservice/AvPlayerAdapter.kt`, given a `StreamUrlResolver` (`streamRepositoryResolver`: fresh saved format URL unless 403, else getStream; "Video"-prefixed ids play audio; `file:` URIs pass through). It keeps the playlist itself (index, simple shuffle order, repeat modes, auto-advance) and resolves an entry only when it becomes current. Main thread only; state/playing/loading come from a 250 ms poll. A failed item is re-resolved once (`invalidateFormat`), then reported as PlayerError. Koin provides it as `MediaPlayerInterface` (Loader.ios.kt). Its `setQueue` keeps the loaded song when it is still current (the handler re-sends the whole queue on every change).
- Player self-test: `SIMCTL_CHILD_LIMUSIC_SELFTEST_PLAYER=1` (or `=<videoId>`) runs composeApp iosMain `PlayerSelfTest.kt`: play, seek 60 s, pause, resume, seek to end-5 s; app.log gets `Player self-test: PASS/FAIL` and `avDiagnostics()` lines. Wrap the launch with `perl -e 'alarm 150; exec @ARGV'`.
- Handler (4.2): `MediaServiceHandlerImpl` moved from androidMain to core/data commonMain unchanged except for three expect/actual hooks in `PlatformMediaHooks.kt` (elapsedRealtime, isAppInForeground, system-EQ broadcast; no-op EQ on iOS). Upstream edits to the Android file need applying at the new path. It gets its player from Koin. After an unrecoverable player error it pauses (as on Android), so Next then moves without playing.
- Queue self-test: `SIMCTL_CHILD_LIMUSIC_SELFTEST_QUEUE=1` runs composeApp iosMain `QueueSelfTest.kt` through the handler: 3-song queue, Next, Next, SkipToPrevious, Previous (restart, then back), auto-advance at the end; `Queue self-test: PASS/FAIL` in app.log. Same `perl -e 'alarm 200; ...'` wrapper.
- Audio session (4.3): `PlaybackAudioSession` (core/data iosMain mediaservice) is owned by `AvPlayerAdapter`: category playback set at start, activated whenever playWhenReady turns true, deactivated (notify others) on stop/release. Interruptions pause; when they end with ShouldResume and we were playing, it resumes. Route change OldDeviceUnavailable (headphones out) pauses, like Android's becoming noisy. Media-services reset re-applies the category. `UIBackgroundModes: audio` is in iosApp/iosApp/Info.plist.
- Background self-test: `SIMCTL_CHILD_LIMUSIC_SELFTEST_BACKGROUND=1` runs composeApp iosMain `BackgroundSelfTest.kt`: plays, logs position every 5 s for 45 s, PASS if ≥20 s played while backgrounded. Background the app ~20 s after launch with `xcrun simctl launch booted com.apple.Preferences`. Wrap with `perl -e 'alarm 90; ...'`.
- Lock screen (4.4): `NowPlayingCenter` (core/data iosMain mediaservice, Koin single, started in `startLimusic()`) is a `MediaPlayerListener` on the handler's player. It sets MPNowPlayingInfoCenter on item change, timeline change, play/pause, state change and seek (rate 0 when not playing; iOS moves the scrubber itself), and loads the artwork with NSURLSession (http upgraded to https for ATS; a failed load is retried on the next update). Remote commands: play, pause and seek go to the player, next/previous go through `handler.onPlayerEvent` (Previous restarts after 3 s), as on Android. ±15 s skip commands are disabled so the lock screen shows next/previous. No like/shuffle/repeat commands (Android's notification has them).
- Now playing self-test: `SIMCTL_CHILD_LIMUSIC_SELFTEST_NOWPLAYING=1` runs composeApp iosMain `NowPlayingSelfTest.kt`: 2-song queue, checks the info (title, duration, rate, artwork), then runs the remote-command code (pause, toggle, seek 60 s, next, previous); `Now playing self-test: PASS/FAIL` in app.log. Wrap with `perl -e 'alarm 150; ...'`. It can't press the real lock screen buttons; do that by hand in 4.5.
- Device (4.5a): `DEVELOPMENT_TEAM: 42J5WW47DF` (Personal Team) is in iosApp/project.yml project settings. Build: `cd iosApp && xcodebuild -project iosApp.xcodeproj -scheme iosApp -configuration Debug -destination 'id=00008130-0001705A3C90001C' -derivedDataPath build -allowProvisioningUpdates build -quiet` (~6 min cold); install: `xcrun devicectl device install app --device 00008130-0001705A3C90001C build/Build/Products/Debug-iphoneos/Limusic.app`; launch: `xcrun devicectl device process launch --device <udid> com.raymond.limusic` (add `--console` for output; env vars for self-tests via `--environment-variables '{"LIMUSIC_SELFTEST_PLAYER":"1"}'`). Personal Team profiles expire after 7 days: rebuild and reinstall then.
- `AppVisible` (`:common`) on iOS is driven by `trackAppVisibility()` (composeApp iosMain AppVisibility.kt) from UIApplication notifications; inactive (Control Center, banners) still counts as visible, only background turns it off. ListenTogetherClient also reads it.
- Quick run check: install the built .app, `xcrun simctl launch --console-pty booted com.raymond.limusic`, and grep the output for `Uncaught Kotlin exception`.
- App icon (4.7): `iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png`, single-size universal icon; `ASSETCATALOG_COMPILER_APPICON_NAME: AppIcon` in project.yml. Made with a CoreGraphics Swift script (no PIL/ImageMagick here): scale so the logo's visible (alpha) box is 70% of 1024 px, centre that box, draw on opaque black, write PNG without alpha. iOS rounds the corners itself.
- Profiling on the iPhone (4.9): build Release signed for the device (`linkReleaseFrameworkIosArm64` with `--no-daemon -Dorg.gradle.jvmargs="-Xmx10g -XX:+UseParallelGC"`, then the 4.5a xcodebuild with `-configuration Release`; Personal Team signing keeps get-task-allow). A long-lived Gradle daemon ran out of heap on the second Release link (old gen full, 30 min in GC), hence `--no-daemon`. `xctrace record --attach` couldn't find the process, so record everything: `xcrun xctrace record --template 'Time Profiler' --instrument 'Core Animation FPS' --instrument 'GPU' --instrument 'Thermal State' --device <udid> --all-processes --time-limit 20s --output x.trace`, then `xcrun xctrace export --input x.trace --xpath '/trace-toc/run[@number="1"]/data/table[@schema="time-profile"]'` (also `metal-gpu-intervals` for per-process GPU time and frames, `core-animation-fps-estimate`). The XML dedupes with id/ref attributes. Core Animation FPS read 60 throughout while the app rendered 120; count the app's frames from `metal-gpu-intervals`. A title marquee (basicMarquee, 3 runs) keeps 120 fps for the first ~30 s after opening the player: wait it out before recording.
- Unsigned .ipa (4.8): `scripts/build-ipa.sh` → `iosApp/build/ipa/Limusic.ipa` (gitignored). xcodegen generate, then `linkReleaseFrameworkIosArm64` with `-Xmx8g --no-daemon` (a kept daemon thrashed in full GC on the next .ipa, 4.10) (the Release K/N link runs out of heap at gradle.properties' 5 GB; override with `IPA_GRADLE_XMX=10g`), then xcodebuild Release for `generic/platform=iOS` with CODE_SIGNING_ALLOWED=NO into `iosApp/build` (shared derived data with the device builds), Payload/ zipped with ditto. A cold run is slow (the Release K/N link dominates); the .ipa is ~31 MB. SideStore re-signs it on install; sideloaded apps on a free account still expire after 7 days unless SideStore refreshes them.
- Sign-in (5.1): composeApp iosMain `expect/ui/Cookies.ios.kt`: `PlatformWebView` is a WKWebView in `UIKitView` on `WKWebsiteDataStore.defaultDataStore()` (persistent, like Android's WebView, so Sign out then in goes straight through). The cookie store only answers async on main, so `getCookie` reads a snapshot (`WebCookieJar`) kept current by a `WKHTTPCookieStoreObserver`, a refresh before every `onPageFinished`, and a refresh on each read (LogInScreen polls 6x). `removeAllCookies` removes `WKWebsiteDataTypeCookies` only. User agent: Android sends its WebView's default (which says Mobile Safari, no tweak); WKWebView's default lacks `Version/… Safari/…`, so `applicationNameForUserAgent` is set to `Version/<iOS major.minor> Mobile/15E148 Safari/604.1`, making it Mobile Safari's string. `freshYouTubeJar` (viewModel/YouTubeAccounts.ios.kt): hidden 1x1 WKWebView in the key window, same config, loads music.youtube.com, polls the jar 8x500 ms. Storage: the jar lives where Android keeps it (DataStore `cookie` + Room `GoogleAccountEntity.cache`, both in Application Support, encrypted at rest by iOS Data Protection's default class). Keychain would mean changing the shared DataStoreManager/Room code, so it wasn't done. No cookie values are logged.

## Known issues

- AVFoundation reports twice the real duration for googlevideo itag 140 (item and audio track both say 426 s for a 213 s song; 3.3/4.1). `AvPlayerAdapter` takes the length from the URL's `dur` parameter and ends the item when the position reaches it ("reached dur" in app.log); AV's own end notification is the fallback for URLs without `dur`. Checked by ear on the iPhone (4.5b): seeks land where YouTube's do and songs play to their real end.
- Lock screen info lags the player by up to 250 ms (its poll) after a track change.
- `AvPlayerAdapter` ignores pitch (only speed via `defaultRate`), crossfade, skip silence and EQ; `audioSessionId` is unset; no video.

- In-app updater: `inAppUpdatesSupported` (composeApp expect/AppUpdate.kt) is false on iOS, so `Updater.findUpdate` returns null: no banner, and Settings > Check for updates says up to date. The update settings rows still show on iOS.

- `createBrotliEncoder()` is now nullable; iOS returns null, so `brotli()` (called by Ytmusic and AppleMusicApi) registers nothing there and requests ask for gzip/deflate only.

- `Extractor` on iOS (core/service/kotlinYtmusicScraper/src/iosMain/.../extractor/Extractor.ios.kt): `cipher` is the shared FaradayCipherEngine on a 32 MB-stack NSThread (`LargeStackThreadDispatcher`; player id saved in Caches/player_id.txt). `logIn` no-op (no PipePipe on iOS), `liveHlsUrl` null (no PipePipe/BravePipe; live HLS still comes from the /player response). QuickJS on iOS reaches ~770 JS frames before its 8 MB guard raises a clean "stack overflow" (on a default 512 KB thread it dies with SIGBUS); that is deep enough: in 3.3 the real n-transform ran and googlevideo served the WEB_REMIX URL. `isConnectFailure` on iOS always returns false (Ytmusic.ios.kt).

- PoTokens on iOS (iosMain `WebPoTokenMinter.ios.kt`, a copy of the Android minter with WKWebView + Ktor plumbing; keep the two in step). In the simulator every bootstrap's integrity token is 65-66 bytes, just over the 64-byte accepted class, so all 8 re-rolls run (~4 s on a new session) and a rejected-class token is used. 3.3: googlevideo accepted it on the first song (WEB_REMIX · PoToken, itag 140) but answered 403 on the next one; the minter re-rolled and VISIONOS played it, so the fallback chain works. Expect WEB_REMIX to come and go in the simulator. Works on the real iPhone (4.5b). The view is added invisibly to the key window so WebKit doesn't throttle setInterval; a CSP meta tag stands in for Android's blockNetworkLoads.

- Japanese/Chinese romanization on iOS returns null (no-op; core/service/lyricsService/src/iosMain/.../PlatformRomanizer.ios.kt). Not a TODO() crash, lines are left as is.

- `:data` iOS stubs (core/data/src/iosMain/...): idle DownloadHandler/CacheRepository (see Notes); proxy auth is a no-op; `getCookies` returns empty (it only feeds the yt-dlp Netscape cookie file, unused on iOS; keeps cookies out of a second file); `unzipEntries` (Spotify export zip) is `TODO()` (5.5, okio `openZip` may do).
- SpotifyImport catches `okio.IOException`; on iOS Ktor's network errors are `kotlinx.io.IOException`, so those may be misclassified there. StreamRepositoryImpl now uses `kotlinx.io.IOException` (same class as java.io on Android).

- iOS `isSeparableScript` / `isLeftToRight` (composeApp iosMain TextUnicode.ios.kt) approximate java's UnicodeScript / Bidi with code point ranges.
- Pre-existing, not from the port: `:composeApp:testAndroidHostTest` has 1 failing test, AppearanceTest (expected DEFAULT, was TOKYO_NIGHT); fails on 64223cb3 too.

- composeApp iOS actuals (composeApp/src/iosMain/...), 1.10. Real: getPlatform, deviceSummary, copyToClipboard, openUrl, Bitmap encode/decode (Skia), getScreenSizeInfo, KeepScreenOn, getPackageName, getFileDir (Application Support), readPickedFile (okio path), pickedFileName, deleteFontFile.
  `TODO()`: only `backupNative` / `restoreNative` (SettingsViewModel.ios.kt); both run in runCatching, so the user sees the "failed" toast.
  Safe defaults, still to implement:
  - Share/files (5.3/5.5): `shareUrl` no-op; `saveImageToDevice`/`shareImage` return false; file/folder/photo pickers report "cancelled" (null); `persistPickedImage`, `importFontFile`, `fileFontFamily` return null.
  - Video (phase 4): `MediaPlayerView*` draw an empty Box; aspect ratio null; hasPicture false; `rememberIsInPipMode` false.
  - Theme/UI: no dynamic colour (default light/dark); SystemBarAppearanceEffect, PlatformBackHandler (no swipe-back yet), KeepScreenBright, FullScreenRotationImmersive (callbacks only), HorizontalScrollBar are no-ops; `currentOrientation` UNSPECIFIED; `toReadableBitmap` returns the bitmap as is; `encodeQr` null.
  - Device: `rememberDeviceVolumeController` null; `calculateDataFraction` null; `changeLanguageNative`, `pickAudioFilesNative` no-ops; notification and save-image permissions report granted.
  - Out of scope: cast (none), QR camera (no camera, permission denied), EQ launcher no-op, updater (`downloadAndInstallApk` null, `preferredAbi` "").

## Log (last 10)

2026-12-14  4.3  PlaybackAudioSession (category playback, activate on play, interruption pause/resume, headphones-out pause, media-services reset) in AvPlayerAdapter; UIBackgroundModes audio; background self-test PASS in sim (25 s played backgrounded); data+composeApp iOS compile, assembleDebug OK, host tests 75/76 (AppearanceTest pre-existing)
2026-12-14  4.4  NowPlayingCenter (MPNowPlayingInfoCenter + MPRemoteCommandCenter: play/pause/toggle/next/previous/scrub, artwork via NSURLSession) started at launch; now playing self-test PASS in sim; data+composeApp iOS compile, assembleDebug OK, host tests: data OK, composeApp 75/76 (AppearanceTest pre-existing)
2026-12-14  4.5a  DEVELOPMENT_TEAM in project.yml; Debug build signed (Personal Team) and installed on the iPhone via devicectl; launch refused until the profile is trusted on the phone (4.5b)
2026-12-14  4.6  lyrics lag on iOS: AppVisible was never set on iOS, so the handler's position tick ran at 1 s; trackAppVisibility() (UIApplication notifications) gives 50 ms in foreground, 1 s in background; 4.5b: background, locked auto-advance and lock screen controls confirmed on the iPhone; built, installed and launched on the iPhone
2026-12-14  4.5b  checked by hand on the iPhone: seek accuracy, songs play to their real end, AirPods buttons, interruptions (timer/Siri/calls), headphones out pauses, PoToken/WEB_REMIX on device; phase 4 done
2026-12-14  4.7  iOS app icon: app_icon.png on black, logo 70% width, opaque 1024 px in Assets.xcassets/AppIcon (project.yml); xcodegen + device build, installed and launched on the iPhone; 4.6 lyrics confirmed by ear
2026-12-14  4.8  scripts/build-ipa.sh: xcodegen + unsigned Release build (CODE_SIGNING_ALLOWED=NO) zipped to iosApp/build/ipa/Limusic.ipa (31 MB, arm64, unsigned); Release K/N link needed -Xmx8g (OOM at 5 GB); no Kotlin changed, so no Gradle checks
2026-12-15  4.9  energy: position read only where shown (shell, Classic, M3 toolbar, mini player), Classic frost pre-blurred on iOS (real Skia coverPreBlurTransformation, fixes Immersive too), lyric sweep/glow without per-frame paragraph re-layout on iOS, seek bar 30 fps on iOS; composeApp iOS compile + assembleDebug OK, host tests 75/76 (AppearanceTest pre-existing); Release on the iPhone: CPU 13.7→11.5 s/20 s and GPU 71→50% with lyrics, 5.3 s and 18% at ~39 fps without; Android unchanged
2026-12-15  4.10  no playback in LiveContainer: visitor id refused by VISIONOS (400 FAILED_PRECONDITION, ~1 in 20 fresh ids) and kept for good; replaced once on that answer and saved (onVisitorDataRenewed); sim check with the phone's id: replaced, plays; scraper+data host tests, iOS compile, assembleDebug OK
2026-12-15  5.1  iOS sign-in: WKWebView PlatformWebView (default persistent store, Safari user agent like Android's WebView default), cookie manager over WKHTTPCookieStore (observed snapshot), freshYouTubeJar in a hidden WKWebView; composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing); Debug built and installed on the iPhone, launch refused until the dev profile is trusted on the phone
