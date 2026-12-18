# iOS port: history (phases 0–5)

Moved out of `PROGRESS.md` on 2026-12-17. Kept verbatim: the task list as it stood, with the notes and measurements each task left. How things work now is in `docs/ios-notes.md`; current status is in `PROGRESS.md`.

## State at the end of phase 5 (2026-12-16)

iOS build: every shared module compiles for iosSimulatorArm64; iosApp shows the real app: Home, search, artist/album/playlist/mood pages load with images (no playback); on-device cipher (QuickJS) runs on iOS; PoTokens mint in a hidden WKWebView; a stream self-test resolves a song's AAC URL and AVFoundation calls it playable; the shared `MediaServiceHandlerImpl` drives `AvPlayerAdapter` (AVPlayer): queue, next/previous, auto-advance and autoplay pass a self-test; audio session (category playback) + background audio mode: playback continues in the background (self-test); lock screen / Control Center show the song (title, artist, artwork, duration, position) and play, pause, next, previous and scrubbing work (self-test); all of the above confirmed by hand on the iPhone (15 Pro Max; UDID in `iosApp/local.env`), 4.5b; app icon (4.7); unsigned Release .ipa for SideStore via `scripts/build-ipa.sh` (4.8); full player cheaper to draw (4.9, branch `energy-fix`)

## Tasks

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
- [x] 5.4 Downloads (split, too big for one session)
  - [x] 5.4a Download engine: iOS `DownloadHandler` in core/data iosMain (resolve like Android: saved format, else getStream(isDownloading) one lookup at a time 3 s apart, PlaybackRefusals respected; 4 MiB Range chunks via Ktor into Application Support/downloads/<videoId>; batched song states, queue progress, remove/release/removeAll, pause, leftovers + reconcile at launch); `CacheRepository` reports the folder; simulator self-test
  - [x] 5.4b Offline playback: the player's resolver plays a downloaded song's file (a retry streams instead); the real length is saved beside it as `<id>.dur` from the URL's `dur` (AVFoundation says twice); cover into Coil's disk cache and lyrics into the lyrics table when a download finishes; simulator self-test
  - [x] 5.4c Downloads, the rest (split, too big for one session)
    - [x] 5.4c1 Network on iOS: `watchConnectivity()` (NWPathMonitor) feeds `Connectivity` and `NetworkCost.expensive`; downloads wait offline and, with Wi-Fi only on, on an expensive network; songs that failed on the network keep their partial file and are retried on reconnect (or at the next launch); simulator self-test
    - [x] 5.4c2 Downloads that outlive the app in front: a continued processing task (iOS 26+) asked for while downloads run in front, else a UIKit background task on leaving; the queue is held when the time is up and goes on when the app is back; finish notification (UNUserNotificationCenter, done/failed counts like Android's); simulator self-test
    - [x] 5.4c3 Twins (Android's mergeTwins) and the backfill of covers/lyrics for songs downloaded before they were saved (Android's saveMissing, waits for a network via `Connectivity`)
  - [x] 5.4d Downloads confirmed by hand on the iPhone by the user: downloading, offline playback (airplane mode), continuing in the background, Wi-Fi only and mobile data, resume after the app is closed, finish notification. Not yet tried: twins, a reconnect mid-download, the new offline toast.
- [x] 5.5 Hide Spotify import and the pitch row on iOS (AvPlayerAdapter ignores pitch; Spotify import's zip unpacking is `TODO()` there)
