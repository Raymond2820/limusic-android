# iOS port: progress

Read this at the start of every session. Update it at the end of every task.
Keep it short: move finished tasks to the Log as one line, keep only the last 10 log lines.

## Current state

- Phase: 5 (the rest); phase 4 done
- Android build: passes (assembleDebug, 2026-12-16)
- iOS build: every shared module compiles for iosSimulatorArm64; iosApp shows the real app: Home, search, artist/album/playlist/mood pages load with images (no playback); on-device cipher (QuickJS) runs on iOS; PoTokens mint in a hidden WKWebView; a stream self-test resolves a song's AAC URL and AVFoundation calls it playable; the shared `MediaServiceHandlerImpl` drives `AvPlayerAdapter` (AVPlayer): queue, next/previous, auto-advance and autoplay pass a self-test; audio session (category playback) + background audio mode: playback continues in the background (self-test); lock screen / Control Center show the song (title, artist, artwork, duration, position) and play, pause, next, previous and scrubbing work (self-test); all of the above confirmed by hand on the iPhone (15 Pro Max; UDID in `iosApp/local.env`), 4.5b; app icon (4.7); unsigned Release .ipa for SideStore via `scripts/build-ipa.sh` (4.8); full player cheaper to draw (4.9, branch `energy-fix`)
- In progress: 5.4d, waiting on the user. Debug build of upstream-sync (a0be6feb) installed on the iPhone 2026-12-16. Checklist for the user: (1) download a song and an album, watch the queue progress, then play them in airplane mode (cover, lyrics and the right length should show); (2) start a big download, leave the app: it should keep going (continued processing task on iOS 26+, progress shown by the system) and the finish notification should appear; (3) Settings Wi-Fi only on, mobile data only: downloads wait, and go on when back on Wi-Fi; (4) cut the network mid-download, reconnect: it resumes; (5) kill the app mid-queue, reopen: the queue resumes (`resumeLeftovers`); (6) remove a download, and download the same song from another album (twin): no second download. Record results in the 5.4d line and Known issues, then tick it.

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
  - Logs inside LiveContainer: `xcrun devicectl device copy from --device $IOS_DEVICE_UDID --domain-type appDataContainer --domain-identifier $LIVECONTAINER_ID --source "Documents/Data/Application/<LCDataUUID>/Library/Application Support/logs/app.log" --destination app.log` (LCDataUUID from `Documents/Applications/com.raymond.limusic.app/LCAppInfo.plist`; variables from `source iosApp/local.env`).

