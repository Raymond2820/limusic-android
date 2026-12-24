package com.simohypers.limusic.expect

import platform.UIKit.UIApplication
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene

/**
 * The view controller on top of the foreground key window: Compose's, or whatever it presented. Sheets
 * (share sheet, document pickers) are presented from it. Must run on the main thread.
 */
internal fun topViewController(): UIViewController? {
    val scenes = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
    val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive } ?: scenes.firstOrNull()
    val windows = scene?.windows?.filterIsInstance<UIWindow>().orEmpty()
    val window = windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
    var top = window?.rootViewController ?: return null
    while (true) {
        val next = top.presentedViewController ?: break
        // A sheet that is already going away can't present another one.
        if (next.isBeingDismissed()) break
        top = next
    }
    return top
}
