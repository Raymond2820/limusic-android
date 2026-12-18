# iOS port: progress

Read this at the start of every session. Update it at the end of every task.
Keep it short: move finished tasks to the Log as one line, keep only the last 10 log lines.

## Current state

- Phase: phases 0–5 done. Phase 7 (audio engine) on branch `audio-engine`: design in `docs/audio-engine.md`, tasks below; 7.1 proof PASS on simulator and iPhone.
- Android build: passes (assembleDebug, 2026-12-18)
- iOS build: the full app runs on the iPhone (15 Pro Max; UDID in `iosApp/local.env`): browse, search, sign-in, playback with background audio and lock screen, lyrics (romanized), share, downloads and offline play, app icon; unsigned Release .ipa via `scripts/build-ipa.sh`. Full detail at the end of phase 5: `docs/ios-history.md`.
- In progress: none

## Next up

7.2 Baselines and the energy gate (Release on the iPhone).

## Tasks

Each task should fit in one session. If one turns out bigger, split it here before starting.

Phases 0–5 (iOS targets, launch, streams, playback, the rest) done 2026-12-16; the task list with each task's notes and measurements is in `docs/ios-history.md`.

### Phase 7: audio engine (branch `audio-engine`)
Design: `docs/audio-engine.md` (approach A, AVAudioEngine on local files filled fragment by fragment). Rules for every task: `AvPlayerAdapter` is not edited; Standard stays the default until 7.15; shared code only as listed in the design's table; Android unchanged. Checks for every task that touches code: `:data` (and `:composeApp` if touched) `compileKotlinIosSimulatorArm64`, `:androidApp:assembleDebug`, host tests of touched modules (composeApp 75/76 expected, AppearanceTest pre-existing), plus the task's own "done when".

- [x] 7.1 Engine proof, not wired into the app: `EngineProofSelfTest` (`LIMUSIC_SELFTEST_ENGINE_PROOF=1`) builds a bare graph (player node → EQ → time-pitch → output) and plays (a) a downloaded file, (b) a stream fetched as 256 KB head + the rest, scheduled fragment by fragment. Play, pause/resume, seek 60 s, seek to end−5 s, ends on its own. Logs AVAudioFile's length against `dur`, the splice frames, the heard position against the expected one, head/whole fetch times, and the layout of the URL from each client the chain returns (WEB_REMIX, VISIONOS, TVHTML5_SIMPLY if reachable).
  Done when: PASS in the simulator **and** on the iPhone (devicectl launch with the env var); the Mac probe's results (real length, fragment-aligned open, bit-exact splice) hold on iOS; no app path changed. **Gate:** if AVAudioFile can't read these files on iOS, stop and revisit the design (B or our own demuxer) with the user.
- [ ] 7.2 Baselines and the energy gate, on the iPhone, Release: `scripts/cpu-by-process.sh` (sums an exported time profile per process: app + media daemons). Standard: P1 (locked, 3 × 60 s), P5, P9, start delay of 10 cold songs on Wi-Fi and cellular. The 7.1 proof graph: P1 and its start delay. Numbers into `docs/audio-engine.md` (Measurements).
  Done when: numbers written; P1 for the bare engine within target (else stop and decide with the user, risk R1); start-delay targets met (else add a task to shrink the first request).
- [ ] 7.3 `RangeFetcher` out of `IosDownloadHandler.fetch` (same behaviour), `Mp4Fragments`, `ProgressiveFetch` (chunk plan) and `EngineCache` (Caches/engine, LRU 100 MB).
  Done when: `:data:iosSimulatorArm64Test` (new iosTest: fragment walk on fixture bytes, chunk plan, LRU) passes; DownloadSelfTest and DownloadTwinSelfTest still PASS in the simulator.
