# Phase 8: playlist import, backup and restore on iOS

Design written 2026-12-23 on branch `import-backup` (from `ios-port`). Tasks are in `PROGRESS.md` (Phase 8).

Decisions by the user (2026-12-23):
- iOS backups **do not include downloaded audio**.
- Back up **picks a folder first**, then writes the file into it.
- A restore is staged, then applied at the next launch, with a **Close Limusic** button.

## 1. What Android does today

### Backup (`composeApp/src/androidMain/.../viewModel/SettingsViewModel.android.kt` `backupNative`)

`androidApp/.../service/backup/AutoBackupWorker.kt` writes the same file.

The file:
- A plain zip (java.util.zip), named `Limusic_yyyyMMddHHmmss.backup` (`application/octet-stream`).
- Saved through SAF CreateDocument (`fileSaverResult`, `SettingScreen.kt`).

| Entry | What | Notes |
|---|---|---|
| `settings.preferences_pb` | DataStore protobuf (`SETTINGS_FILENAME`) | every setting, including the YouTube `cookie`, Discord tokens, Last.fm session key, lyrics token |
| `Music Database` | Room database (`DB_NAME`), version 34 | after `PRAGMA wal_checkpoint(full)`; library, playlists, likes, history, `googleaccount` rows (with cookies) |
| `exoplayer_internal.db` | Media3 database index | only with "Back up downloads" |
| `download/**` | Media3 SimpleCache files | only with "Back up downloads" |

Not included: player and canvas cache, custom covers and fonts (absolute paths into `filesDir`), anything else outside DataStore and Room. Auto backup (WorkManager) is Android-only, and its rows are gated on `Platform.Android`.

**A backup file is a credential.** It holds the YouTube sign-in cookie and other tokens: anyone who holds the file can use the account.

### Restore (`restoreNative`, same file)

Its steps:
1. Streams the zip.
2. `settings.preferences_pb` is written over the live DataStore file while DataStore is open.
3. `Music Database`: Room is checkpointed and closed first, then the file is overwritten. The old `-wal` and `-shm` files are left in place.
4. `exoplayer_internal.db` is overwritten.
5. On the first `download/` entry, the downloads folder is **cleared**, then refilled.
6. Unknown entries are ignored.
7. Stops the service, restarts the activity and calls `Runtime.exit(0)`.

There is no confirmation, no validation, no version check and no rollback. Room has no destructive fallback (`fallbackToDestructiveMigration` is never called), so:
- A database from a newer version fails when Room opens it.
- An older one migrates through `withMigrationsAndCallbacks()` (shared) and the auto-migrations.

The shared `SettingsViewModel.restore` shows `restore_failed` only on an exception. Android's actual shows the success toast itself.

### Imports the app offers

1. **Spotify import screen.** Files: `SpotifyImportScreen.kt`, `SpotifyImportViewModel`, `core/data/.../spotify/`.
   - From a pasted link: a playlist or album, read from Spotify's web pages (network, shared code).
   - From a file: `filePickerResult` → `readPickedFile` + `pickedFileName` → `SpotifyReader.readFile`. The type is told from the bytes:
     - a data-export **zip** (`unzipEntries`: `Playlist*.json` and `YourLibrary.json`, under any folder)
     - one export **JSON**
     - a **CSV** (Exportify, TuneMyMusic)
   - Entry points:
     - Library > New playlist sheet > Import from Spotify. Hidden on iOS since 5.5 (`LibraryScreen.kt`, `onImportSpotify = null` on iOS).
     - An incoming Spotify link (`App.kt`, Android intents). iOS takes no incoming links.
   - Android keeps a long import running in the background with `SpotifyImportService` (a foreground service).
2. **Settings > Import data**: a JSON file from the SimpMusic web converter (`ImportViewModel` → `ImportRepository`). It needs only `filePickerResult` and `readPickedFile`.

### iOS stubs today

- `composeApp/src/iosMain/.../expect/ui/FilePicker.ios.kt`: `filePickerResult`, `fileSaverResult` and `folderPickerResult` all report "cancelled" (null).
- `PhotoPicker.ios.kt`: "cancelled". `persistPickedImage`, `importFontFile` and `fileFontFamily` return null.
- `SettingsViewModel.ios.kt`:
  - `backupNative` and `restoreNative` are `TODO()`. Both run in `runCatching`, so the user sees the "failed" toast.
  - `readPickedFile` reads an okio path.
  - `pickedFileName` (SpotifyImportViewModel.ios.kt) is the URI's last path segment.
