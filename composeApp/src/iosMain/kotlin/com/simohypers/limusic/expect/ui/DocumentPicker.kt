@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.simohypers.limusic.expect.ui

import com.simohypers.limusic.cachesDir
import com.simohypers.limusic.expect.topViewController
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSDate
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask
import platform.Foundation.timeIntervalSinceDate
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject

private const val TAG = "DocumentPicker"

/**
 * Files the user picked, copied into `Caches/picked/<uuid>/<original name>` so the shared code can read them
 * as plain paths (`readPickedFile`) and the last path segment is still the original name (`pickedFileName`).
 * A folder goes once its file has been read ([release]); anything left from an earlier run goes at launch
 * once it is a day old ([cleanStale]).
 */
internal object PickedFiles {
    private const val MAX_AGE_SECONDS = 86_400.0

    fun root(): String = "${cachesDir()}/picked"

    /**
     * Moves the picker's copy ([url], in `tmp/<bundle>-Inbox` for an `asCopy` pick) into a new `picked/<uuid>/`
     * folder, or copies it when it can't be moved (a file outside the sandbox). Returns the new file URL as a
     * string, or null when nothing could be kept.
     */
    fun adopt(url: NSURL): String? {
        val fm = NSFileManager.defaultManager
        val name = url.lastPathComponent?.takeIf { it.isNotBlank() && it != "/" } ?: "picked"
        val folder = "${root()}/${NSUUID().UUIDString}"
        if (!fm.createDirectoryAtPath(folder, withIntermediateDirectories = true, attributes = null, error = null)) {
            Logger.w(TAG, "picked: cannot create $folder")
            return null
        }
        val target = NSURL.fileURLWithPath("$folder/$name")
        // An asCopy URL needs no security scope; asking for it anyway costs nothing and covers a picker that hands
        // back the original.
        val scoped = url.startAccessingSecurityScopedResource()
        try {
            val moved = fileOp { err -> fm.moveItemAtURL(url, toURL = target, error = err) }
            if (moved != null) {
                val copied = fileOp { err -> fm.copyItemAtURL(url, toURL = target, error = err) }
                if (copied != null) {
                    Logger.w(TAG, "picked: cannot move ($moved) or copy ($copied) $name")
                    fm.removeItemAtPath(folder, error = null)
                    return null
                }
            }
        } finally {
            if (scoped) url.stopAccessingSecurityScopedResource()
        }
        Logger.i(TAG, "picked: $name kept in picked/${folder.substringAfterLast('/')}${if (scoped) " (scoped)" else ""}")
        return target.absoluteString
    }

    /** Removes the `picked/<uuid>/` folder holding [path], once its file has been read. Other paths are left alone. */
    fun release(path: String) {
        val folder = path.substringBeforeLast('/', missingDelimiterValue = "")
        if (folder.substringBeforeLast('/', missingDelimiterValue = "") != root()) return
        NSFileManager.defaultManager.removeItemAtPath(folder, error = null)
    }

    /** At launch: removes the `picked/` folders older than a day. Returns how many went. */
    fun cleanStale(now: NSDate = NSDate()): Int {
        val fm = NSFileManager.defaultManager
        val root = root()
        val names = fm.contentsOfDirectoryAtPath(root, error = null)?.filterIsInstance<String>().orEmpty()
        var removed = 0
        for (name in names) {
            val path = "$root/$name"
            val modified = fm.attributesOfItemAtPath(path, error = null)?.get(NSFileModificationDate) as? NSDate ?: continue
            if (now.timeIntervalSinceDate(modified) > MAX_AGE_SECONDS && fm.removeItemAtPath(path, error = null)) removed++
        }
        if (removed > 0) Logger.i(TAG, "picked: removed $removed stale folder(s)")
        return removed
    }
}

/**
 * Folders picked in this run, by the URL string handed to the shared code. A picked folder's URL is
 * security-scoped: only the NSURL the picker returned opens it, so it is kept here. Nothing is saved as a
 * bookmark: after a relaunch a folder has to be picked again.
 */
internal object PickedFolders {
    private val folders = mutableMapOf<String, NSURL>()

    fun register(url: NSURL): String {
        val key = url.absoluteString ?: url.path.orEmpty()
        folders[key] = url
        return key
    }

    /** The picked folder for [uri]: the folder itself, or the folder a file URL inside it names. */
    fun lookup(uri: String): NSURL? {
        folders[uri]?.let { return it }
        val parent = NSURL.URLWithString(uri)?.URLByDeletingLastPathComponent?.absoluteString ?: return null
        return folders[parent] ?: folders[parent.trimEnd('/')]
    }

    /** Runs [block] inside the folder's security scope. */
    fun <T> withAccess(
        folder: NSURL,
        block: () -> T,
    ): T {
        val scoped = folder.startAccessingSecurityScopedResource()
        try {
            return block()
        } finally {
            if (scoped) folder.stopAccessingSecurityScopedResource()
        }
    }
}

/** Runs a Foundation call that reports through an NSError out-parameter; returns null on success, else the error text. */
@OptIn(BetaInteropApi::class)
internal fun fileOp(call: (kotlinx.cinterop.CPointer<ObjCObjectVar<NSError?>>) -> Boolean): String? =
    memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        if (call(err.ptr)) null else err.value?.localizedDescription ?: "unknown error"
    }

/** UIKit holds a picker's delegate weakly: the launcher keeps it for as long as the picker is up. */
private class PickerDelegate(
    private val onPicked: (NSURL?) -> Unit,
) : NSObject(),
    UIDocumentPickerDelegateProtocol {
    private var answered = false

    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) = answer(didPickDocumentsAtURLs.firstOrNull() as? NSURL)

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = answer(null)

    private fun answer(url: NSURL?) {
        if (answered) return
        answered = true
        onPicked(url)
    }
}

internal enum class PickKind { File, Folder }

/**
 * Presents a document picker for one file ([PickKind.File], copied) or one folder ([PickKind.Folder],
 * security-scoped). [onPicked] gets the picked URL, or null on cancel, swipe-down, or when there is nothing
 * to present from. Returns the delegate, which the caller must keep until [onPicked] runs.
 */
internal fun presentDocumentPicker(
    kind: PickKind,
    onPicked: (NSURL?) -> Unit,
): Any? {
    val presenter = topViewController()
    if (presenter == null) {
        Logger.w(TAG, "picker: no view controller to present from")
        onPicked(null)
        return null
    }
    val picker =
        when (kind) {
            PickKind.File -> UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
            PickKind.Folder ->
                UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeFolder)).apply {
                    // Start in On My iPhone > Limusic (the app's Documents): one tap on Open saves the backup there.
                    directoryURL =
                        NSFileManager.defaultManager.URLForDirectory(NSDocumentDirectory, NSUserDomainMask, null, true, null)
                }
        }
    picker.allowsMultipleSelection = false
    val delegate = PickerDelegate(onPicked)
    picker.delegate = delegate
    presenter.presentViewController(picker, animated = true, completion = null)
    return delegate
}