- [ ] 7.4 `EnginePlayerAdapter` core: `EngineQueue` (copy of AvPlayerAdapter's queue logic), one deck, `TrackSource` (download / cache / growing .part), play/pause/seek/stop, state/loading/playing poll, end at the real end, BUFFERING when running dry, 403/410 renew, retry without the cached file, errors 2004/2005; `StreamDeck` for HLS/live; picked in Loader.ios.kt by `LIMUSIC_ENGINE=advanced` only (no UI yet).
  Done when: PlayerSelfTest and QueueSelfTest PASS with `LIMUSIC_ENGINE=advanced` and still PASS without it; `ENGINE_START` self-test logs start times.
- [ ] 7.5 The switch: `AudioEngineChoice` (NSUserDefaults `limusic.audioEngine`, env override, launch canary that reverts to Standard after two failed starts); Settings row "Audio engine" (iOS only, restart hint, new strings); composeApp `expect audioFeatures()` with Android actual = today; on iOS Standard hides EQ, crossfade and pitch rows (pitch still hidden on Advanced until 7.10).
  Done when: switching in Settings and relaunching changes the engine (app.log says which); a planted canary reverts to Standard; Android settings screen unchanged (assembleDebug, compare by reading the diff); simulator walkthrough screenshot of the row.
- [ ] 7.6 Session and system on Advanced: interruptions (engine restart), headphones out, `AVAudioEngineConfigurationChange` (rebuild, reschedule from the heard position), media services reset, engine kept running between songs while playing, engine paused 1 s after a pause, lock screen through the unchanged NowPlayingCenter.
  Done when: BackgroundSelfTest and NowPlayingSelfTest PASS on Advanced in the simulator; on the iPhone by hand: the whole 4.5b list on Advanced (background, auto-advance while locked, lock screen and Control Center, scrubbing, AirPods buttons, call/Siri/timer, headphones out, AirPods connected and removed mid-song, offline download).
- [ ] 7.7 Heard position: latency compensation (`outputPresentationLatency` + I/O buffer, × speed; session `outputLatency` as fallback), components logged per route.
  Done when: logged values for speaker, wired (if available) and AirPods; lyrics by ear indistinguishable from Standard on speaker and AirPods (same song, switch engines); lock-screen position matches the app.
- [ ] 7.8 Prefetch and gapless: resolve the next at 30 s / 60 s left, head fetch at max(45 s, crossfade + 15 s) left, gapless join on the same deck, transition on `.dataPlayedBack`, previous song from cache, bytes per song logged.
  Done when: `ENGINE_GAPLESS` self-test (3 songs: no gap > 20 ms, each transition reported once, auto-advance in the background) PASS in the simulator; on the iPhone a locked album plays through; P8 met.
- [ ] 7.9 Equalizer and AutoEq on Advanced: `AVAudioUnitEQ` mapping (parametric, 1.0 octave, preamp = globalGain, bypass when flat), EQ rows shown on Advanced.
  Done when: iosTest renders tones offline through the EQ and matches Android's RBJ curve (±0.5 dB at the 10 centres, ±1 dB between) for 3 presets and one AutoEq profile; on the iPhone by ear: presets, an AutoEq profile, live band changes without clicks, switch off → flat; P2 met.
- [ ] 7.10 Speed and pitch: `AVAudioUnitTimePitch` (rate, cents), bypass at 1×/0, pitch row back on Advanced (`audioFeatures().pitch`).
  Done when: `ENGINE_FX` self-test: 60 s of song at 1.5× takes 40 s ±0.2 s of wall time, position stays in song time, pitch ±12 applied; on the iPhone by ear: pitch without tempo change, speed without pitch change, lyrics in sync at 0.75× and 1.5×; P3 met.
- [ ] 7.11 Crossfade on Advanced: second deck, start frame and `play(at:)`, 50 ms linear ramp, transition at fade start, album skip, Listen Together suppression, repeat-one, cut on pause/seek/skip/new queue; crossfade rows shown on Advanced.
  Done when: iosTest for the start-frame maths; `ENGINE_CROSSFADE` self-test (fade starts within 10 ms of its frame, one transition, outgoing deck stopped after the fade, a seek mid-fade keeps the incoming song) PASS; on the iPhone locked: 3 fades at 3 s and 10 s, an album with skip-inside-albums, a manual skip cuts.
- [ ] 7.12 Normalization on Advanced: Android's `loudnessGain` (iOS copy), per-deck gain, limiter only while boosting, Normalize row on iOS (Advanced).
  Done when: iosTest renders a full-scale signal at +6 dB offline and no sample exceeds 0 dBFS; two songs with different `loudnessDb` crossfade, each with its own gain (self-test log); by ear on the iPhone.
- 7.13 Skip silence: skipped for now (decided 2026-12-18); the row stays hidden on iOS. If it comes back: pre-scan per fragment, schedule around silences of ≥ 2 s below −60 dBFS, 20 ms edge ramps (design, Skip silence).
- [ ] 7.14 Performance pass, Release on the iPhone: P1–P9 against 7.2's baselines, tune the I/O buffer duration and bypasses, fix what misses.
  Done when: every target met or the miss written down with its numbers and agreed with the user; thermal Nominal throughout; lyrics still in sync after tuning.
- [ ] 7.15 Full test and decision: Release .ipa (`scripts/build-ipa.sh`) installed on the iPhone, Advanced selected: the 4.5b list, downloads/offline, EQ/AutoEq, pitch, crossfade, normalization, lyrics, a day of normal use. Then decide with the user whether Advanced becomes the default (Standard stays selectable either way).
  Done when: checklist confirmed by the user; decision logged; if yes, the default flipped (one line in `AudioEngineChoice`) and the Known issues updated.

### Out of scope for now
CarPlay, home-screen widget, Cast/AirPlay, QR scanner, in-app updater. (Equalizer, crossfade and pitch: phase 7.)
- Native iOS look (SwiftUI tab bar, Liquid Glass): tried as phase 6 and abandoned on 2026-12-17; don't propose it again unless I ask.

## Notes and decisions

Phase 7 decisions (2026-12-18): under the Standard engine the EQ, crossfade and pitch rows are hidden on iOS (they do nothing there; playback unchanged), done in 7.5. Skip silence on iOS (7.13) is skipped for now.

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
- Pre-existing, not from the port: the Skip silence setting reaches no player on Android (`MediaServiceHandlerImpl` reads `skipSilent` into a field it never uses; nothing sets `skipSilenceEnabled`). Found while planning phase 7; not fixed on this branch.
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

2026-12-18  7.1  engine proof: `EngineProof` (data iosMain mediaservice/engine, not wired in) + `LIMUSIC_SELFTEST_ENGINE_PROOF` PASS in the simulator and on the iPhone: real length (−48 ms vs dur), fragment-aligned head (256 KB → 2 fragments) opens and plays, 3 splices join exactly (some packets decode differently on every read, AAC noise substitution, so compared against a second straight read; docs/audio-engine.md), heard position ±8 ms, pause/seek/end OK, iPhone start: head 94 ms, first render 103 ms; WEB_REMIX and VISIONOS layouts identical, TVHTML5 not reachable; data/composeApp iOS compile, assembleDebug OK, data host tests 43/43, composeApp 75/76 (AppearanceTest pre-existing)
2026-12-18  7.0  decisions: hide EQ/crossfade/pitch rows under Standard (7.5); skip 7.13 (skip silence) for now
2026-12-18  7.0  phase 7 designed (docs only): `docs/audio-engine.md` picks AVAudioEngine on local files filled fragment by fragment (a Mac probe on downloaded itag 140 files: AVAudioFile reads the real length, opens fragment-aligned prefixes, splices bit-exact); tasks 7.1–7.15 above
2026-12-17  housekeeping  phase 6 (native iOS look) abandoned, `native-ui` branch deleted (nothing kept); phases 0–5 moved to docs/ios-history.md; phase 7 (audio engine) is the next possible phase
2026-12-16  5.5  hidden on iOS: Spotify import entry in the new-playlist sheet (LibraryScreen passes no onImportSpotify) and the pitch row of the speed/pitch sheet (ModalBottomSheet); Android unchanged; composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4d  downloads confirmed by the user on the iPhone (offline play, background, Wi-Fi only, resume after close, notification); asked for a warning when downloading offline: shared `downloadingToast()` (composeApp utils/DownloadToast.kt, Connectivity.hasNetwork) says "No connection. Downloads will start when you're back online." instead of "Downloading" in the 5 download toasts (Android too); composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing); reinstalled on the iPhone
2026-12-16  5.4c3  iOS twins and backfill: IosDownloadTwins (twin map in Application Support/download_twins.tsv, loaded on first use); IosDownloadHandler twins a song already downloaded as another release (isTwinOf) instead of downloading it, removes/releases twins like Android, untwins a removed copy's twins, merges duplicates at launch (mergeTwins: oldest copy kept, stale twins dropped); saveMissing once a run when downloads may use the network (kept collection covers, song covers, lyrics without YouTube); resolver and cache keys follow twins; DownloadTwinSelfTest (2 launches) PASS and DownloadSelfTest still PASS in the simulator; data/composeApp iOS compile, assembleDebug OK, data host tests 43/43, composeApp 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4c2  iOS background downloads: composeApp iosMain DownloadsInBackground (continued processing task `<bundle id>.downloads` submitted from the front, progress and "x of y" via updateTitle; else UIKit beginBackgroundTask on leaving; expiry holds the queue via BackgroundDownloads.setSuspended, let go when back), finish notification from IosDownloadHandler.batchEnded (done/failed counts, failed titles; 3 new plurals), permission asked at first download in front; DownloadBackgroundSelfTest + DownloadBackgroundUITests (taps Allow, presses Home) PASS in the simulator (UIKit path, notification delivered); data/composeApp iOS compile, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
2026-12-16  5.4c1  iOS network: `watchConnectivity()` in core/common iosMain (NWPathMonitor → Connectivity, NetworkCost.expensive), started in startLimusic; IosDownloadHandler waits offline and on an expensive network with Wi-Fi only (stops in-flight, keeps .part, DownloadQueue.offline/waitingForWifi), keeps a network failure's .part and retries it on Connectivity.reconnects; download self-test extended (Wi-Fi hold, offline cut mid-download, resume) PASS in the simulator; common/data/composeApp iOS compile, common+data host tests, assembleDebug OK
2026-12-16  5.4b  iOS offline playback: streamRepositoryResolver returns the download's file URL first (skipped on retry), AvPlayerAdapter takes the length from `<id>.dur` (written at finish from the URL's `dur`; AV says 563 s for 281.6 s); IosDownloadHandler saves the cover (Coil singleton disk cache, coil added to :data iosMain) and lyrics (Android's saveLyrics) after each download; download self-test extended (plays the file, real length, ends at real end, cover, lyrics) PASS in the simulator; data+composeApp iOS compile, data host tests, assembleDebug OK, composeApp host tests 75/76 (AppearanceTest pre-existing)
