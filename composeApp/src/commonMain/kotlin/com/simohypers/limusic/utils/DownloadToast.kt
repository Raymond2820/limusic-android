package com.simohypers.limusic.utils

import com.simohypers.limusic.common.Connectivity
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.download_waiting_offline
import limusic.composeapp.generated.resources.downloading
import org.jetbrains.compose.resources.getString

/**
 * The toast shown when downloads are queued. With no network the queue just waits, so say so
 * instead of "Downloading" (the Downloads tab then shows "Waiting for a connection").
 */
suspend fun downloadingToast(): String =
    getString(if (Connectivity.state.value.hasNetwork) Res.string.downloading else Res.string.download_waiting_offline)
