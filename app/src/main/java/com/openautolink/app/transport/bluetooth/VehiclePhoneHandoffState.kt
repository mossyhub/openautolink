package com.openautolink.app.transport.bluetooth

import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

private val addressFormat = Regex("[0-9A-F]{2}(?::[0-9A-F]{2}){5}")
private fun phoneKey(raw: String): String? = raw.uppercase(Locale.ROOT).takeIf {
    addressFormat.matches(it) && it != "00:00:00:00:00:00" && it != "02:00:00:00:00:00"
}

/** In-memory-only facts from the current Bluetooth epoch, never preferences or discovery names. */
internal class VehiclePhoneHandoffState private constructor(
    val revision: Long,
    private val connected: Map<String, Peer>,
    private val departed: Set<String>,
) {
    constructor() : this(0, emptyMap(), emptySet())

    class Peer(val address: String, val offersIap2: Boolean)

    val hasConnectedPeers: Boolean get() = connected.isNotEmpty()
    fun single(): Peer? = connected.values.singleOrNull()
    fun contains(address: String): Boolean = phoneKey(address) in connected
    fun replaces(address: String): Boolean {
        val old = phoneKey(address) ?: return false
        return old in departed && single()?.let { it.address != old } == true
    }

    fun connected(address: String, offersIap2: Boolean): VehiclePhoneHandoffState {
        val id = phoneKey(address) ?: return this
        val current = connected[id]
        if (current != null && (current.offersIap2 || !offersIap2)) return this
        if (current == null && connected.size >= MAX_DEVICES) return reset()
        return VehiclePhoneHandoffState(revision + 1, connected + (id to Peer(id, offersIap2)), departed - id)
    }

    fun disconnected(address: String): VehiclePhoneHandoffState {
        val id = phoneKey(address) ?: return this
        if (id in departed && id !in connected) return this
        return VehiclePhoneHandoffState(revision + 1, connected - id, (departed + id).takeLastBounded())
    }

    fun iap2Found(address: String): VehiclePhoneHandoffState =
        if (contains(address)) connected(address, offersIap2 = true) else this

    fun pulse(): VehiclePhoneHandoffState = VehiclePhoneHandoffState(revision + 1, connected, departed)

    fun reset(): VehiclePhoneHandoffState = VehiclePhoneHandoffState(revision + 1, emptyMap(), emptySet())

    private fun Set<String>.takeLastBounded() = toList().takeLast(MAX_DEVICES).toSet()

    private companion object {
        const val MAX_DEVICES = 16
    }
}

/** WPP-only bond lifetimes. No HFP identity, persistence, or history of revoked addresses. */
internal class VehiclePhoneWppBonds {
    private val generations = linkedMapOf<String, Long>()
    private var lastGeneration = 0L

    fun capture(address: String, stillBonded: (String) -> Boolean): (() -> Boolean)? {
        val key = phoneKey(address) ?: return null
        val exact = captureGeneration(key)
        fun current(): Boolean {
            if (!isCurrent(key, exact)) return false
            // Never hold the generation monitor during a Bluetooth call. Recheck
            // afterward in case a protected bond-loss broadcast raced the read.
            if (!stillBonded(key)) {
                revokeIfCurrent(key, exact)
                return false
            }
            return isCurrent(key, exact)
        }
        return if (current()) ::current else null
    }

    @Synchronized private fun captureGeneration(key: String): Long = generations.getOrPut(key) {
        if (generations.size == MAX_TRACKED_BONDS) generations.remove(generations.keys.first())
        ++lastGeneration
    }

    @Synchronized private fun isCurrent(key: String, exact: Long): Boolean = generations[key] == exact

    @Synchronized private fun revokeIfCurrent(key: String, exact: Long) {
        if (generations[key] == exact) generations.remove(key)
    }

    @Synchronized fun revoke(address: String) {
        phoneKey(address)?.let(generations::remove)
    }

    @Synchronized fun revokeAll() {
        generations.clear()
    }

    private companion object { const val MAX_TRACKED_BONDS = 16 }
}

/** Captured with the actual endpoint; a queued send cannot inherit a new peer or controller. */
internal class VehiclePhoneWppGate {
    private class Binding(
        val owner: Any,
        val captureCallerPermit: (String) -> (() -> Boolean)?,
    )
    private class Registration(val binding: Binding?)
    private val registration = AtomicReference(Registration(null))

    fun bind(
        owner: Any,
        captureCallerPermit: (String) -> (() -> Boolean)?,
    ) {
        registration.set(Registration(Binding(owner, captureCallerPermit)))
    }

    fun clear(owner: Any) {
        registration.updateAndGet { if (it.binding?.owner === owner) Registration(null) else it }
    }

    fun invalidate(owner: Any) {
        registration.updateAndGet { if (it.binding?.owner === owner) Registration(it.binding) else it }
    }

    /** Retain the exact source permit alongside the exact controller registration. */
    fun admit(address: String): (() -> Boolean)? {
        val epoch = registration.get()
        val binding = epoch.binding ?: return { registration.get() === epoch }
        val callerCurrent = binding.captureCallerPermit(address) ?: return null
        if (registration.get() !== epoch) return null
        return {
            registration.get() === epoch && callerCurrent() && registration.get() === epoch
        }
    }

    companion object { val process = VehiclePhoneWppGate() }
}
