package com.openautolink.app.transport.bluetooth

/** A raw ignition receipt plus a nonrenewable epoch across LOCK/OFF. */
internal data class GmIgnitionEpoch(val generation: Long = 0, private val raw: Int? = null, private val parkedEpoch: Boolean = false) {
    val running: Boolean get() = raw == 4 || raw == 5

    fun observed(raw: Int?): GmIgnitionEpoch = when (raw) {
        1, 2 -> copy(generation = if (parkedEpoch) generation else generation + 1, raw = raw, parkedEpoch = true)
        4, 5 -> copy(raw = raw, parkedEpoch = false)
        else -> copy(raw = raw)
    }

    fun permits(selectionGeneration: Long): Boolean = running && generation == selectionGeneration
}
