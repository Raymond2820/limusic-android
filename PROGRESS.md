# iOS port: progress

Read this at the start of every session. Update it at the end of every task.
Keep it short: when a task is done, move it and its full notes to `docs/ios-history.md` and leave one line in the Log here (under 200 characters). Keep only the last 10 log lines, and replace lines in Current state rather than adding to them.

## Current state

- Phase: 0–5 done; 7 (audio engine, branch `audio-engine`) done (7.13 skipped); 7.15c made Advanced the default. `audio-engine` fast-forwarded into `ios-port` and pushed (2026-12-23). 6 (native look) abandoned. 8 (import, backup, restore; branch `import-backup`) designed (`docs/import-backup.md`); 8.1 pickers done.
- Advanced engine: plays downloads, cache and streams (HLS/live through `StreamDeck`), with gapless, EQ/AutoEq, speed and pitch, crossfade and normalization. Chosen in Settings > Playback > Audio engine (next launch) or by `LIMUSIC_ENGINE`. Advanced is the default since 7.15c (no stored value means Advanced); Standard stays selectable, and two failed starts in a row go back to it.
- Targets on the iPhone (Release): P1–P5 and P7–P9 met; numbers in `docs/audio-engine.md` (Measurements). P6 (start delay) was measured there only on the bare 7.2b graph, not on the finished Advanced engine.
- Not yet checked on the iPhone on Advanced: a live broadcast, wired headphones out, a call in 7.15b (one worked in 7.6b), P6 (start delay) on the finished engine.
- Android build: passes (assembleDebug, 2026-12-23, during 7.15c)
- iOS build: the full app runs on the iPhone (15 Pro Max; UDID in `iosApp/local.env`): browse, search, sign-in, playback with background audio and lock screen, lyrics (romanized), share, downloads and offline play, app icon; unsigned Release .ipa via `scripts/build-ipa.sh`. Full detail at the end of phase 5: `docs/ios-history.md`.
- In progress: none.

## Next up

8.2 Zip on iOS (phase 8, branch `import-backup`).

## Tasks

Each task should fit in one session. If one turns out bigger, split it here before starting.

Phases 0–5 (iOS targets, launch, streams, playback, the rest) done 2026-12-16; the task list with each task's notes and measurements is in `docs/ios-history.md`.

### Phase 7: audio engine (branch `audio-engine`)
Design: `docs/audio-engine.md` (approach A, AVAudioEngine on local files filled fragment by fragment). Rules for every task: `AvPlayerAdapter` is not edited; Standard stayed the default until 7.15c; shared code only as listed in the design's table; Android unchanged. Checks for every task that touches code: `:data` (and `:composeApp` if touched) `compileKotlinIosSimulatorArm64`, `:androidApp:assembleDebug`, host tests of touched modules (composeApp 75/76 expected, AppearanceTest pre-existing), plus the task's own "done when".

7.1–7.12 and 7.14 (a–e) are done; each task's notes are in `docs/ios-history.md`.

