# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Limusic for Android: a YouTube Music client (Kotlin, Compose Multiplatform, Media3). It talks to YouTube's private InnerTube API directly, with no backend. It started as a fork of SimpMusic, so older code and comments still use SimpMusic names (e.g. `SimpleMediaService`).

## Commands

Needs JDK 21 and the Android SDK. Gradle needs more memory than its default. If the Kotlin daemon is killed mid-build, cap the heaps:

```bash
./gradlew :androidApp:assembleDebug        # APKs in androidApp/build/outputs/apk/debug/
./gradlew -Dorg.gradle.jvmargs="-Xmx4g -XX:+UseParallelGC" -Pkotlin.daemon.jvmargs=-Xmx3g :androidApp:assembleDebug
./gradlew :androidApp:assembleRelease      # minified, ABI splits + universal; signs only if `limusic.signing` is set in local.properties
```

Tests are JVM host tests, one task per KMP module (`:<module>:testAndroidHostTest`). None of them need the network:

```bash
./gradlew :composeApp:testAndroidHostTest
./gradlew :common:testAndroidHostTest
./gradlew :data:testAndroidHostTest --tests "com.simohypers.limusic.data.SomeTest"   # single class
./gradlew :data:testAndroidHostTest --tests "*SomeTest.someMethod"                    # single method
```

Module names are flat (`:data`, `:domain`, `:kotlinYtmusicScraper`, `:lyricsService`, ...) even though the directories are nested under `core/` (see `settings.gradle.kts`).

**Checks to run before calling a change done:** run `testAndroidHostTest` for every module you touched, then `./gradlew :androidApp:assembleDebug`. On the iOS port (`ios-port` branch, tracked in `PROGRESS.md`), also compile every touched module that has iOS targets: `./gradlew :<module>:compileKotlinIosSimulatorArm64`. Lint is Android Lint (`com.android.lint`) per module. Code style follows `.editorconfig` (ktlint rules, 150-char lines).

`local.properties` may hold optional `LASTFM_API_KEY` / `LASTFM_SECRET`. Without them the build still works and Last.fm is hidden.

## Architecture

Gradle modules, roughly bottom-up:

- `core/service/*`: standalone network clients, all KMP with an Android target.
  - `kotlinYtmusicScraper`: the InnerTube client (`YouTube.kt`, `Ytmusic.kt`). Stream resolving tries the web client with a PoToken first, then falls back to other client identities (VISIONOS, TVHTML5_SIMPLY). The signature cipher and `n` parameter are solved on-device in QuickJS (`cipher/`). The PoToken comes from BotGuard in a hidden WebView (ported from NewPipe).
  - `lyricsService` (multi-provider lyrics, matched on track length), `listenTogether` (relay shared with the desktop app, also used by Play Anywhere device linking), `discord`, `autoEqService`, `ktorExt`.
- `lastfm`: Last.fm scrobbling client.
- `core/domain`: models, repository interfaces, `manager`s, and the `MediaServiceHandler` abstraction.
- `core/data`: Room database (schemas exported to `core/data/schemas/`, so commit the new schema JSON when you change entities), DataStore, repository implementations, and Koin modules in `data/di/` (`DatabaseModule`, `RepositoryModule`, `MediaHandlerModule`, `ListenTogetherModule`). `androidMain` holds `MediaServiceHandlerImpl`, the bridge between app state and the player.
- `core/media/media3`: plain Android library holding the playback service (`service/SimpleMediaService.kt`, a Media3 `MediaLibraryService`), session callbacks (notification, lock screen, Android Auto) and `Media3ServiceModule`. `media3-ui` holds the Compose player surfaces.
- `composeApp`: KMP library holding almost all UI. `commonMain` has screens (`ui/screen`), navigation graphs (`ui/navigation/graph`, `destination`), ViewModels (`viewModel/`, registered in `di/ViewModelModule.kt`), and `expect` declarations with `actual`s in `androidMain`. The generated resource class is `limusic.composeapp.generated.resources.Res`.
- `androidApp`: the thin application shell: `LimusicApplication` (Koin start-up), `MainActivity`, the home-screen widget, and Android-only services (backup, Spotify import, self-updater).
- `cast-empty`, `crashlytics-empty`: no-op stand-ins for proprietary dependencies.

