package com.openautolink.app.transport

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process preference admission, separate from cable and protocol ownership. Unknown is closed.
 * Revision tickets prevent an ON/OFF round trip from reviving an old wireless producer. */
class ProjectionConnectionPolicy {
    data class Snapshot(
        val loaded: Boolean = false,
        val wiredOnly: Boolean = false,
        val revision: Long = 0,
        val retirementRequired: Boolean = false,
        val androidAutoAllowed: Boolean = true,
        val androidAutoRevision: Long = 0,
        val askAtStartup: Boolean = false,
        val askForWirelessProtocol: Boolean = false,
    ) {
        val wirelessAllowed: Boolean get() = loaded && !wiredOnly && !retirementRequired
    }
    data class AaWirelessTicket internal constructor(val wirelessRevision: Long, val aaRevision: Long)
    val androidAutoAllowed: Boolean get() = current.value.androidAutoAllowed
    fun aaWirelessTicket(): AaWirelessTicket? = current.value.let {
        if (it.wirelessAllowed && it.androidAutoAllowed) AaWirelessTicket(it.revision, it.androidAutoRevision) else null
    }
    fun admitsAndroidAuto(ticket: AaWirelessTicket?): Boolean = ticket != null && aaWirelessTicket() == ticket
    fun permitsAndroidAuto(transport: String): Boolean = current.value.let {
        it.androidAutoAllowed && (transport == "usb" || it.wirelessAllowed)
    }
    private val current = MutableStateFlow(Snapshot())
    val state = current.asStateFlow()
    val wirelessAllowed: Boolean get() = current.value.wirelessAllowed
    fun permits(transport: String): Boolean = transport == "usb" || wirelessAllowed
    fun wirelessTicket(): Long? = current.value.takeIf { it.wirelessAllowed }?.revision
    fun admits(ticket: Long?): Boolean = ticket != null && current.value.let { it.wirelessAllowed && it.revision == ticket }
    @Synchronized internal fun observe(wiredOnly: Boolean, androidAutoAllowed: Boolean = true,
        askAtStartup: Boolean = false, askForWirelessProtocol: Boolean = false) {
        val old = current.value
        val transportChanged = !old.loaded || old.wiredOnly != wiredOnly
        val aaChanged = !old.loaded || old.androidAutoAllowed != androidAutoAllowed
        if (!transportChanged && !aaChanged && old.askAtStartup == askAtStartup && old.askForWirelessProtocol == askForWirelessProtocol) return
        current.value = Snapshot(
            loaded = true, wiredOnly = wiredOnly,
            revision = old.revision + if (transportChanged) 1 else 0,
            retirementRequired = old.retirementRequired || wiredOnly,
            androidAutoAllowed = androidAutoAllowed,
            androidAutoRevision = old.androidAutoRevision + if (aaChanged) 1 else 0,
            askAtStartup = askAtStartup, askForWirelessProtocol = askForWirelessProtocol,
        )
    }
    @Synchronized fun retired(revision: Long) {
        if (current.value.revision == revision) current.value = current.value.copy(retirementRequired = false)
    }
    @Synchronized internal fun unavailable() {
        val old = current.value
        current.value = Snapshot(revision = old.revision + 1, retirementRequired = true,
            androidAutoAllowed = old.androidAutoAllowed, androidAutoRevision = old.androidAutoRevision + 1)
    }
}
