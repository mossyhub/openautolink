package com.openautolink.app.transport.bluetooth

import org.junit.Assert.*
import org.junit.Test

class DirectWppWindowTest {
    @Test fun noClientBeforeStartAndEitherPhoneMayUseItsCurrentAddress() {
        var time = 0L
        var current = true
        for (host in listOf("192.0.2.12", "192.0.2.29")) {
            val window = DirectWppWindow({ time }, { current })
            assertTrue(window.canOffer())
            assertFalse(window.accepts(host))
            assertTrue(window.open())
            assertFalse(window.accepts("192.0.3.2"))
            assertTrue(window.take(host))
            assertFalse(window.take(host))
            time += 100
        }
    }

    @Test fun oldBluetoothReceiptOrChangedNetworkInvalidatesOfferAndAccept() {
        var current = true
        val window = DirectWppWindow({ 1L }, { current })
        assertTrue(window.open())
        assertTrue(window.accepts("192.0.2.19"))
        current = false
        assertFalse(window.canOffer())
        assertFalse(window.take("192.0.2.19"))
    }

    @Test fun startIsOneShotAndDoesNotExtendDeadlineEvenIfRepeated() {
        var time = 0L
        val window = DirectWppWindow({ time }, { true })
        assertTrue(window.open())
        time = DirectWppWindow.ACCEPT_MS - 1
        assertTrue(window.accepts("192.0.2.8"))
        assertFalse(window.open())
        time++
        assertFalse(window.take("192.0.2.8"))
        assertFalse(window.canOffer())
    }

    @Test fun unofferedOrRetiredWindowCannotOpenLater() {
        var time = 0L
        val staged = DirectWppWindow({ time }, { true })
        time = DirectWppWindow.PREPARE_MS
        assertFalse(staged.open())
        val revoked = DirectWppWindow({ time }, { true })
        revoked.revoke()
        assertFalse(revoked.open())
    }

    private fun DirectWppWindow(clock: () -> Long, current: () -> Boolean) =
        DirectWppWindow(clock, current) { address -> address.startsWith("192.0.2.") }
}
