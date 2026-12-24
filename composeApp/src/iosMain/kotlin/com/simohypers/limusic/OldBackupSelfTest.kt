package com.simohypers.limusic

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.simohypers.limusic.data.backup.IosBackup
import com.simohypers.limusic.data.backup.IosRestore
import com.simohypers.limusic.data.backup.LaunchRestore
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.expect.topViewController
import com.simohypers.limusic.expect.ui.WebCookieJar
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.viewModel.RestoreOutcome
import com.simohypers.limusic.viewModel.YouTubeAccounts
import com.simohypers.limusic.viewModel.freshYouTubeJar
import com.simohypers.limusic.viewModel.restoreFrom
import com.simohypers.limusic.viewModel.sapisid
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okio.ByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSDate
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPCookieDomain
import platform.Foundation.NSHTTPCookieExpires
import platform.Foundation.NSHTTPCookieName
import platform.Foundation.NSHTTPCookiePath
import platform.Foundation.NSHTTPCookieSecure
import platform.Foundation.NSHTTPCookieValue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.UIKit.UIAlertController
import platform.WebKit.WKWebsiteDataStore
import platform.posix.exit
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

private const val TAG = "OldBackupSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_RESTORE_OLD"
private const val FIXTURES = "LIMUSIC_RESTORE_FIXTURES"
private const val YOUTUBE = "https://music.youtube.com/"
private val MARKER = stringPreferencesKey("restore_selftest_marker")
private val COOKIE = stringPreferencesKey("cookie")
private val counts = MapSerializer(String.serializer(), Long.serializer())
private val texts = MapSerializer(String.serializer(), String.serializer())

// Made-up account A, planted in the sign-in web view's store; the v30 fixture's settings and account row are
// account B (`scripts/make-restore-fixtures.py`). Neither is a real Google session.
private const val ACCOUNT_A = "LmMadeUpAccountA0000/webview"
private const val ACCOUNT_B = "LmMadeUpAccountB0000/backup"
private const val ACCOUNT_B_ROW = "@lm-made-up-account-b"
private val PLANTED = listOf("SAPISID" to ACCOUNT_A, "__Secure-3PAPISID" to ACCOUNT_A, "SID" to "lm-made-up-sid-a")

