package com.openautolink.app.ui.projection

/** One per-drive request. Neither merely showing a choice nor an Activity resume grants admission. */
internal class WirelessDriveChoice {
    companion object {
        val process = WirelessDriveChoice()
        const val RECLAIM_GRACE_MS = 20_000L
        const val REVERSE_SWITCH_MAX_MS = 60_000L
        const val REVERSE_SWITCH_AFTER_RETURN_MS = 8_000L
    }
    enum class Phone { ANDROID_AUTO, CARPLAY }
    class Prompt internal constructor()
    class CarPlayReclaimHold internal constructor(internal val until: Long)

    private var epoch = -1L
    private var chosen: Phone? = null
    private var prompt: Prompt? = null
    private var automaticForDrive = false
    private var retiringPeer: Pair<Phone, String>? = null
    private var retiringUntil = 0L
    private var carPlayReclaimHold: CarPlayReclaimHold? = null

    @Synchronized fun permits(epoch: Long, ask: Boolean, phone: Phone): Boolean =
        if (this.epoch == epoch && chosen != null) chosen == phone
        else !ask || (this.epoch == epoch && automaticForDrive)

    private fun begin(epoch: Long) {
        if (this.epoch != epoch) {
            this.epoch = epoch
            chosen = null
            prompt = null
            automaticForDrive = false
            retiringPeer = null
            carPlayReclaimHold = null
        }
    }

    @Synchronized fun offer(epoch: Long, ask: Boolean, parkedAndIdle: Boolean): Prompt? {
        begin(epoch)
        if (!ask || !parkedAndIdle || chosen != null || automaticForDrive) {
            prompt = null
            return null
        }
        return prompt ?: Prompt().also { prompt = it }
    }

    @Synchronized fun choose(ticket: Prompt, epoch: Long, eligible: Boolean, phone: Phone): Boolean {
        if (!eligible || this.epoch != epoch || prompt !== ticket) return false
        selectExplicitly(epoch, phone)
        return true
    }

    @Synchronized fun selectExplicitly(epoch: Long, phone: Phone) {
        begin(epoch)
        chosen = phone
        prompt = null
        retiringPeer = null
        carPlayReclaimHold = null
    }

    /** Reopen both routes without changing the saved startup choice. */
    @Synchronized fun useCarPhoneSettings(epoch: Long, outgoing: Pair<Phone, String>?, now: Long) {
        begin(epoch)
        chosen = null
        prompt = null
        automaticForDrive = true
        retiringPeer = outgoing
        retiringUntil = now + RECLAIM_GRACE_MS
        carPlayReclaimHold = null
    }

    /** After yielding a wireless CarPlay owner, keep its automatic reclaim behind the chooser. */
    @Synchronized fun holdCarPlayForAndroidAuto(epoch: Long, now: Long): CarPlayReclaimHold {
        check(this.epoch == epoch && automaticForDrive)
        return CarPlayReclaimHold(now + REVERSE_SWITCH_MAX_MS).also { carPlayReclaimHold = it }
    }

    @Synchronized fun blocksCarPlayReclaim(epoch: Long, now: Long): Boolean =
        this.epoch == epoch && carPlayReclaimHold?.let { now < it.until } == true

    @Synchronized fun releaseCarPlayReclaim(hold: CarPlayReclaimHold): Boolean {
        if (carPlayReclaimHold !== hold) return false
        carPlayReclaimHold = null
        return true
    }

    @Synchronized fun permitsPeer(epoch: Long, phone: Phone, address: String, now: Long): Boolean {
        val peer = retiringPeer ?: return true
        return this.epoch != epoch || now >= retiringUntil || peer.first != phone || !peer.second.equals(address, true)
    }

    @Synchronized fun clearPeerHold() { retiringPeer = null }
}
