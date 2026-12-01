package com.openautolink.app.ui.projection

import com.openautolink.app.transport.bluetooth.VehiclePhoneHandoffState
import org.junit.Assert.*
import org.junit.Test

class SavedIphoneConnectionRequestTest {
    private val a = "02:00:00:11:22:31"
    private val b = "02:00:00:11:22:32"
    private val empty = VehiclePhoneHandoffState()
    private fun request() = SavedIphoneConnectionRequest(a, 3, 7, empty)

    @Test fun delayedGrantCannotCrossIgnitionOrAnotherCommand() {
        assertFalse(request().consume(a, null, 7, empty))
        assertFalse(request().consume(a, 4, 7, empty))
        assertFalse(request().consume(a, 3, 8, empty))
    }

    @Test fun delayedGrantCannotRedirectToKnownAmbiguousOrChangedSavedPhone() {
        val known = empty.connected(b, true)
        assertFalse(request().consume(a, 3, 7, known))
        assertFalse(request().consume(a, 3, 7, known.connected(a, true)))
        assertFalse(request().consume(a, 3, 7, known.disconnected(b)))
        assertFalse(request().consume(b, 3, 7, empty))
    }

    @Test fun delayedGrantCannotTakeNewPeerOnSameListenerOrAnIdleSuccessor() {
        val listener = Any()
        fun owner(lifecycle: Long = 1, start: Long = 2, session: Any? = listener,
                  peer: Any? = null, active: Boolean = false, inFlight: Boolean = false) =
            AndroidAutoOwnerReceipt(lifecycle, start, session, peer, active, inFlight)
        val before = owner()
        assertTrue(before.matches(owner()))
        assertFalse(before.matches(owner(peer = Any(), active = true)))
        assertFalse(before.matches(owner(inFlight = true)))
        assertFalse(before.matches(owner(session = Any())))
        assertFalse(before.matches(owner(start = 3)))
        assertFalse(before.matches(owner(lifecycle = 2)))
        // Friendly-name/address equality cannot confer a different live peer object.
        val peer = Any()
        assertTrue(owner(peer = peer, active = true).matches(owner(peer = peer, active = true)))
        assertFalse(owner(peer = peer, active = true).matches(owner(peer = Any(), active = true)))
    }

    @Test fun stillCurrentGrantRunsExactlyOnceAndInvalidResultCannotBeReplayed() {
        val r = request()
        assertTrue(r.consume(a, 3, 7, empty))
        assertFalse(r.consume(a, 3, 7, empty))
        val stale = request()
        assertFalse(stale.consume(a, 3, 7, null))
        assertFalse(stale.consume(a, 3, 7, empty))
    }
}
