package com.simohypers.limusic.expect

import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.UIKit.UIAlertAction
import platform.UIKit.UIAlertActionStyleDefault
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