- `core/data/src/iosMain/.../spotify/Unzip.ios.kt`: `TODO()`.
- Settings > Download location shows on iOS, but `pickAudioFilesNative` is a no-op: there is no folder to keep downloads in.
- Where the data lives on iOS:
  - The database: `Application Support/Music Database` (`MusicDatabase.ios.kt`).
  - DataStore: `Application Support/datastore/settings.preferences_pb`.
  - Downloads: `.m4a` files in app storage (5.4).
- At launch, `IosDownloadHandler` runs `reconcileDownloads(completed = files on disk)`, so download states follow the files after a restore.
- okio 3.18.2 on iOS has `openZip` (ZipFileSystem), `Inflater`, `Deflater` and `DeflaterSink`. It has no zip writer.
- The project already uses BundledSQLiteDriver on every platform (`DatabaseModule.kt`), so the database file is the same SQLite file on both.

### The IOException known issue was misdiagnosed

`SpotifyImport` catches `okio.IOException` in one place only: around `dataStore.putString(playlistCoverKey(id), …)` (the cover kept after a YouTube playlist is created). That is a **DataStore write**, not a network call.

Network errors go through `haltFor`, which reads HTTP statuses (`ResponseException`: 429/403 cooldown, 401 signed out) and doesn't depend on the exception class.

The real risk: on iOS, if DataStore throws an IOException class this `catch` doesn't match (okio's and kotlinx-io's are separate classes on Native), the exception escapes. The playlist then counts as failed after it was already created on YouTube, and a retry creates it a second time.

## 2. Pickers

Code: composeApp iosMain `expect/ui/FilePicker.ios.kt`, plus a new `DocumentPicker.kt`.

- **Presenting.** Pickers are presented from the top view controller of the foreground key window. Move `topViewController()` out of `ShareSheet.ios.kt` into a small iosMain helper used by both. The `UIDocumentPickerDelegate` is held by `remember` (UIKit holds delegates weakly).
- **Open** (`filePickerResult`):
  - Uses `UIDocumentPickerViewController(forOpeningContentTypes = [UTTypeItem], asCopy = true)`. All types are offered, as on Android: a `.backup`, `.zip`, `.json` or `.csv` has no reliable type.
  - The system's copy (in `tmp/<bundle>-Inbox`) is moved to `Caches/picked/<uuid>/<original name>`, between `startAccessingSecurityScopedResource` and `stop…` as a safeguard (an `asCopy` URL normally needs no scope).
  - The result is that `file://` URL as a string. `readPickedFile` (okio, path) and `pickedFileName` (the last segment is the original name) work unchanged.
  - Clean-up: `picked/` folders are removed after use, and those older than a day at launch.
- **Folder** (`folderPickerResult`):
  - Uses `forOpeningContentTypes = [UTTypeFolder]`, which gives a security-scoped folder URL.
  - Kept in an in-memory registry (URL string → `NSURL`) for this run only. No bookmark is saved.
- **Save** (`fileSaverResult(fileName, mime)`):
  - The folder picker, returning `<folder URL>/<fileName>`. The shared flow is unchanged: pick, then `backupNative(uri)`.
  - `backupNative` looks up the folder in the registry and writes the zip in the sandbox first. Then, inside start/stopAccessing, `NSFileCoordinator` (`forReplacing`) copies it into the folder.
  - If the registry has no entry (the app was relaunched in between), access is refused, or iCloud Drive fails, the write fails. The user sees the shared "backup failed" toast plus an alert with the reason.
- **Cancel or swipe-down**: `onResult(null)`. No toast, nothing else happens, no crash.
- **Info.plist.** None of the pickers need an Info.plist key or an entitlement (iCloud Drive in the picker needs no iCloud entitlement).
  - `UIFileSharingEnabled` and `LSSupportsOpeningDocumentsInPlace` are added only so the app's `Documents` folder (the pre-restore backups, §5) shows in Files > On My iPhone > Limusic.
  - `LSSupportsOpeningDocumentsInPlace` is an `INFOPLIST_KEY_*` build setting in `iosApp/project.yml`; `UIFileSharingEnabled` is in `iosApp/Info.plist`, since Xcode has no `INFOPLIST_KEY_` for it and drops the setting silently (found in 8.1).
  - `Documents` is unused by the app today, so nothing else is exposed (8.1 checks this).
