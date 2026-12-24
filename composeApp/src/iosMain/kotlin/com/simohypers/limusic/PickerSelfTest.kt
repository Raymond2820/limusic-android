@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.simohypers.limusic

import com.eygraber.uri.Uri
import com.simohypers.limusic.expect.ui.PickedFiles
import com.simohypers.limusic.expect.ui.PickedFolders
import com.simohypers.limusic.expect.ui.fileOp
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.viewModel.pickedFileName
import com.simohypers.limusic.viewModel.readPickedFile
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.dateWithTimeIntervalSinceNow

private const val TAG = "PickerSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_PICKER"

/**
 * 8.1: the document pickers' file handling, without the picker UI (the UI test covers presenting and Cancel).
 *
 * `LIMUSIC_SELFTEST_PICKER=1`, or `=<folder>` for a folder outside the app's sandbox (in the simulator, a Mac
 * path): a file there and one in `tmp/<bundle>-Inbox` (where an `asCopy` pick lands) go through
 * `PickedFiles.adopt` as the picker's delegate hands them over: kept under `Caches/picked/<uuid>/<name>`, read
 * back through `readPickedFile` / `pickedFileName` as the shared code does, then the folder is gone. A missing
 * file gives null and leaves nothing. The folder goes into `PickedFolders` (as the save picker does), is found
 * from the saver's `<folder>/<file>` URL, and a file is written into it inside its scope. `cleanStale` removes a
 * two-day-old folder and keeps a new one. app.log: `Picker self-test: PASS/FAIL`.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestPicker() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Default) {
        delay(2_000)
        val failures = mutableListOf<String>()
        fun check(
            ok: Boolean,
            what: String,
        ) {
            Logger.i(TAG, "Picker self-test: ${if (ok) "ok" else "FAILED"} $what")
            if (!ok) failures += what
        }
        val fm = NSFileManager.defaultManager
        val fs = FileSystem.SYSTEM
        val outside = value.takeIf { it != "1" }?.trimEnd('/')

        // A pick: written where the picker would leave it, adopted, read as the shared code reads it.
        suspend fun pick(
            folder: String,
            name: String,
            label: String,
        ) {
            fm.createDirectoryAtPath(folder, withIntermediateDirectories = true, attributes = null, error = null)
            val source = "$folder/$name"
            val bytes = "{\"songs\":[],\"label\":\"$label\",\"name\":\"$name\"}".encodeToByteArray()
            fs.write(source.toPath()) { write(bytes) }
            val result = PickedFiles.adopt(NSURL.fileURLWithPath(source))
            check(result != null, "$label: adopted")
            result ?: return
            val uri = Uri.parse(result)
            val path = uri.path.orEmpty()
            val folderPath = path.substringBeforeLast('/')
            check(folderPath.substringBeforeLast('/') == PickedFiles.root(), "$label: kept under picked/<uuid>/ ($path)")
            check(path.substringAfterLast('/') == name, "$label: original name in the path")
            check(!fm.fileExistsAtPath(source), "$label: source moved away")
            check(pickedFileName(uri) == name, "$label: pickedFileName = ${pickedFileName(uri)}")
            val read = runCatching { readPickedFile(uri) }.getOrNull()
            check(read?.contentEquals(bytes) == true, "$label: readPickedFile bytes (${read?.size} of ${bytes.size})")
            check(!fm.fileExistsAtPath(folderPath), "$label: picked folder removed after the read")
        }

        val inbox = NSTemporaryDirectory().trimEnd('/') + "/${NSBundle.mainBundle.bundleIdentifier}-Inbox"
        pick(inbox, "Limusic_20261223120000.backup", "inbox")
        if (outside != null) {
            pick(outside, "Mix 夏 #1.json", "outside")
        } else {
            Logger.i(TAG, "Picker self-test: no outside folder given (=<folder>), outside pick skipped")
        }

        // A file that isn't there: null, and no empty folder left behind.
        val before = fm.contentsOfDirectoryAtPath(PickedFiles.root(), error = null)?.size ?: 0
        val missing = PickedFiles.adopt(NSURL.fileURLWithPath("$inbox/not-there.json"))
        val after = fm.contentsOfDirectoryAtPath(PickedFiles.root(), error = null)?.size ?: 0
        check(missing == null && after == before, "missing file: null, nothing left ($before → $after)")

        // Folder registry and scope, as the save picker and backupNative use them.
        val folderPath = outside ?: (NSTemporaryDirectory().trimEnd('/') + "/picker-selftest-folder")
        fm.createDirectoryAtPath(folderPath, withIntermediateDirectories = true, attributes = null, error = null)
        val folderUrl = NSURL.fileURLWithPath(folderPath, isDirectory = true)
        val key = PickedFolders.register(folderUrl)
        val saverUri = folderUrl.URLByAppendingPathComponent("Limusic_20261223120000.backup")?.absoluteString.orEmpty()
        check(PickedFolders.lookup(key) === folderUrl, "folder: found by its own URL")
        check(PickedFolders.lookup(saverUri) === folderUrl, "folder: found from the saver's file URL")
        check(PickedFolders.lookup("file:///nowhere/else.backup") == null, "folder: an unknown URL finds nothing")
        val written = "$folderPath/picker-selftest.txt"
        val wrote =
            PickedFolders.withAccess(folderUrl) {
                runCatching { fs.write(written.toPath()) { writeUtf8("ok") } }.isSuccess
            }
        check(wrote && fm.fileExistsAtPath(written), "folder: write inside its scope")
        fm.removeItemAtPath(written, error = null)
        if (outside == null) fm.removeItemAtPath(folderPath, error = null)

        // Launch clean-up: a two-day-old folder goes, a new one stays.
        val old = "${PickedFiles.root()}/selftest-old"
        val fresh = "${PickedFiles.root()}/selftest-fresh"
        listOf(old, fresh).forEach {
            fm.createDirectoryAtPath(it, withIntermediateDirectories = true, attributes = null, error = null)
        }
        fm.setAttributes(
            mapOf<Any?, Any?>(NSFileModificationDate to NSDate.dateWithTimeIntervalSinceNow(-2 * 86_400.0)),
            ofItemAtPath = old,
            error = null,
        )
        PickedFiles.cleanStale()
        check(!fm.fileExistsAtPath(old) && fm.fileExistsAtPath(fresh), "cleanStale: old folder removed, new one kept")
        fm.removeItemAtPath(fresh, error = null)

        Logger.i(TAG, "Picker self-test: ${if (failures.isEmpty()) "PASS" else "FAIL ($failures)"}")
    }
}

/**
 * For `PickerUITests`: `LIMUSIC_PICKER_FIXTURE=<file>[,<file>…]` copies those files into the app's Documents at
 * launch, so the document picker shows them under On My iPhone > Limusic. Test builds only use it; it replaces files
 * of those names.
 */
internal fun maybePlacePickerFixture() {
    val sources = NSProcessInfo.processInfo.environment["LIMUSIC_PICKER_FIXTURE"] as? String ?: return
    val fm = NSFileManager.defaultManager
    val documents =
        fm.URLForDirectory(NSDocumentDirectory, NSUserDomainMask, appropriateForURL = null, create = true, error = null)?.path
            ?: return
    for (source in sources.split(',')) {
        val target = "$documents/${source.substringAfterLast('/')}"
        fm.removeItemAtPath(target, error = null)
        val error = fileOp { err -> fm.copyItemAtPath(source, toPath = target, error = err) }
        Logger.i(TAG, "picker fixture: ${error ?: "placed in Documents"} (${source.substringAfterLast('/')})")
    }
}
