package com.openautolink.app.ui.projection

/** One per-drive request. Neither merely showing a choice nor an Activity resume grants admission. */
internal class WirelessDriveChoice {
    companion object {
        val process = WirelessDriveChoice()
        const val RECLAIM_GRACE_MS = 20_000L
    }
    enum class Phone { ANDROID_AUTO, CARPLAY }
    class Prompt internal constructor()

    private var epoch = -1L
    private var chosen: Phone? = null
    private var prompt: Prompt? = null
    private var automaticForDrive = false
    private var retiringPeer: Pair<Phone, String>? = null
    private var retiringUntil = 0L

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
    }

    /** Reopen both routes without changing the saved startup choice. */
    @Synchronized fun useCarPhoneSettings(epoch: Long, outgoing: Pair<Phone, String>?, now: Long) {
        begin(epoch)
        chosen = null
        prompt = null
        automaticForDrive = true
        retiringPeer = outgoing
        retiringUntil = now + RECLAIM_GRACE_MS
    }

    @Synchronized fun permitsPeer(epoch: Long, phone: Phone, address: String, now: Long): Boolean {
        val peer = retiringPeer ?: return true
        return this.epoch != epoch || now >= retiringUntil || peer.first != phone || !peer.second.equals(address, true)
    }

    @Synchronized fun clearPeerHold() { retiringPeer = null }
}
