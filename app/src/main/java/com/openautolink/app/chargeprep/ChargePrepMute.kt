package com.openautolink.app.chargeprep

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Silences the phone's directions for one handed-off destination; any other route is audible. */
internal object ChargePrepMute {
    private val _destination = MutableStateFlow<String?>(null)
    val destination: StateFlow<String?> = _destination.asStateFlow()

    /** The destination last handed to the car's Maps, so its mute can be changed afterwards. */
    private val _sent = MutableStateFlow<String?>(null)
    val sent: StateFlow<String?> = _sent.asStateFlow()

    fun markSent(destination: String) { _sent.value = destination }
    fun mute(destination: String) { _destination.value = destination }
    fun clear() { _destination.value = null }
    fun endRoute() { clear(); _sent.value = null }
    fun covers(current: String?): Boolean = current != null && current == _destination.value
}