/**
 * 8.6, three launches with `LIMUSIC_RESTORE_FIXTURES=<repo>/core/data/src/iosTest/resources/backups`.
 * `=1`: plants account A's (made-up) cookies in the sign-in web view; the damaged and the newer backup go through
 * `restoreFrom` (the code behind Settings > Restore) and are refused with their alert, the live database, its WAL and
 * the settings byte for byte as before and nothing staged; then the version-30 backup (account B) is staged and the
 * app exits like Close Limusic. `=2`: the launch migrated and applied it (row counts are the staged copy's, the
 * backup's setting and account B's cookie), account B is the active account, the web view still holds account A and
 * the session refresh doesn't take A's cookies for B; then the pre-restore copy is staged back and the app exits.
 * `=3`: the data is as before `=1`, the planted cookies are removed. app.log: `Old backup self-test (n): PASS/FAIL`.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestOldBackup() {
    val phase = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val fixtures = (NSProcessInfo.processInfo.environment[FIXTURES] as? String)?.toPath()
    GlobalScope.launch(Dispatchers.Default) {
        delay(3_000)
        val failures = mutableListOf<String>()

        fun check(
            ok: Boolean,
            what: String,
        ) {
            Logger.i(TAG, "Old backup self-test ($phase): ${if (ok) "ok" else "FAILED"} $what")
            if (!ok) failures += what
        }
        val fs = FileSystem.SYSTEM
        val dir = "${appSupportDir()}/restore-selftest-old".toPath()
        val koin = KoinPlatformTools.defaultContext().get()
        val database = koin.get<MusicDatabase>()
        val store = koin.get<DataStore<Preferences>>()
        var exitAfter = false
        try {
            when (phase) {
                "1" -> {
                    requireNotNull(fixtures) { "$FIXTURES not set" }
                    fs.deleteRecursively(dir, mustExist = false)
                    fs.createDirectories(dir)
                    check(RestoreLaunch.result == LaunchRestore.NONE, "no restore at this launch (${RestoreLaunch.result})")
                    plantAccountA()
                    check(sapisid(webJar()) == ACCOUNT_A, "account A in the web view")

                    for ((name, reason) in listOf("limusic-damaged.backup" to "is damaged", "limusic-newer.backup" to "newer Limusic")) {
                        val before = liveHashes(fs)
                        val outcome = restoreFrom(fixtures / name) { false }
                        check(outcome == RestoreOutcome.REFUSED, "$name refused ($outcome)")
                        val alert = shownAlert()
                        check(alert?.contains(reason) == true, "$name: alert \"$alert\"")
                        dismissAlert()
                        check(before == liveHashes(fs), "$name: live database, WAL and settings unchanged")
                        check(!fs.exists(IosRestore.restoreRoot() / IosRestore.STAGING), "$name: nothing staged")
                        check(IosRestore.readPending() == null, "$name: nothing pending")
                    }

                    // What the version-30 backup must become: its staged (migrated) copy, in a sandbox.
                    val old = fixtures / "limusic-v30.backup"
                    val sandbox = dir / "expect"
                    val expect = IosRestore.stage(old, root = sandbox)
                    check(expect.fromVersion == 30, "fixture is version ${expect.fromVersion}")
                    save(fs, dir / "expected.json", IosBackup.tableCounts(expect.staging / IosBackup.DATABASE_ENTRY))
                    fs.deleteRecursively(sandbox, mustExist = false)
                    save(fs, dir / "before.json", IosBackup.tableCounts(database))
                    val prefs = store.data.first()
                    fs.write(dir / "before-settings.json") {
                        writeUtf8(Json.encodeToString(texts, mapOf("marker" to (prefs[MARKER] ?: ""), "signedIn" to "${sapisid(prefs[COOKIE]) != null}")))
                    }

                    val outcome = restoreFrom(old) { it.fromVersion == 30 && it.signedIn && it.songs == 3L }
                    check(outcome == RestoreOutcome.PENDING, "version 30 staged and pending ($outcome)")
                    val pending = IosRestore.readPending()
                    check(pending != null, "pending.json written")
                    if (pending != null) fs.write(dir / "copy.txt") { writeUtf8(pending.preRestoreBackup) }
                    exitAfter = failures.isEmpty()
                }

                "2" -> {
                    val confirmed = RestoreLaunch.confirmed.await()
                    check(RestoreLaunch.result == LaunchRestore.APPLIED && confirmed == true, "applied (${RestoreLaunch.result}, confirm $confirmed)")
                    check(IosBackup.readUserVersion(databasePath()) == IosRestore.currentVersion.toLong(), "live database at version ${IosRestore.currentVersion}")
                    compareCounts(fs, dir / "expected.json", IosBackup.tableCounts(database), "the migrated backup's", ::check)
                    val prefs = store.data.first()
                    check(prefs[MARKER] == "v30", "setting is \"${prefs[MARKER]}\"")
                    val restored = koin.get<DataStoreManager>().cookie.first()
                    check(sapisid(restored) == ACCOUNT_B, "the app's cookie is account B's")
                    val active = withTimeoutOrNull(15.seconds) { koin.get<YouTubeAccounts>().active.filterNotNull().first() }
                    check(active?.email == ACCOUNT_B_ROW, "active account ${active?.email}")

                    // The web view's store isn't in a backup: it still holds account A, and the session refresh
                    // (music.youtube.com in a hidden web view) must not hand A's cookies to B.
                    check(sapisid(webJar()) == ACCOUNT_A, "the web view still holds account A")
                    val fresh = freshYouTubeJar(restored)
                    check(fresh == null, "session refresh took nothing for B (${if (fresh == null) "none" else "account ${sapisid(fresh)}"})")
                    Logger.i(TAG, "Old backup self-test (2): web view after the refresh: account ${sapisid(webJar()) ?: "none"}")

                    // Put the data back as it was before =1.
                    val copy = documentsDir() / fs.read(dir / "copy.txt") { readUtf8() }
                    check(fs.exists(copy), "pre-restore copy kept")
                    val outcome = restoreFrom(copy) { true }
                    check(outcome == RestoreOutcome.PENDING, "pre-restore copy staged ($outcome)")
                    exitAfter = failures.isEmpty()
                }

                "3" -> {
                    val confirmed = RestoreLaunch.confirmed.await()
                    check(RestoreLaunch.result == LaunchRestore.APPLIED && confirmed == true, "copy applied (${RestoreLaunch.result}, confirm $confirmed)")
                    compareCounts(fs, dir / "before.json", IosBackup.tableCounts(database), "the data's before =1", ::check)
                    val before = Json.decodeFromString(texts, fs.read(dir / "before-settings.json") { readUtf8() })
                    val prefs = store.data.first()
                    check((prefs[MARKER] ?: "") == before["marker"], "setting is \"${prefs[MARKER]}\" again")
                    check("${sapisid(prefs[COOKIE]) != null}" == before["signedIn"], "signed in as before (${before["signedIn"]})")
                    removePlanted()
                    check(sapisid(webJar()) == null, "planted cookies removed from the web view")
                    fs.deleteRecursively(dir, mustExist = false)
                }

                else -> failures += "unknown phase"
            }
        } catch (e: Throwable) {
            Logger.e(TAG, "Old backup self-test ($phase): error ${e::class.simpleName}: ${e.message}")
            failures += "error ${e.message}"
        }
        val next = if (exitAfter) ", relaunch with $ENV=${phase.toInt() + 1}" else ""
        Logger.i(TAG, "Old backup self-test ($phase): ${if (failures.isEmpty()) "PASS$next" else "FAIL ${failures.joinToString("; ")}"}")
        if (exitAfter) {
            // Like Close Limusic: the next launch applies it.
            NSThread.sleepForTimeInterval(0.5)
            exit(0)
        }
    }
}

private fun databasePath(): Path = "${appSupportDir()}/${IosBackup.DATABASE_ENTRY}".toPath()

private fun documentsDir(): Path = IosRestore.backupsDir().parent!!

private fun liveHashes(fs: FileSystem): Map<String, ByteString?> =
    listOf(databasePath(), "${databasePath()}-wal".toPath(), IosBackup.settingsPath()).associate { path ->
        path.name to (if (fs.exists(path)) fs.read(path) { readByteString() }.sha256() else null)
    }

private fun save(
    fs: FileSystem,
    path: Path,
    value: Map<String, Long>,
) = fs.write(path) { writeUtf8(Json.encodeToString(counts, value)) }

private fun compareCounts(
    fs: FileSystem,
    want: Path,
    live: Map<String, Long>,
    whose: String,
    check: (Boolean, String) -> Unit,
) {
    val expected = Json.decodeFromString(counts, fs.read(want) { readUtf8() })
    val differing = (expected.keys + live.keys).filter { expected[it] != live[it] }.map { "$it ${live[it]}/${expected[it]}" }
    check(differing.isEmpty(), "row counts are $whose (${live.values.sum()} rows) $differing")
}

private suspend fun webJar(): String = withContext(Dispatchers.Main) { WebCookieJar.header(WebCookieJar.fresh(), YOUTUBE) }

private suspend fun plantAccountA() =
    withContext(Dispatchers.Main) {
        val cookieStore = WKWebsiteDataStore.defaultDataStore().httpCookieStore
        for ((name, value) in PLANTED) {
            val cookie =
                NSHTTPCookie.cookieWithProperties(
                    mapOf<Any?, Any?>(
                        NSHTTPCookieName to name,
                        NSHTTPCookieValue to value,
                        NSHTTPCookieDomain to ".youtube.com",
                        NSHTTPCookiePath to "/",
                        NSHTTPCookieSecure to "TRUE",
                        NSHTTPCookieExpires to NSDate.dateWithTimeIntervalSinceNow(86_400.0),
                    ),
                ) ?: error("cookie $name not made")
            suspendCancellableCoroutine { cont -> cookieStore.setCookie(cookie) { cont.resume(Unit) } }
        }
    }

private suspend fun removePlanted() =
    withContext(Dispatchers.Main) {
        val cookieStore = WKWebsiteDataStore.defaultDataStore().httpCookieStore
        val planted = PLANTED.toMap()
        for (cookie in WebCookieJar.fresh()) {
            if (cookie.domain.endsWith("youtube.com") && planted[cookie.name] == cookie.value) {
                suspendCancellableCoroutine { cont -> cookieStore.deleteCookie(cookie) { cont.resume(Unit) } }
            }
        }
        WebCookieJar.fresh()
    }

/** The message of the alert on screen, once it is up (up to 5 s). */
private suspend fun shownAlert(): String? {
    repeat(20) {
        val message = withContext(Dispatchers.Main) { (topViewController() as? UIAlertController)?.message }
        if (message != null) return message
        delay(250)
    }
    return null
}

private suspend fun dismissAlert() {
    withContext(Dispatchers.Main) {
        (topViewController() as? UIAlertController)?.dismissViewControllerAnimated(false, completion = null)
    }
    delay(500)
}
