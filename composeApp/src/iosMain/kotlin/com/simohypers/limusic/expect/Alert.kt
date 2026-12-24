package com.simohypers.limusic.expect

import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import platform.UIKit.UIAlertAction
import platform.UIKit.UIAlertActionStyleCancel
import platform.UIKit.UIAlertActionStyleDefault
import platform.UIKit.UIAlertActionStyleDestructive
import platform.UIKit.UIAlertController
import platform.UIKit.UIAlertControllerStyleAlert

/** A plain alert with one button, over whatever is on top (it waits for nothing). Safe to call from any thread. */
internal suspend fun showAlert(
    title: String,
    message: String,
    button: String,
) = withContext(Dispatchers.Main) {
    val top = topViewController()
    if (top == null) {
        Logger.w("Alert", "no view controller for \"$title\"")
        return@withContext
    }
    val alert = UIAlertController.alertControllerWithTitle(title, message, UIAlertControllerStyleAlert)
    alert.addAction(UIAlertAction.actionWithTitle(button, UIAlertActionStyleDefault, handler = null))
    top.presentViewController(alert, animated = true, completion = null)
}

/**
 * An alert with a destructive [confirm] button and [cancel]: true when the user taps [confirm]. With no view
 * controller to show it on, the answer is false (nothing happens).
 */
internal suspend fun confirmAlert(
    title: String,
    message: String,
    confirm: String,
    cancel: String,
): Boolean =
    withContext(Dispatchers.Main) {
        val top = topViewController()
        if (top == null) {
            Logger.w("Alert", "no view controller for \"$title\"")
            return@withContext false
        }
        suspendCancellableCoroutine { continuation ->
            val alert = UIAlertController.alertControllerWithTitle(title, message, UIAlertControllerStyleAlert)
            alert.addAction(UIAlertAction.actionWithTitle(cancel, UIAlertActionStyleCancel) { _ -> continuation.resume(false) })
            alert.addAction(UIAlertAction.actionWithTitle(confirm, UIAlertActionStyleDestructive) { _ -> continuation.resume(true) })
            continuation.invokeOnCancellation { alert.dismissViewControllerAnimated(true, completion = null) }
            top.presentViewController(alert, animated = true, completion = null)
        }
    }

/** An alert whose one button runs [onTap] (on main). Returns once it is shown. */
internal suspend fun showFinalAlert(
    title: String,
    message: String,
    button: String,
    onTap: () -> Unit,
) = withContext(Dispatchers.Main) {
    val top = topViewController()
    if (top == null) {
        Logger.w("Alert", "no view controller for \"$title\"")
        onTap()
        return@withContext
    }
    val alert = UIAlertController.alertControllerWithTitle(title, message, UIAlertControllerStyleAlert)
    alert.addAction(UIAlertAction.actionWithTitle(button, UIAlertActionStyleDefault) { _ -> onTap() })
    top.presentViewController(alert, animated = true, completion = null)
}
