package com.openautolink.app.ui.projection

import com.openautolink.app.transport.bluetooth.VehiclePhoneHandoffState
import com.openautolink.app.carplay.CarPlayCoordinator
import java.util.concurrent.atomic.AtomicBoolean

/** Session/peer identity, not a merely installed WPP listener or a friendly phone name. */
internal class AndroidAutoOwnerReceipt(
    private val lifecycle: Long,
    private val startGeneration: Long,
    private val session: Any?,
    private val admittedPeer: Any?,
    private val nonIdle: Boolean,
    private val handshakeInFlight: Boolean,
) {
    fun matches(other: AndroidAutoOwnerReceipt): Boolean = lifecycle == other.lifecycle &&
        startGeneration == other.startGeneration && session === other.session &&
        admittedPeer === other.admittedPeer && nonIdle == other.nonIdle && handshakeInFlight == other.handshakeInFlight
}

internal class WirelessIphoneOwnerReceipt(
    val androidAuto: AndroidAutoOwnerReceipt,
    val carPlay: CarPlayCoordinator.OwnerReceipt,
    val usbEpoch: Long,
)

/** A specific saved-iPhone tap, never a generic retry after a permission prompt. */
internal class SavedIphoneConnectionRequest(
    val address: String,
    private val ignition: Long,
    private val command: Long,
    private val absence: VehiclePhoneHandoffState?,
    val explicitWirelessChoice: Boolean = false,
    val startupPrompt: WirelessDriveChoice.Prompt? = null,
    val ownerReceipt: WirelessIphoneOwnerReceipt? = null,
) {
    private val consumed = AtomicBoolean()

    fun isCurrent(address: String?, ignition: Long?, command: Long, selection: VehiclePhoneHandoffState?): Boolean =
        this.address == address && this.ignition == ignition && this.command == command &&
            selection === absence && selection?.hasConnectedPeers != true

    fun consume(address: String?, ignition: Long?, command: Long, selection: VehiclePhoneHandoffState?): Boolean =
        consumed.compareAndSet(false, true) && isCurrent(address, ignition, command, selection)
}