### Phase 5: the rest (reorder as you like)
- [x] 5.1 Sign-in (WKWebView cookies)
- [x] 5.1b Sign-in confirmed by hand on the iPhone: Google sign-in with 2FA went through (no "browser may not be secure"), playlists and Liked Music loaded, Sign out then in again works. Not yet tried: Add account, the channel picker (several channels), the session refresh (only runs after Google rejects the saved cookie).
- [x] 5.2 Lyrics romanization on iOS: Japanese and Chinese through the system tokenizer (CFStringTokenizer), see docs/ios-notes.md. Confirmed by hand on the iPhone (Debug build via devicectl).
- [x] 5.3 Share: `shareUrl`, `shareImage`, `saveImageToDevice` on iOS (UIActivityViewController; Photos add-only). Not yet tried by hand on the iPhone.
- [ ] 5.4 Downloads (split, too big for one session)
  - [x] 5.4a Download engine: iOS `DownloadHandler` in core/data iosMain (resolve like Android: saved format, else getStream(isDownloading) one lookup at a time 3 s apart, PlaybackRefusals respected; 4 MiB Range chunks via Ktor into Application Support/downloads/<videoId>; batched song states, queue progress, remove/release/removeAll, pause, leftovers + reconcile at launch); `CacheRepository` reports the folder; simulator self-test
  - [x] 5.4b Offline playback: the player's resolver plays a downloaded song's file (a retry streams instead); the real length is saved beside it as `<id>.dur` from the URL's `dur` (AVFoundation says twice); cover into Coil's disk cache and lyrics into the lyrics table when a download finishes; simulator self-test
  - [x] 5.4c Downloads, the rest (split, too big for one session)
    - [x] 5.4c1 Network on iOS: `watchConnectivity()` (NWPathMonitor) feeds `Connectivity` and `NetworkCost.expensive`; downloads wait offline and, with Wi-Fi only on, on an expensive network; songs that failed on the network keep their partial file and are retried on reconnect (or at the next launch); simulator self-test
    - [x] 5.4c2 Downloads that outlive the app in front: a continued processing task (iOS 26+) asked for while downloads run in front, else a UIKit background task on leaving; the queue is held when the time is up and goes on when the app is back; finish notification (UNUserNotificationCenter, done/failed counts like Android's); simulator self-test
    - [x] 5.4c3 Twins (Android's mergeTwins) and the backfill of covers/lyrics for songs downloaded before they were saved (Android's saveMissing, waits for a network via `Connectivity`)
  - [ ] 5.4d Downloads confirmed by hand on the iPhone
- [ ] 5.5 Hide Spotify import and the pitch row on iOS (AvPlayerAdapter ignores pitch; Spotify import's zip unpacking is `TODO()` there)

### Possible future phase: equalizer and crossfade
Not planned. AVPlayer has neither, so both would need new iOS audio code (e.g. AVAudioEngine, or two players for crossfade). Until then they stay out of scope and the Known issues say what is ignored.

### Out of scope for now
CarPlay, home-screen widget, Cast/AirPlay, QR scanner, in-app updater, equalizer, crossfade (the last two: see the possible future phase above).

## Notes and decisions

In `docs/ios-notes.md` (how each part works, build/test/self-test commands). Personal identifiers (device UDID, Team ID, LiveContainer id) are in the gitignored `iosApp/local.env` and `iosApp/Local.xcconfig`; see the top of that file.

## Known issues

- `Connectivity` on iOS (5.4c1) comes from NWPathMonitor: "validated" is just a satisfied path (no captive-portal check like Android's), and the network id is a hash of the path's interfaces and gateways. Nothing drops Ktor's idle connections on a network change yet (Android's `dropIdleConnections` in LimusicApplication).
- AVFoundation reports twice the real duration for googlevideo itag 140 (item and audio track both say 426 s for a 213 s song; 3.3/4.1). `AvPlayerAdapter` takes the length from the URL's `dur` parameter and ends the item when the position reaches it ("reached dur" in app.log); AV's own end notification is the fallback for URLs without `dur`. Checked by ear on the iPhone (4.5b): seeks land where YouTube's do and songs play to their real end.
- Lock screen info lags the player by up to 250 ms (its poll) after a track change.
- `AvPlayerAdapter` ignores pitch (only speed via `defaultRate`), crossfade, skip silence and EQ; `audioSessionId` is unset; no video.

- In-app updater: `inAppUpdatesSupported` (composeApp expect/AppUpdate.kt) is false on iOS, so `Updater.findUpdate` returns null: no banner, and Settings > Check for updates says up to date. The update settings rows still show on iOS.

- `createBrotliEncoder()` is now nullable; iOS returns null, so `brotli()` (called by Ytmusic and AppleMusicApi) registers nothing there and requests ask for gzip/deflate only.

- `Extractor` on iOS (core/service/kotlinYtmusicScraper/src/iosMain/.../extractor/Extractor.ios.kt): `cipher` is the shared FaradayCipherEngine on a 32 MB-stack NSThread (`LargeStackThreadDispatcher`; player id saved in Caches/player_id.txt). `logIn` no-op (no PipePipe on iOS), `liveHlsUrl` null (no PipePipe/BravePipe; live HLS still comes from the /player response). QuickJS on iOS reaches ~770 JS frames before its 8 MB guard raises a clean "stack overflow" (on a default 512 KB thread it dies with SIGBUS); that is deep enough: in 3.3 the real n-transform ran and googlevideo served the WEB_REMIX URL. `isConnectFailure` on iOS always returns false (Ytmusic.ios.kt).

- PoTokens on iOS (iosMain `WebPoTokenMinter.ios.kt`, a copy of the Android minter with WKWebView + Ktor plumbing; keep the two in step). In the simulator every bootstrap's integrity token is 65-66 bytes, just over the 64-byte accepted class, so all 8 re-rolls run (~4 s on a new session) and a rejected-class token is used. 3.3: googlevideo accepted it on the first song (WEB_REMIX · PoToken, itag 140) but answered 403 on the next one; the minter re-rolled and VISIONOS played it, so the fallback chain works. Expect WEB_REMIX to come and go in the simulator. Works on the real iPhone (4.5b). The view is added invisibly to the key window so WebKit doesn't throttle setInterval; a CSP meta tag stands in for Android's blockNetworkLoads.

- Romanization on iOS uses Apple's readings, which differ from Android's kuromoji/pinyin4j in places (明日 "asu" vs "ashita"; pinyin per word, not per syllable). Japanese word breaks are approximated (no parts of speech): e.g. 汗ばんで reads "ase bande", Android "asebande".

- iOS downloads in the background (5.4c2): the simulator refuses the continued processing task (BGTaskScheduler error 1, unavailable), so only the UIKit fallback is tested there; the continued task, its system progress and the ~30 s expiry of the fallback (queue held, goes on when the app is back) are untried until 5.4d on the iPhone. A re-signed bundle id (SideStore) that no longer matches Info.plist's `$(PRODUCT_BUNDLE_IDENTIFIER).downloads` falls back to the UIKit task. The finish notification shows only with the app out of sight, lists failed titles without Android's reasons, and a tap opens the app, not Library > Downloads. Notification permission is asked the first time downloads run in front.
- iOS downloads (5.4a/b/c1): the retry of a song that failed on the network (`failedOnNetwork`) is not covered by the self-test (it only cuts the network before a failure); a queue left by a killed app restarts via `resumeLeftovers`, not yet tried. `CacheRepository` on iOS reports only the download folder (no player or canvas cache). A file without its `.dur` (downloaded before 5.4b, or a URL without `dur`) plays to AVFoundation's doubled length. Saved covers sit in Coil's disk cache under Caches, which iOS may purge; the once-a-run backfill (5.4c3) fetches them again at the next launch with a network.
- iOS twins (5.4c3): kept in Application Support/download_twins.tsv (Android: shared preferences). As on Android, twins queued together both download and the next launch's merge keeps the older copy. The backfill's lyrics lookups for a large library run 3 s apart for songs with no lyrics row, so they may take a while after the first launch.
- `:data` iOS stubs (core/data/src/iosMain/...): proxy auth is a no-op; `getCookies` returns empty (it only feeds the yt-dlp Netscape cookie file, unused on iOS; keeps cookies out of a second file); `unzipEntries` (Spotify export zip) is `TODO()` (unreachable once 5.5 hides Spotify import; okio `openZip` may do if it comes back).
- SpotifyImport catches `okio.IOException`; on iOS Ktor's network errors are `kotlinx.io.IOException`, so those may be misclassified there. StreamRepositoryImpl now uses `kotlinx.io.IOException` (same class as java.io on Android).

- iOS `isSeparableScript` / `isLeftToRight` (composeApp iosMain TextUnicode.ios.kt) approximate java's UnicodeScript / Bidi with code point ranges.
- Pre-existing, not from the port: `:composeApp:testAndroidHostTest` has 1 failing test, AppearanceTest (expected DEFAULT, was TOKYO_NIGHT); fails on 64223cb3 too.

- composeApp iOS actuals (composeApp/src/iosMain/...), 1.10. Real: getPlatform, deviceSummary, copyToClipboard, openUrl, Bitmap encode/decode (Skia), getScreenSizeInfo, KeepScreenOn, getPackageName, getFileDir (Application Support), readPickedFile (okio path), pickedFileName, deleteFontFile.
  `TODO()`: only `backupNative` / `restoreNative` (SettingsViewModel.ios.kt); both run in runCatching, so the user sees the "failed" toast.
  Safe defaults, still to implement:
  - Files: file/folder/photo pickers report "cancelled" (null); `persistPickedImage`, `importFontFile`, `fileFontFamily` return null.
  - Video (phase 4): `MediaPlayerView*` draw an empty Box; aspect ratio null; hasPicture false; `rememberIsInPipMode` false.
  - Theme/UI: no dynamic colour (default light/dark); SystemBarAppearanceEffect, PlatformBackHandler (no swipe-back yet), KeepScreenBright, FullScreenRotationImmersive (callbacks only), HorizontalScrollBar are no-ops; `currentOrientation` UNSPECIFIED; `toReadableBitmap` returns the bitmap as is; `encodeQr` null.
  - Device: `rememberDeviceVolumeController` null; `calculateDataFraction` null; `changeLanguageNative`, `pickAudioFilesNative` no-ops; notification permission reports granted.
  - Out of scope: cast (none), QR camera (no camera, permission denied), EQ launcher no-op, updater (`downloadAndInstallApk` null, `preferredAbi` "").

## Log (last 10)

2026-12-16  5.4d  started: Debug build (a0be6feb) built and installed on the iPhone via devicectl; by-hand checks handed to the user (checklist under In progress)
2026-12-16  5.4c3  iOS twins and backfill: IosDownloadTwins (twin map in Application Support/download_twins.tsv, loaded on first use); IosDownloadHandler twins a song already downloaded as another release (isTwinOf) instead of downloading it, removes/releases twins like Android, untwins a removed copy's twins, merges duplicates at launch (mergeTwins: oldest copy kept, stale twins dropped); saveMissing once a run when downloads may use the network (kept collection covers, song covers, lyrics without YouTube); resolver and cache keys follow twins; DownloadTwinSelfTest (2 launches) PASS and DownloadSelfTest still PASS in the simulator; data/composeApp iOS compile, assembleDebug OK, data host tests 43/43, composeApp 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4c2  iOS background downloads: composeApp iosMain DownloadsInBackground (continued processing task `<bundle id>.downloads` submitted from the front, progress and "x of y" via updateTitle; else UIKit beginBackgroundTask on leaving; expiry holds the queue via BackgroundDownloads.setSuspended, let go when back), finish notification from IosDownloadHandler.batchEnded (done/failed counts, failed titles; 3 new plurals), permission asked at first download in front; DownloadBackgroundSelfTest + DownloadBackgroundUITests (taps Allow, presses Home) PASS in the simulator (UIKit path, notification delivered); data/composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4c1  iOS network: `watchConnectivity()` in core/common iosMain (NWPathMonitor → Connectivity, NetworkCost.expensive), started in startLimusic; IosDownloadHandler waits offline and on an expensive network with Wi-Fi only (stops in-flight, keeps .part, DownloadQueue.offline/waitingForWifi), keeps a network failure's .part and retries it on Connectivity.reconnects; download self-test extended (Wi-Fi hold, offline cut mid-download, resume) PASS in the simulator; common/data/composeApp iOS compile, common+data host tests, assembleDebug OK
2026-12-16  5.4b  iOS offline playback: streamRepositoryResolver returns the download's file URL first (skipped on retry), AvPlayerAdapter takes the length from `<id>.dur` (written at finish from the URL's `dur`; AV says 563 s for 281.6 s); IosDownloadHandler saves the cover (Coil singleton disk cache, coil added to :data iosMain) and lyrics (Android's saveLyrics) after each download; download self-test extended (plays the file, real length, ends at real end, cover, lyrics) PASS in the simulator; data+composeApp iOS compile, data host tests, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
2026-12-15  4.10  no playback in LiveContainer: visitor id refused by VISIONOS (400 FAILED_PRECONDITION, ~1 in 20 fresh ids) and kept for good; replaced once on that answer and saved (onVisitorDataRenewed); sim check with the phone's id: replaced, plays; scraper+data host tests, iOS compile, assembleDebug OK
2026-12-15  5.1  iOS sign-in: WKWebView PlatformWebView (default persistent store, Safari user agent like Android's WebView default), cookie manager over WKHTTPCookieStore (observed snapshot), freshYouTubeJar in a hidden WKWebView; composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing); Debug built and installed on the iPhone, launch refused until the dev profile is trusted on the phone
2026-12-15  5.1b  sign-in confirmed on the iPhone by the user: Google account with 2FA, playlists + Liked Music load, sign out/in works; Add account, channel picker, session refresh not yet exercised
2026-12-15  housekeeping  device UDID, Team ID, LiveContainer id moved to gitignored iosApp/local.env + Local.xcconfig (Signing.xcconfig via project.yml configFiles); Notes and decisions moved to docs/ios-notes.md; phase 5 reworded (5.2 romanization, 5.3 share, 5.5 hide Spotify import + pitch); EQ/crossfade noted as a possible future phase
2026-12-15  5.2  iOS romanization: PlatformRomanizer.ios.kt on CFStringTokenizer (Japanese: Latin reading → hiragana → KanaRomanizer with a surface-based word rule; Chinese: Hant-Hans then word-level pinyin, ü fixed); iosTest 3/3 in the simulator, lyricsService host tests, iOS compile (sim + device), assembleDebug OK