DI is Koin throughout. UI state flows ViewModel → repositories/`MediaServiceHandler` (domain interfaces) → data implementations → service clients.

## House conventions (from CONTRIBUTING.md)

- **No text in code.** Every user-visible string is a key in `composeApp/src/commonMain/composeResources/values/strings.xml` (English is the source of truth), read with `stringResource`. Other languages come from Weblate, so don't edit the translated XML by hand.
- **Colours come from the theme** (`MaterialTheme.colorScheme.*`). Never hardcode them. Light, dark and Material You must all work.
- **Player styles:** Classic, M3 Expressive and Immersive, plus the mini player. A change to one should account for the others.
- **Streams always have a fallback.** Never add a resolving path that relies on a single YouTube client. Anything extraction-related must degrade gracefully when a step fails, because YouTube changes break it.
- **Never wrap a Media3 `Player.Listener` with Kotlin `by` delegation.** Its methods are Java defaults, delegation skips them, and the notification stops updating.
- Debug builds log cookies and signed stream URLs, so don't paste raw logcat anywhere public.

## Branches and releases

- Work lands on `dev`, and PRs target `dev`. `master` only moves when a release is cut.
- The version is `version-name` in `gradle/libs.versions.toml`. `scripts/release.sh` tags from `origin/master` and dispatches `.github/workflows/android-release.yml`, which builds and signs the APKs. A version containing `-` (e.g. `1.2.0-rc.3`) is published as a prerelease.
- PR descriptions that used AI must name the model that wrote the code.
- `.claude/commands/next.md` (`/next`) works through `PROGRESS.md` one task at a time and runs the checks above.

# iOS port: instructions for Claude Code

Out of scope for now (see `PROGRESS.md`): CarPlay, the widget, Cast/AirPlay, the QR scanner, the in-app updater. The equalizer, crossfade and pitch are in scope (phase 7).

## Goal
A personal iOS port of Limusic. Android must keep building and working.

## How to work
- At the start of a session, read PROGRESS.md and do ONE task: the one under "In progress", or the first unchecked one.
- Don't start a second task in the same session. Stop after the first one and say it's done.
- If the task turns out too big for one session, split it in PROGRESS.md, do the first piece, and stop.
- Before stopping for any reason (done, stuck, or running low), update PROGRESS.md: tick the task, add a log line, and write any notes the next session needs (in `docs/ios-notes.md`). If unfinished, put exactly where you left off under "In progress".
- Commit at the end of each task: `ios: <task id> <short description>`.

## Keeping usage low
- Don't read whole large files when a search will do. Use grep and read only the lines you need.
  (core/data/src/androidMain/.../MediaServiceHandlerImpl.kt is ~2,000 lines.)
- Don't explore the repo broadly; the task says which module to work in.
- Run Gradle quietly and only show errors, e.g.
  `./gradlew <task> -q 2>&1 | grep -E "^e:|error|FAILED" | head -40`

## Code rules
- Put iOS code in `iosMain` and `actual` declarations. Change shared code only where it uses Java-only APIs.
  Keeping changes small makes pulling upstream updates easy.
- Replacements: java.time -> kotlinx-datetime, java.io -> Okio, OkHttp -> Ktor,
  coil-network-okhttp -> coil-network-ktor, Ktor engine on iOS -> Darwin.
- Stub iOS actuals not yet implemented with `TODO("iOS: <what>")` and list them under Known issues.

## Checks (run after every change)
- Android: `./gradlew :androidApp:assembleDebug -q`
- iOS, per module: `./gradlew :<module>:compileKotlinIosSimulatorArm64 -q`