- **Download location:** the row is hidden on iOS (shared gate), since downloads can't live in a user folder there.
- **Not in this phase:** photo picker, custom covers and fonts (follow-ups, §9).

## 3. Zip on iOS

Code: core/data iosMain.

- **`unzipEntries(bytes, wanted)`** (`spotify/Unzip.ios.kt`): write the bytes to a temp file in Caches, then `FileSystem.SYSTEM.openZip(path)`, list the entries in zip order and read the wanted ones. Delete the temp file in `finally`. A bad zip makes okio throw an `IOException`, which `unzipEntries` turns into `SpotifyError("unreadable")` (8.2: otherwise the screen would show okio's own text). Names come from the central directory, in zip order, because okio's index is sorted by name.
- **`ZipWriter`** (`backup/ZipWriter.kt`, new): a minimal writer for the backup.
  - Each entry is deflated (method 8, raw deflate: okio `Deflater(nowrap = true)` with `DeflaterSink`) into a temp file, with its CRC-32 counted while it is read (zlib's `crc32` from `platform.zlib`: okio's CRC32 is internal). API (8.2): `ZipWriter.write(target, tempDir) { addFile(name, path); addBytes(name, bytes) }`; a failure deletes the target; over 4 GB throws `ZipTooLargeException`.
  - Then the local header goes out with CRC and both sizes (no data descriptor, flag 0x0800 for UTF-8 names), followed by the data, the central directory and the end record.
  - java.util.zip's `ZipInputStream` (Android restore) and okio's `openZip` both read this layout.
  - No Zip64: without downloads, a backup is a few MB. An entry or archive over 4 GB fails with a clear message.

## 4. Backup on iOS

Code: core/data iosMain `backup/IosBackup.kt`, called by `backupNative`.

The file is the same as Android's:

| Entry | Source on iOS |
|---|---|
| `settings.preferences_pb` | `Application Support/datastore/settings.preferences_pb`, copied as is (DataStore writes by atomic rename, so the file is always whole) |
| `Music Database` | a consistent snapshot: `VACUUM INTO '<tmp>'` on Room's writer connection (`useWriterConnection { it.execSQL(…) }`, no transaction, like `MusicDatabase.vacuum()`) |

- `VACUUM INTO` copies the header's `user_version` (Room's version). 8.4 checks that it reads 34. It needs no WAL checkpoint, and the snapshot is a single file in rollback-journal mode, which Android's Room switches to WAL when it opens it.
- Never written: `download/` (Android clears its own downloads when it restores a file with that entry) and `exoplayer_internal.db`.
- Free space is checked before writing (`NSFileManager attributesOfFileSystemForPath`).
- The "Back up downloads" toggle is hidden on iOS (shared gate). `backupDownloaded` is ignored on iOS.
- File name: as on Android (`Limusic_<time>.backup`), from the shared launcher.

What a backup holds:
- **Included:** the library, local playlists, likes, history, all DataStore settings, the YouTube sign-in cookie and accounts, Discord, Last.fm and lyrics tokens.
- **Not included:**
  - downloaded audio, and the covers and lyrics saved with downloads
  - player and engine caches
  - the iOS-only settings in NSUserDefaults (audio engine choice and its canary)
  - `download_twins.tsv`
  - custom covers and fonts

