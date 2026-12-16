package com.simohypers.limusic.common

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Network.nw_endpoint_copy_address_string
import platform.Network.nw_interface_get_name
import platform.Network.nw_path_enumerate_gateways
import platform.Network.nw_path_enumerate_interfaces
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_monitor_t
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_t
import platform.darwin.dispatch_queue_create
import platform.posix.free

/**
 * True while the network in use costs the listener data: cellular, or a phone's hotspot. iOS's
 * "expensive", Android's metered. Wi-Fi only downloads wait while it holds. False until the
 * first answer, as Android's requirements assume a network that is there.
 */
object NetworkCost {
    private val _expensive = MutableStateFlow(false)
    val expensive: StateFlow<Boolean> = _expensive.asStateFlow()

    /** Set by the path monitor; the download self-test sets it too, to stand in for cellular. */
    fun update(expensive: Boolean) {
        _expensive.value = expensive
    }
}

private var monitor: nw_path_monitor_t = null

/**
 * Feeds [Connectivity] and [NetworkCost] from iOS's path monitor for the life of the process: the
 * counterpart of Android's watchConnectivity. Call once, at launch.
 *
 * iOS hands out no network handle, so one is made from the path's interfaces and gateways: a move
 * from Wi-Fi to cellular, or from one Wi-Fi to another, gives a new one, which [Connectivity]
 * counts as a reconnect. A satisfied path stands in for Android's validated network.
 */
@OptIn(ExperimentalForeignApi::class)
fun watchConnectivity() {
    if (monitor != null) return
    val created = nw_path_monitor_create()
    monitor = created
    nw_path_monitor_set_update_handler(created) { path: nw_path_t ->
        val satisfied = nw_path_get_status(path) == nw_path_status_satisfied
        NetworkCost.update(satisfied && nw_path_is_expensive(path))
        Connectivity.update(if (satisfied) networkKey(path) else null, satisfied)
    }
    // The handler's first call comes at once with the current path, so nothing reads the default for long.
    nw_path_monitor_set_queue(created, dispatch_queue_create("limusic.connectivity", null))
    nw_path_monitor_start(created)
}

@OptIn(ExperimentalForeignApi::class)
private fun networkKey(path: nw_path_t): Long {
    val parts = mutableListOf<String>()
    nw_path_enumerate_interfaces(path) { iface ->
        nw_interface_get_name(iface)?.toKString()?.let(parts::add)
        true
    }
    nw_path_enumerate_gateways(path) { gateway ->
        nw_endpoint_copy_address_string(gateway)?.let {
            parts += it.toKString()
            free(it)
        }
        true
    }
    // Never 0 or null: a path with nothing to tell it apart is still a network.
    return parts.joinToString("|").hashCode().toLong() + Int.MAX_VALUE.toLong() + 1
}