- 7.13 Skip silence: skipped for now (decided 2026-12-18); the row stays hidden on iOS. If it comes back: pre-scan per fragment, schedule around silences of ≥ 2 s below −60 dBFS, 20 ms edge ramps (design, Skip silence).
- 7.15 Full test and decision, split 2026-12-23 (it needs a day of use):
  - [x] 7.15a Release on the iPhone and the checklist: `scripts/build-ipa.sh` builds (31 MB .ipa); the same Release signed for the device (4.9 method, profile to 2026-12-29) installed over the app with devicectl, data kept, launches. Not via SideStore: its re-signed copy is a separate app with an empty library. The stored engine is Standard (7.14d's last run). Checklist: `docs/audio-engine.md`, Final check (7.15).
  - [x] 7.15b The checklist by hand (needs the user at the phone): Settings > Playback > Audio engine > Advanced, relaunch from the home screen (app.log `audio engine: advanced`, no `(env)`), then the 14 lines of Final check (7.15) and a day of normal use; then app.log off the phone and the grep listed there. Log each line's result in the history; fix here what misses, or split.
    Done when: the user confirms the list, app.log shows no revert to Standard and no `Uncaught`.
    **Done 2026-12-23:** the user confirmed lines 1–5, 7–12 (one ~22 min session counted as the day of use, at their choice); skipped a call, wired headphones and a live broadcast. app.log: no revert, no `Uncaught`, no `E/`, no dry. Per-line results in `docs/ios-history.md`.
  - [x] 7.15c Decision with the user: does Advanced become the default (Standard stays selectable either way)? If yes, flip the default (one line in `AudioEngineChoice`, its doc comment, and "Standard is still the default" in Current state), update Known issues, run the checks.
    Done when: decision logged; if yes, the default flipped and the checks pass.
    **Done 2026-12-23:** yes (user). `storedAdvanced()` is `!= standard`; a stored choice is kept. Checks pass.

### Phase 8: playlist import, backup and restore (branch `import-backup`)
Design: `docs/import-backup.md`. Decided 2026-12-23 (user): iOS backups don't include downloaded audio; Back up picks a folder first; a restore is staged, applied at the next launch, with a Close Limusic button. Rules for every task: iOS code in iosMain; shared code only as in the design's table (§7); Android unchanged; Info.plist keys as `INFOPLIST_KEY_*` in `iosApp/project.yml` where Xcode has one, else in `iosApp/Info.plist`; no crash on cancel; each failure has its own message. Checks for every task that touches code: `:data` and `:composeApp` `compileKotlinIosSimulatorArm64`, `:androidApp:assembleDebug`, host tests of touched modules (composeApp 75/76 expected, AppearanceTest pre-existing), `:data:iosSimulatorArm64Test` when data iosMain changes, plus the task's own "done when".

- [x] 8.1 Pickers (design §2): open, folder and save pickers; `Caches/picked/` copies; Download location hidden on iOS; Documents shown in Files. **Done 2026-12-23**; notes in `docs/ios-history.md` (Phase 8).
- [ ] 8.2 Zip on iOS (§3): `unzipEntries` via okio `openZip` on a temp file; `ZipWriter` (raw deflate, CRC and sizes in the local header, no Zip64).
  Done when: iosTest round trip and a java.util.zip fixture pass; a zip written on iOS passes `unzip -t` and a host test reads it through `ZipInputStream`.
- [ ] 8.3 Spotify import on iOS (§6): remove the 5.5 gate in `LibraryScreen.kt`; `isIoError` helper in `SpotifyImport`; iosTest on an export fixture; find which IOException DataStore throws on iOS (write it into the design).
  Done when: in the simulator, Library > New playlist > Import from Spotify > choose file previews the fixture's lists and one small playlist imports locally (network); a pasted link previews.
- [ ] 8.4 Backup on iOS (§4): `IosBackup` (`VACUUM INTO` snapshot, DataStore file, `ZipWriter`, `NSFileCoordinator` write into the picked folder, free-space check); hide "Back up downloads" on iOS; strings; `LIMUSIC_SELFTEST_BACKUP`.
  Done when: the self-test passes (entries named as on Android, `user_version` 34, snapshot row counts equal the live ones); a backup saved into the simulator's Files through the picker passes `unzip -t`.
- [ ] 8.5a Restore, check and stage (§5 phase A): zip, size, integrity, version and identity-hash checks (hash table from the schema files, with a test); dry-run migration in staging; DataStore check and the Android-only values; confirmation alert; pre-restore backup in `Documents/Backups` (newest 3); `pending.json`; Close Limusic alert.
  Done when: iosTest invalid-file cases (truncated, no database, damaged page, `user_version` 99, foreign hash) each fail with their message and the live files' SHA-256 is unchanged.
- [ ] 8.5b Restore, apply at launch (§5 phase B): the swap in `startLimusic` before Koin, confirmation after the first database and DataStore read, rollback, crash safety, "Restore finished" / "Restore undone" messages, `restore:` log lines.
  Done when: `LIMUSIC_SELFTEST_RESTORE=1` then `=2` passes the round trip (data matches the backup, pre-restore backup holds the changed data) and a `LIMUSIC_RESTORE_CRASH_AFTER_SWAP=1` run rolls back at the next launch.
- [ ] 8.6 Older versions and bad files end to end: a schema-30 fixture through the real restore (migrates, applies); a corrupt and a newer-version backup through the UI path; check the sign-in web view after restoring another account's backup.
  Done when: the self-test passes all three and app.log shows the `restore:` lines.
- [ ] 8.7 Android round trip on the `Medium_Phone_API_37.0` emulator: an Android debug-app backup (made-up library, signed out) restored in the simulator, then an iOS backup restored on Android (`adb push`, check with `run-as` + sqlite).
  Done when: playlists, likes and settings match both ways; findings in the design; the Android fixture committed to iosTest resources.
- [ ] 8.8 Swipe-back check: see whether edge-swipe back works on iOS now (Compose Navigation's back gesture); update the stale Known issue "PlatformBackHandler (no swipe-back yet)" to say what works and that `PlatformBackHandler` callers are still a no-op.
  Done when: that Known issue line is accurate.
- [ ] 8.9 On the iPhone (needs the user at the phone): device-signed build, data kept (4.9 method). By hand: back up to iCloud Drive or Files; change something; restore (confirm, close, reopen: data matches, pre-restore copy in Files > On My iPhone > Limusic); restore the Android backup from 8.7; import a Spotify export and a link; cancel each picker. Then app.log off the phone.
  Done when: the user confirms the list; app.log has the `restore:` lines and no `Uncaught`.

### Out of scope for now
CarPlay, home-screen widget, Cast/AirPlay, QR scanner, in-app updater. (Equalizer, crossfade and pitch: phase 7.)
- Native iOS look (SwiftUI tab bar, Liquid Glass): tried as phase 6 and abandoned on 2026-12-17; don't propose it again unless I ask.

## Notes and decisions

Phase 7 decisions (2026-12-18): under the Standard engine the EQ, crossfade and pitch rows are hidden on iOS (they do nothing there; playback unchanged), done in 7.5. Skip silence on iOS (7.13) is skipped for now.

In `docs/ios-notes.md` (how each part works, build/test/self-test commands) and `docs/ios-history.md` (phases 0–5, 7.1–7.14). Personal identifiers (device UDID, Team ID, LiveContainer id) are in the gitignored `iosApp/local.env` and `iosApp/Local.xcconfig`; see the top of that file.

## Known issues

- `Connectivity` on iOS (5.4c1) comes from NWPathMonitor: "validated" is just a satisfied path (no captive-portal check like Android's), and the network id is a hash of the path's interfaces and gateways. Nothing drops Ktor's idle connections on a network change yet (Android's `dropIdleConnections` in LimusicApplication).
- AVFoundation reports twice the real duration for googlevideo itag 140 (item and audio track both say 426 s for a 213 s song; 3.3/4.1). `AvPlayerAdapter` takes the length from the URL's `dur` parameter and ends the item when the position reaches it ("reached dur" in app.log); AV's own end notification is the fallback for URLs without `dur`. Checked by ear on the iPhone (4.5b): seeks land where YouTube's do and songs play to their real end.
- Advanced engine (7.4b): a live broadcast on the StreamDeck is untested: no live id at hand resolved (jfKfPfyJRdk is refused by every client, "live stream recording is not available"); only a forced HLS playlist was played. The StreamDeck plays at the set speed but ignores pitch (AVPlayer can't transpose, as on Standard; 7.10a).
- Advanced effect chain (7.14a): a bypassed AVAudioUnitTimePitch still delays the sound by its latency (85 ms) and still renders (~0.6–1.15 s/min on the iPhone, 7.10b), so now the EQ, time-pitch and limiter are in the chain only while they have work. A unit goes in at once, live: for the time-pitch unit that is one gap of its latency (~85 ms) when speed or pitch first leaves 1×/0 mid-song (not yet heard on the iPhone: 7.14c); the EQ has no latency. A unit with nothing left to do stays in, bypassed, until nothing sounds (the next seek, song load, pause long enough for the engine to idle, or engine stop), so going back to 1× mid-song keeps the 85 ms until then. The heard latency is read again on every chain change. The per-deck gain units (bypassed at 0 dB) stay in the chain; their cost is for 7.14b. AVAudioEngine pitfall: disconnecting a unit's output after a new link has taken its bus cuts the new link (silence, then "player did not see an IO cycle" on the next `play()`), so `connectChain` disconnects the units going out first.
- Advanced speed/pitch (7.10a): the handler sends the stored speed and pitch again on every DataStore write (any key, e.g. a seek's saved position), so `player.playbackParameters` set by hand doesn't hold; set them through `DataStoreManager` (as the speed sheet and ENGINE_FX do). A speed change moves the heard position back by up to ~150 ms once (the unit's latency × rate joins the correction).
- Advanced engine (7.4a, checked on the iPhone in 7.14c): on cellular the fetch runs 15–20× real time (whole song in 10–15 s), so plain playback never ran dry. A seek past the fetched part waits (silent) until the sequential fetch gets there; there's no jump-ahead fetch. Logged as `deck: dry at …` / `resumed after N ms dry` (7.14e1): 1383 ms on the iPhone in 7.14e3 (drag to 152 s with 130 s on disk), up to ~7 s estimated in 7.14c. By ear the user couldn't tell.
- Advanced engine (7.6a/7.6b): on the iPhone, interruptions (alarm, Siri, call) and a real configuration change (call: A2DP 48 kHz → HFP 24 kHz → back) worked; a media services reset and wired headphones out are still only simulated. Speaker ↔ AirPods switches post no configuration change (both 48 kHz): the engine follows the route and plays on. After a call the engine started once at the call's 24 kHz and reconnected to 48 kHz 0.2 s later (a brief stretch at the lower rate, not heard). After a route change playback resumes 250 ms later and the player reads paused meanwhile. After an interruption the position may go back by up to 250 ms (the poll's last heard frame, when iOS stopped the engine first).
- Advanced crossfade (7.11a): a fade needs the current song all on disk and the next one's head open before it is due (as gapless); otherwise (slow cellular, a skip into the last seconds) the song ends and the next loads as usual, no fade. A seek into the last 0.3 s gives no fade either. The second deck, made at the first fade, stays attached to the mix with a stopped node; no measurable CPU (7.14c: 6.81 s/min before a fade, 6.69/6.56 after, locked speaker). The ramp is stepped on main (50 ms, as Android); the fade's start is on the sample, its end comes when the old deck plays its last frame (the ramp's last step may be cut by a few %).
- Advanced normalization (7.12): AUPeakLimiter allows a decay of at most 60 ms (Android's release is 100 ms) and its attack is 1 ms, not instant; offline it held a −1 dBFS sine lifted 6 dB at 0.87 peak (−1.2 dBFS), so a lifted loud song sits a little under Android's level at its peaks. On a gapless join the gain changes when the join is heard (`.dataPlayedBack` on main), so the next song's first few ms play at the previous song's gain, a step (Android steps at the item boundary too). A song with no format row (never resolved here) plays at 0 dB, as on Android. The limiter's own latency, when on, is counted through the node's `outputPresentationLatency`. Heard on the iPhone in 7.15b: levels close, no pumping (user).
- Advanced default (7.15c): a phone that stored `standard` (picked it, or the canary reverted) stays on Standard; only an unset choice gets Advanced. Live broadcast, wired headphones out, a call in 7.15b and P6 on the finished engine are still unchecked on Advanced.
- Lock screen info lags the player by up to 250 ms (its poll) after a track change.
- Lock screen artwork is missing offline (7.15b): `NowPlayingCenter.loadArtwork` fetches the thumbnail URL with NSURLSession, not from the saved cover in Coil's cache; both engines. It retries on the next update once online.
- `AvPlayerAdapter` ignores pitch (only speed via `defaultRate`), crossfade, skip silence and EQ, so under Standard `audioFeatures()` hides the EQ and crossfade rows in Settings and the pitch row of the speed sheet (7.5); `audioSessionId` is unset; no video.
- Audio rows on iOS (7.5): `audioFeatures()` shows the EQ row (7.9a), the pitch row (7.10a) the crossfade rows (7.11a) and Normalize volume (7.12, in the iOS Audio group under the engine row) on Advanced; Standard hides all four. The launch canary counts a run that started the engine and was closed before the first buffer rendered as a failed start (two in a row revert to Standard).

- Pickers on iOS (8.1): a picked folder is kept for this run only (no bookmark): after a relaunch, Back up asks for the folder again (by design). Import from Spotify stays hidden until 8.3; Back up and Restore still end in the failed toast until 8.4/8.5. In XCUITest a tap on a folder cell in the picker does nothing; `PickerUITests` finds the file with the picker's Search.

- In-app updater: `inAppUpdatesSupported` (composeApp expect/AppUpdate.kt) is false on iOS, so `Updater.findUpdate` returns null: no banner, and Settings > Check for updates says up to date. The update settings rows still show on iOS.

- `createBrotliEncoder()` is now nullable; iOS returns null, so `brotli()` (called by Ytmusic and AppleMusicApi) registers nothing there and requests ask for gzip/deflate only.

- `Extractor` on iOS (core/service/kotlinYtmusicScraper/src/iosMain/.../extractor/Extractor.ios.kt): `cipher` is the shared FaradayCipherEngine on a 32 MB-stack NSThread (`LargeStackThreadDispatcher`; player id saved in Caches/player_id.txt). `logIn` no-op (no PipePipe on iOS), `liveHlsUrl` null (no PipePipe/BravePipe; live HLS still comes from the /player response). QuickJS on iOS reaches ~770 JS frames before its 8 MB guard raises a clean "stack overflow" (on a default 512 KB thread it dies with SIGBUS); that is deep enough: in 3.3 the real n-transform ran and googlevideo served the WEB_REMIX URL. `isConnectFailure` on iOS always returns false (Ytmusic.ios.kt).

- PoTokens on iOS (iosMain `WebPoTokenMinter.ios.kt`, a copy of the Android minter with WKWebView + Ktor plumbing; keep the two in step). In the simulator every bootstrap's integrity token is 65-66 bytes, just over the 64-byte accepted class, so all 8 re-rolls run (~4 s on a new session) and a rejected-class token is used. 3.3: googlevideo accepted it on the first song (WEB_REMIX · PoToken, itag 140) but answered 403 on the next one; the minter re-rolled and VISIONOS played it, so the fallback chain works. Expect WEB_REMIX to come and go in the simulator. Works on the real iPhone (4.5b). The view is added invisibly to the key window so WebKit doesn't throttle setInterval; a CSP meta tag stands in for Android's blockNetworkLoads.

- Romanization on iOS uses Apple's readings, which differ from Android's kuromoji/pinyin4j in places (明日 "asu" vs "ashita"; pinyin per word, not per syllable). Japanese word breaks are approximated (no parts of speech): e.g. 汗ばんで reads "ase bande", Android "asebande".

- iOS downloads in the background (5.4c2): the simulator refuses the continued processing task (BGTaskScheduler error 1, unavailable), so only the UIKit fallback is tested there; the continued task, its system progress and the ~30 s expiry of the fallback (queue held, goes on when the app is back) are untried until 5.4d on the iPhone. A re-signed bundle id (SideStore) that no longer matches Info.plist's `$(PRODUCT_BUNDLE_IDENTIFIER).downloads` falls back to the UIKit task. The finish notification shows only with the app out of sight, lists failed titles without Android's reasons, and a tap opens the app, not Library > Downloads. Notification permission is asked the first time downloads run in front.
- iOS downloads (5.4a/b/c1): the retry of a song that failed on the network (`failedOnNetwork`) is not covered by the self-test (it only cuts the network before a failure); a queue left by a killed app restarts via `resumeLeftovers`, not yet tried. `CacheRepository` on iOS reports only the download folder (no player or canvas cache). A file without its `.dur` (downloaded before 5.4b, or a URL without `dur`) plays to AVFoundation's doubled length. Saved covers sit in Coil's disk cache under Caches, which iOS may purge; the once-a-run backfill (5.4c3) fetches them again at the next launch with a network.
- iOS twins (5.4c3): kept in Application Support/download_twins.tsv (Android: shared preferences). As on Android, twins queued together both download and the next launch's merge keeps the older copy. The backfill's lyrics lookups for a large library run 3 s apart for songs with no lyrics row, so they may take a while after the first launch.
- `:data` iOS stubs (core/data/src/iosMain/...): proxy auth is a no-op; `getCookies` returns empty (it only feeds the yt-dlp Netscape cookie file, unused on iOS; keeps cookies out of a second file); `unzipEntries` (Spotify export zip) is `TODO()`, unreachable: 5.5 hides the import entry in the new-playlist sheet on iOS, and iOS takes no incoming links, so nothing opens the import screen (okio `openZip` may do if it comes back).
- SpotifyImport catches `okio.IOException` only around a DataStore write (the cover kept after creating a YouTube playlist), not network calls (those go through `haltFor`, by HTTP status). On iOS okio's and kotlinx-io's IOException are separate classes, so a DataStore failure there may escape and fail a playlist already created on YouTube (a retry creates it again). Fix planned in 8.3. StreamRepositoryImpl now uses `kotlinx.io.IOException` (same class as java.io on Android).

- iOS `isSeparableScript` / `isLeftToRight` (composeApp iosMain TextUnicode.ios.kt) approximate java's UnicodeScript / Bidi with code point ranges.
- Pre-existing, not from the port: the Skip silence setting reaches no player on Android (`MediaServiceHandlerImpl` reads `skipSilent` into a field it never uses; nothing sets `skipSilenceEnabled`). Found while planning phase 7; not fixed on this branch.
- Immersive's title marquees run forever (`iterations = Int.MAX_VALUE`), so a long title there keeps 120 fps even paused: left as designed. (The paused full player's 120 fps redraw from 7.2b was fixed in 7.2c and measured in 7.2d: 0 frames, 0.75 s/min.)
- Pre-existing, not from the port: `:composeApp:testAndroidHostTest` has 1 failing test, AppearanceTest (expected DEFAULT, was TOKYO_NIGHT); fails on 64223cb3 too.

- composeApp iOS actuals (composeApp/src/iosMain/...), 1.10. Real: getPlatform, deviceSummary, copyToClipboard, openUrl, Bitmap encode/decode (Skia), getScreenSizeInfo, KeepScreenOn, getPackageName, getFileDir (Application Support), readPickedFile (okio path), pickedFileName, deleteFontFile.
  `TODO()`: only `backupNative` / `restoreNative` (SettingsViewModel.ios.kt); both run in runCatching, so the user sees the "failed" toast.
  Safe defaults, still to implement:
  - Files: photo picker reports "cancelled" (null); `persistPickedImage`, `importFontFile`, `fileFontFamily` return null. The file, folder and save pickers are real since 8.1.
  - Video (phase 4): `MediaPlayerView*` draw an empty Box; aspect ratio null; hasPicture false; `rememberIsInPipMode` false.
  - Theme/UI: no dynamic colour (default light/dark); SystemBarAppearanceEffect, PlatformBackHandler (no swipe-back yet), KeepScreenBright, FullScreenRotationImmersive (callbacks only), HorizontalScrollBar are no-ops; `currentOrientation` UNSPECIFIED; `toReadableBitmap` returns the bitmap as is; `encodeQr` null.
  - Device: `rememberDeviceVolumeController` null; `calculateDataFraction` null; `changeLanguageNative`, `pickAudioFilesNative` no-ops; notification permission reports granted.
  - Out of scope: cast (none), QR camera (no camera, permission denied), EQ launcher no-op, updater (`downloadAndInstallApk` null, `preferredAbi` "").

## Log (last 10)

2026-12-23  8.1  document pickers (open as copy, folder, save = folder + name); PickerSelfTest PASS; UI tests: Restore cancel, Import playlists from a picked JSON
2026-12-23  8.0  phase 8 designed (docs/import-backup.md): pickers, zip, backup, staged restore, imports; tasks 8.1–8.9; no code changes
2026-12-23  7.15c  user decided: Advanced is now the iOS default (no stored value = Advanced); Standard selectable, canary kept; checks pass
2026-12-23  7.15b  checklist by hand on Advanced: all lines done confirmed fine; call, wired, live skipped; no revert, no Uncaught; one session counted as the day of use
2026-12-23  7.15b  not started, needs the user at the iPhone; app.log: still Standard, last Advanced run was 7.14d's, no crash or revert
2026-12-23  7.15a  Release on the iPhone (device-signed, data kept), .ipa builds; checklist in audio-engine.md; stored engine is Standard
2026-12-23  7.14d  P4 battery met (wireless Power Profiler, 15 min locked): downloads Standard 2.96 / Advanced 2.68 %/hr, Wi-Fi 2.88 / 2.99
2026-12-23  7.14e3  P5 and P7 met on the iPhone after the marquee window; a cellular seek past the fetched part ran dry 1.4 s
2026-12-23  7.14e2c  iPhone frames and footprint equal per engine; 7.14c's 232 frames/s was the title marquee, no fix needed
2026-12-23  7.14e2b  simulator frames and footprint with the player open: nothing worse on Advanced
