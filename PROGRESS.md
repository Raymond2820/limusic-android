# iOS port: progress

Read this at the start of every session. Update it at the end of every task.
Keep it short: move finished tasks to the Log as one line, keep only the last 10 log lines.

## Current state

- Phase: phases 0–5 done; nothing planned yet. Phase 7 (audio engine) is the next possible phase.
- Android build: passes (assembleDebug, 2026-12-16)
- iOS build: the full app runs on the iPhone (15 Pro Max; UDID in `iosApp/local.env`): browse, search, sign-in, playback with background audio and lock screen, lyrics (romanized), share, downloads and offline play, app icon; unsigned Release .ipa via `scripts/build-ipa.sh`. Full detail at the end of phase 5: `docs/ios-history.md`.
- In progress: none

## Next up

No unchecked tasks. Plan phase 7 with the user before starting it (break it into tasks here first).

## Tasks

Each task should fit in one session. If one turns out bigger, split it here before starting.

Phases 0–5 (iOS targets, launch, streams, playback, the rest) done 2026-12-16; the task list with each task's notes and measurements is in `docs/ios-history.md`.

### Phase 7 (later): audio engine
Not planned in detail yet. Equalizer, crossfade and pitch through AVAudioEngine (AVPlayer has none of them; crossfade may need two players). Until then the Known issues say what is ignored.

### Out of scope for now
CarPlay, home-screen widget, Cast/AirPlay, QR scanner, in-app updater; equalizer, crossfade and pitch wait for phase 7.
- Native iOS look (SwiftUI tab bar, Liquid Glass): tried as phase 6 and abandoned on 2026-12-17; don't propose it again unless I ask.

## Notes and decisions

In `docs/ios-notes.md` (how each part works, build/test/self-test commands) and `docs/ios-history.md` (phases 0–5). Personal identifiers (device UDID, Team ID, LiveContainer id) are in the gitignored `iosApp/local.env` and `iosApp/Local.xcconfig`; see the top of that file.

## Known issues

- `Connectivity` on iOS (5.4c1) comes from NWPathMonitor: "validated" is just a satisfied path (no captive-portal check like Android's), and the network id is a hash of the path's interfaces and gateways. Nothing drops Ktor's idle connections on a network change yet (Android's `dropIdleConnections` in LimusicApplication).
- AVFoundation reports twice the real duration for googlevideo itag 140 (item and audio track both say 426 s for a 213 s song; 3.3/4.1). `AvPlayerAdapter` takes the length from the URL's `dur` parameter and ends the item when the position reaches it ("reached dur" in app.log); AV's own end notification is the fallback for URLs without `dur`. Checked by ear on the iPhone (4.5b): seeks land where YouTube's do and songs play to their real end.
- Lock screen info lags the player by up to 250 ms (its poll) after a track change.
- `AvPlayerAdapter` ignores pitch (only speed via `defaultRate`; the pitch row of the speed sheet is hidden on iOS, 5.5), crossfade, skip silence and EQ; `audioSessionId` is unset; no video.

- In-app updater: `inAppUpdatesSupported` (composeApp expect/AppUpdate.kt) is false on iOS, so `Updater.findUpdate` returns null: no banner, and Settings > Check for updates says up to date. The update settings rows still show on iOS.

- `createBrotliEncoder()` is now nullable; iOS returns null, so `brotli()` (called by Ytmusic and AppleMusicApi) registers nothing there and requests ask for gzip/deflate only.

- `Extractor` on iOS (core/service/kotlinYtmusicScraper/src/iosMain/.../extractor/Extractor.ios.kt): `cipher` is the shared FaradayCipherEngine on a 32 MB-stack NSThread (`LargeStackThreadDispatcher`; player id saved in Caches/player_id.txt). `logIn` no-op (no PipePipe on iOS), `liveHlsUrl` null (no PipePipe/BravePipe; live HLS still comes from the /player response). QuickJS on iOS reaches ~770 JS frames before its 8 MB guard raises a clean "stack overflow" (on a default 512 KB thread it dies with SIGBUS); that is deep enough: in 3.3 the real n-transform ran and googlevideo served the WEB_REMIX URL. `isConnectFailure` on iOS always returns false (Ytmusic.ios.kt).

- PoTokens on iOS (iosMain `WebPoTokenMinter.ios.kt`, a copy of the Android minter with WKWebView + Ktor plumbing; keep the two in step). In the simulator every bootstrap's integrity token is 65-66 bytes, just over the 64-byte accepted class, so all 8 re-rolls run (~4 s on a new session) and a rejected-class token is used. 3.3: googlevideo accepted it on the first song (WEB_REMIX · PoToken, itag 140) but answered 403 on the next one; the minter re-rolled and VISIONOS played it, so the fallback chain works. Expect WEB_REMIX to come and go in the simulator. Works on the real iPhone (4.5b). The view is added invisibly to the key window so WebKit doesn't throttle setInterval; a CSP meta tag stands in for Android's blockNetworkLoads.

- Romanization on iOS uses Apple's readings, which differ from Android's kuromoji/pinyin4j in places (明日 "asu" vs "ashita"; pinyin per word, not per syllable). Japanese word breaks are approximated (no parts of speech): e.g. 汗ばんで reads "ase bande", Android "asebande".