Compatibility:
- An iOS backup restores on Android if Android's database version is the same or newer.
- An Android backup restores on iOS if its version is ≤ 34 (the iOS app's current version). Its `download/` and `exoplayer_internal.db` entries are skipped, and the user is told so.

## 5. Restore on iOS

Code: composeApp iosMain `restoreNative` → core/data iosMain `backup/IosRestore.kt`.

DataStore can't be closed and reopened in the same process (only one DataStore may be active per file), and Koin holds the Room database as a singleton. So the restore is **checked and staged while the app runs, and applied at the next launch, before either opens.**

### Phase A: check and stage (nothing live is touched)

1. **Zip.** Open the picked copy with `openZip`. Refuse it ("not a Limusic backup") if it isn't a zip or has no `Music Database` entry.
2. **Size.** Add up the uncompressed sizes of the wanted entries. Refuse if that's over free space minus a margin (also guards against zip bombs). Extract `Music Database` and `settings.preferences_pb` to `Application Support/restore/staging/`.
3. **Database checks**, with a plain SQLite connection (BundledSQLiteDriver), not Room:
   - `PRAGMA integrity_check` must be `ok`, otherwise "damaged".
   - `room_master_table` must exist, otherwise "not a Limusic backup".
   - `user_version` 0: not a Limusic backup. Above 34: "made by a newer Limusic: update first".
   - The identity hash in `room_master_table` must match the one in `core/data/schemas/com.simohypers.limusic.data.db.MusicDatabase/<v>.json` for that version. This catches a fork with other tables at the same version number. The hashes go into a small generated iosMain table. A unit test keeps it in step with the schema files.
4. **Dry-run migration.** Open the staged copy with the same builder as the app (`withMigrationsAndCallbacks()`, staging path, BundledSQLiteDriver), run one query, then close. An old backup is migrated **in staging**. A missing or failing migration stops here ("can't be upgraded"). 8.5a checks what the open callback does, so it has no side effects outside the staged file.
5. **Settings.** Open the staged `preferences_pb` with its own DataStore instance on the staging path (a different file, so it doesn't clash with the live one), then `data.first()` and cancel that instance's scope. Unreadable means "damaged". Android-only values, and how iOS treats each one:
   - Download folder (content:// tree URI): ignored on iOS (`pickAudioFilesNative` is a no-op). Kept, so a later restore on Android still has it.
   - System equalizer type: the iOS EQ row already ignores the Android system type. Check it in 8.5a.
   - Custom font and image paths: the files aren't in the backup. The app falls back to the default font and cover; check that in 8.5a.
   - Values are dropped only where 8.5a finds one that misbehaves. **8.5a found one:** `equalizer_type` = SYSTEM. The type row is Android-only, but the shared handler sends a flat curve while the type is SYSTEM, so on iOS the EQ row would show and do nothing. It is removed from the staged copy (default: built-in). The font id falls back to the default (`fileFontFamily` is null on iOS). Custom cover paths in database rows were not checked in the app.
6. **Confirmation**, a UIAlertController with strings from `strings.xml`. It shows:
   - the backup's date (entry time), database version, and number of playlists and songs (from the staged database)
   - "includes a YouTube sign-in", if a cookie or `googleaccount` rows are present
   - "downloads in this backup are skipped", if any
   - that a copy of the current data is saved first

   Buttons: **Replace** / Cancel. Cancel deletes the staging folder.
7. **Automatic pre-restore backup.** On Replace, the same writer as §4 makes `Documents/Backups/Before restore <time>.backup`, keeping the newest 3. It shows in Files > On My iPhone > Limusic and can be restored like any backup. If it fails (e.g. no space), the restore is cancelled and nothing changes.
8. **Pending.** Write `restore/pending.json` (staging folder, the pre-restore backup's path, time) and stop playback. Then alert: "Restore ready. Limusic will close; open it again to finish." with **Close Limusic**, which flushes the log and calls `exit(0)`. If the user swipes the app away instead, the restore still applies at the next launch.

`restoreNative` shows its own messages and returns normally after a refusal or a cancel, so the shared `restore_failed` toast shows only for unexpected errors. Each refusal has its own string: not a backup, damaged, newer version, can't be upgraded, not enough space, can't read the file, can't save the pre-restore copy.

### Phase B: apply at launch

This runs in `startLimusic()` after file logging starts and **before `startKoin`**.

1. `pending.json` present:
   - Move the live `Music Database`, `Music Database-wal`, `Music Database-shm` and `datastore/settings.preferences_pb` to `restore/rollback/`.
   - Move the staged files into place.
   - Replace `pending.json` with `applied.json`.
   - Each step is one `rename` in the same volume. A failure moves back what was moved and logs it.
2. After Koin starts, a database query and `dataStore.data.first()` must succeed. Then delete `restore/rollback/` and `applied.json`, log `restore: applied`, and show "Restore finished" once.
3. **Crash safety.** A launch that finds `applied.json` still there (the previous launch died before step 2) moves the rollback files back before Koin, deletes the staged ones, and shows "Restore undone: your data is as before". The pre-restore backup in Documents is kept either way.
4. Download states follow the files through the existing `reconcileDownloads`: songs downloaded on this iPhone stay downloaded, the rest read "not downloaded". `download_twins.tsv` stays, and its stale twins are dropped by the existing merge.
5. iOS state outside the backup stays as it was: the NSUserDefaults engine choice, and the sign-in web view's cookie store (WKWebsiteDataStore). If the backup's account differs from the web view's, signing out and in again may be needed. 8.6 checks this.

**Checked in 8.6** (`OldBackupSelfTest`, made-up accounts A in the web view and B in the backup): after the restore the app's cookie and active account are B's, the web view still holds A, and the session refresh (`freshYouTubeJar`) returns nothing for B, since it takes the web view's jar only when its SAPISID is the saved one's; A's cookies stay where they were. So the accounts never mix, but B's session can't be renewed from the web view: once its cookies expire, signing in again is needed, and the sign-in page opens on A's session. Android is the same (its backup has no CookieManager data, and its refresh has the same guard). Left as a Known issue; nothing to change.

Every step logs `restore: …` (info) to app.log. No cookie or token value is logged.

**As built in 8.5b** (`RestoreAtLaunch.kt`): `applied.json` is written *before* the first rename, not after, so a launch killed mid-swap also rolls back. Live files move sidecars first and the database last; a rollback that finds the database in `rollback/` (or `hadDatabase` false) deletes the live database, `-wal` and `-shm` before moving the originals back, so a restored WAL never meets the original database. A failed confirmation (step 2) keeps `applied.json` and asks the user to close Limusic; the next launch rolls back.

## 6. Imports on iOS

- Show the Spotify entry again: remove the 5.5 gate in `LibraryScreen.kt`.
- File import works once §2 and §3 are in. Link import is shared and needs nothing.
- Settings > Import data (converter JSON) works once §2 is in.
- **IOException.** A common helper, `isIoError(e) = e is okio.IOException || e is kotlinx.io.IOException`, replaces the single catch in `SpotifyImport` (catch `Exception`, rethrow if not). On JVM both are `java.io.IOException`, so Android behaves the same.
  - **What DataStore 1.2.1 throws on iOS** (8.3, iosTest `IoErrorTest`, real `PreferenceDataStoreFactory.createWithPath`): a failed write (parent is a file: "Not a directory"; read-only folder: "Permission denied") throws `okio.IOException`, not kotlinx-io's. A damaged file throws `androidx.datastore.core.CorruptionException` (cause `SerializationException`), which on Native is **neither** okio's nor kotlinx-io's `IOException`, and `edit` hits it too because it reads the file first. So the helper is `isIoError(e) = e is okio.IOException || e is kotlinx.io.IOException || e is CorruptionException` (all three are `java.io.IOException` on the JVM). The same holds for backup and restore (§4, §5): catch through `isIoError`, not `okio.IOException` alone.
- Long imports need the app in front on iOS: there is no counterpart of Android's `SpotifyImportService` (Known issue).
- Incoming Spotify links (a share extension) stay out of scope. The import screen's paste-a-link card covers it.

## 7. Shared-code changes (Android unchanged)

| File | Change | Android |
|---|---|---|
| `composeApp/src/commonMain/.../ui/screen/library/LibraryScreen.kt` | remove the iOS gate on `onImportSpotify` (undo 5.5) | unchanged |
| `composeApp/src/commonMain/.../ui/screen/home/SettingScreen.kt` | hide "Back up downloads" and "Download location" on iOS (`getPlatform()` gate) | unchanged |
| `core/data/src/commonMain/.../spotify/SpotifyImport.kt` | catch okio or kotlinx-io `IOException` through a helper | same class on JVM, unchanged |
| same file (8.3, not planned) | `Pick.toSongEntity()` gives the track the pick's thumbnail: `Track.toSongEntity` took `.last()` of an empty list, so every on-phone import stopped with "List is empty." (found by the 8.3 UI test, a bug on every branch since b4af7831); `haltFor` logs an unexpected exception's stack trace | **fixed on Android too** |
| `composeApp/src/commonMain/composeResources/values/strings.xml` | new English keys for the iOS backup and restore messages (translations via Weblate) | unused there |
| `iosApp/project.yml` | `INFOPLIST_KEY_UIFileSharingEnabled: YES`, `INFOPLIST_KEY_LSSupportsOpeningDocumentsInPlace: YES` | n/a |

Everything else is in iosMain: composeApp `expect/ui/` (pickers, `restoreNative`, `backupNative`, alerts, `Startup.kt` hook), and core/data `backup/` and `spotify/Unzip.ios.kt`.

## 8. Testing

- **iosTest** (`./gradlew :data:iosSimulatorArm64Test`, no network):
  - zip round trip (`ZipWriter` → `openZip`), and reading a zip made by java.util.zip (fixture)
  - `unzipEntries` and `SpotifyReader.readFile` on a Spotify export fixture (same content as `SpotifyImportTest.exportZip`, Playlist10 after Playlist2)
  - validation fails cleanly, with the right message and no live file touched, on: a truncated zip, a zip with no `Music Database`, a damaged page, `user_version` 99, a foreign identity hash
  - an older-version fixture built from `schemas/30.json` (create statements, `user_version`, master table, a few rows) migrates to 34 in staging with its rows kept (8.6: `RestoreFixturesTest`, fixtures from `scripts/make-restore-fixtures.py`; the simulator's `OldBackupSelfTest` applies it for real)
  - the identity hash table matches the schema files
- **Host test** (`:data:testAndroidHostTest`): a zip written by the iOS `ZipWriter` (committed fixture) reads through `ZipInputStream`.
- **Simulator self-tests**, run like the others (`SIMCTL_CHILD_…`, results in app.log):
  - `LIMUSIC_SELFTEST_BACKUP`: a backup to a sandbox path; entries named as on Android; `user_version` 34; snapshot row counts equal the live ones.
  - `LIMUSIC_SELFTEST_RESTORE=1`, then `=2` (two launches, like the twins test):
    - First launch: back up, change data (add a playlist, change a setting), stage the backup (a test hook stands in for the confirmation).
    - Second launch: data matches the backup, the pre-restore backup holds the changed data, rollback is cleaned up.
  - Corrupt and newer-version files leave the live database and DataStore byte-for-byte unchanged (SHA-256 before and after).
  - `LIMUSIC_RESTORE_CRASH_AFTER_SWAP=1` aborts right after the swap, and the next launch rolls back.
- **UI test** (XCUITest): Settings > Restore opens the picker, and Cancel shows no toast and no crash. If XCUITest can reach the picker's file list, it also picks a fixture placed in the app's Documents.
- **Android round trip** (8.7), on the `Medium_Phone_API_37.0` emulator (`~/Library/Android/sdk`):
  - Android → iOS: install the debug APK, make a made-up library (no sign-in), back up through the app (adb input or by UI), copy the file into the simulator, restore, compare playlists, likes and settings.
  - iOS → Android: `adb push` the iOS backup to Download, restore in the Android app, then check with `run-as` + sqlite.
  - **Done in 8.7** (`scripts/seed-android-library.py`, fixture `limusic-android.backup`, `RoundTripSelfTest`): both ways, the songs, likes, playlists (with their songs in order and `tracks`), the followed artist and the typed settings (string, int, float) came through unchanged; the only differences were the changes made on the other side. Findings:
    - Android's backup holds its database with a WAL header (journal mode WAL); iOS staging converts it, as designed. iOS's `VACUUM INTO` file (rollback journal) restores on Android, which reopened it in WAL and left an empty `-wal`.
    - Android writes keys of its own (`notification_asked_follow`, `library_unsynced`) and iOS its `visitor_data`; each side carries the other's along without effect. No value had to be dropped (a SYSTEM equalizer type would be, §5).
    - Android's restore keeps no copy and gives no confirmation (§1): restoring the iOS file replaced the emulator's library at once. Nothing to change for the port.
- **On the iPhone, by hand** (8.9): back up to iCloud Drive or Files; restore; restore the Android backup; import a Spotify export and a link; cancel each picker.

## 9. Risks, open questions, follow-ups

Open questions, each checked in the task named:
- `VACUUM INTO` and `user_version` (8.4). **Answered in 8.4:** the bundled SQLite keeps it (34 in the snapshot).
- Which IOException DataStore throws on iOS (8.3).
- Whether XCUITest can reach the document picker's file list (8.1). **Answered in 8.1:** yes, through the picker's Search (a tap on a folder cell does nothing under XCUITest); `PickerUITests` places a fixture in Documents with `LIMUSIC_PICKER_FIXTURE`.
- The Room open callback in `withMigrationsAndCallbacks` on a staging path (8.5a). **Answered in 8.5a:** the callback only adds its trigger inside the file; Room itself leaves `-wal`, `-shm` and an empty `<name>.lck` next to it, which the dry run removes after switching the staged copy to `journal_mode = DELETE`.
- `NSFileCoordinator` writes into an iCloud Drive folder that hasn't downloaded yet (8.9 on the phone).

Follow-ups (not in phase 8):
- photo picker (`PHPickerViewController`) and `persistPickedImage`; note that absolute paths break when the iOS container moves
- custom fonts (`importFontFile`, `fileFontFamily`)
- a share extension for incoming Spotify links
- keeping a long import going in the background
- auto backup on iOS
- downloads inside backups (would need Zip64 and a folder name Android ignores)
