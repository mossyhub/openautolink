package com.openautolink.app.chargeprep

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Silences the phone's directions for one handed-off destination; any other route is audible. */
internal object ChargePrepMute {
    private val _destination = MutableStateFlow<String?>(null)
    val destination: StateFlow<String?> = _destination.asStateFlow()

    fun mute(destination: String) { _destination.value = destination }
    fun clear() { _destination.value = null }
    fun covers(current: String?): Boolean = current != null && current == _destination.value
}