- iOS downloads in the background (5.4c2): the simulator refuses the continued processing task (BGTaskScheduler error 1, unavailable), so only the UIKit fallback is tested there; the continued task, its system progress and the ~30 s expiry of the fallback (queue held, goes on when the app is back) are untried until 5.4d on the iPhone. A re-signed bundle id (SideStore) that no longer matches Info.plist's `$(PRODUCT_BUNDLE_IDENTIFIER).downloads` falls back to the UIKit task. The finish notification shows only with the app out of sight, lists failed titles without Android's reasons, and a tap opens the app, not Library > Downloads. Notification permission is asked the first time downloads run in front.
- iOS downloads (5.4a/b/c1): the retry of a song that failed on the network (`failedOnNetwork`) is not covered by the self-test (it only cuts the network before a failure); a queue left by a killed app restarts via `resumeLeftovers`, not yet tried. `CacheRepository` on iOS reports only the download folder (no player or canvas cache). A file without its `.dur` (downloaded before 5.4b, or a URL without `dur`) plays to AVFoundation's doubled length. Saved covers sit in Coil's disk cache under Caches, which iOS may purge; the once-a-run backfill (5.4c3) fetches them again at the next launch with a network.
- iOS twins (5.4c3): kept in Application Support/download_twins.tsv (Android: shared preferences). As on Android, twins queued together both download and the next launch's merge keeps the older copy. The backfill's lyrics lookups for a large library run 3 s apart for songs with no lyrics row, so they may take a while after the first launch.
- `:data` iOS stubs (core/data/src/iosMain/...): proxy auth is a no-op; `getCookies` returns empty (it only feeds the yt-dlp Netscape cookie file, unused on iOS; keeps cookies out of a second file); `unzipEntries` (Spotify export zip) is `TODO()`, unreachable: 5.5 hides the import entry in the new-playlist sheet on iOS, and iOS takes no incoming links, so nothing opens the import screen (okio `openZip` may do if it comes back).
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

2026-12-17  housekeeping  phase 6 (native iOS look) abandoned, `native-ui` branch deleted (nothing kept); phases 0–5 moved to docs/ios-history.md; phase 7 (audio engine) is the next possible phase
2026-12-16  5.5  hidden on iOS: Spotify import entry in the new-playlist sheet (LibraryScreen passes no onImportSpotify) and the pitch row of the speed/pitch sheet (ModalBottomSheet); Android unchanged; composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4d  downloads confirmed by the user on the iPhone (offline play, background, Wi-Fi only, resume after close, notification); asked for a warning when downloading offline: shared `downloadingToast()` (composeApp utils/DownloadToast.kt, Connectivity.hasNetwork) says "No connection. Downloads will start when you're back online." instead of "Downloading" in the 5 download toasts (Android too); composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing); reinstalled on the iPhone
2026-12-16  5.4c3  iOS twins and backfill: IosDownloadTwins (twin map in Application Support/download_twins.tsv, loaded on first use); IosDownloadHandler twins a song already downloaded as another release (isTwinOf) instead of downloading it, removes/releases twins like Android, untwins a removed copy's twins, merges duplicates at launch (mergeTwins: oldest copy kept, stale twins dropped); saveMissing once a run when downloads may use the network (kept collection covers, song covers, lyrics without YouTube); resolver and cache keys follow twins; DownloadTwinSelfTest (2 launches) PASS and DownloadSelfTest still PASS in the simulator; data/composeApp iOS compile, assembleDebug OK, data host tests 43/43, composeApp 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4c2  iOS background downloads: composeApp iosMain DownloadsInBackground (continued processing task `<bundle id>.downloads` submitted from the front, progress and "x of y" via updateTitle; else UIKit beginBackgroundTask on leaving; expiry holds the queue via BackgroundDownloads.setSuspended, let go when back), finish notification from IosDownloadHandler.batchEnded (done/failed counts, failed titles; 3 new plurals), permission asked at first download in front; DownloadBackgroundSelfTest + DownloadBackgroundUITests (taps Allow, presses Home) PASS in the simulator (UIKit path, notification delivered); data/composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4c1  iOS network: `watchConnectivity()` in core/common iosMain (NWPathMonitor → Connectivity, NetworkCost.expensive), started in startLimusic; IosDownloadHandler waits offline and on an expensive network with Wi-Fi only (stops in-flight, keeps .part, DownloadQueue.offline/waitingForWifi), keeps a network failure's .part and retries it on Connectivity.reconnects; download self-test extended (Wi-Fi hold, offline cut mid-download, resume) PASS in the simulator; common/data/composeApp iOS compile, common+data host tests, assembleDebug OK
2026-12-16  5.4b  iOS offline playback: streamRepositoryResolver returns the download's file URL first (skipped on retry), AvPlayerAdapter takes the length from `<id>.dur` (written at finish from the URL's `dur`; AV says 563 s for 281.6 s); IosDownloadHandler saves the cover (Coil singleton disk cache, coil added to :data iosMain) and lyrics (Android's saveLyrics) after each download; download self-test extended (plays the file, real length, ends at real end, cover, lyrics) PASS in the simulator; data+composeApp iOS compile, data host tests, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
2026-12-15  4.10  no playback in LiveContainer: visitor id refused by VISIONOS (400 FAILED_PRECONDITION, ~1 in 20 fresh ids) and kept for good; replaced once on that answer and saved (onVisitorDataRenewed); sim check with the phone's id: replaced, plays; scraper+data host tests, iOS compile, assembleDebug OK
2026-12-15  5.1  iOS sign-in: WKWebView PlatformWebView (default persistent store, Safari user agent like Android's WebView default), cookie manager over WKHTTPCookieStore (observed snapshot), freshYouTubeJar in a hidden WKWebView; composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing); Debug built and installed on the iPhone, launch refused until the dev profile is trusted on the phone
2026-12-15  5.1b  sign-in confirmed on the iPhone by the user: Google account with 2FA, playlists + Liked Music load, sign out/in works; Add account, channel picker, session refresh not yet exercised
