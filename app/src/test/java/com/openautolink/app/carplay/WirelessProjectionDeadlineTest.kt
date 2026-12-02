package com.openautolink.app.carplay

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class WirelessProjectionDeadlineTest {
    private val twoMinutes = TimeUnit.SECONDS.toNanos(120)

    @Test fun noQualifiedProjectionTimesOutAtTheOriginalBoundary() {
        val deadline = WirelessProjectionDeadline(100)
        assertEquals(WirelessProjectionDeadline.Decision.WAIT, deadline.poll(100 + twoMinutes - 1) { error("not needed before deadline") })
        assertEquals(WirelessProjectionDeadline.Decision.TIMEOUT, deadline.poll(100 + twoMinutes) { null })
    }

    @Test fun renderedProjectionOutlivesPendingAccessoryTunnel() {
        val owner = Any()
        val deadline = WirelessProjectionDeadline(100)
        assertEquals(WirelessProjectionDeadline.Decision.RETAIN, deadline.poll(100 + twoMinutes) { owner })
        assertTrue(deadline.retains(owner))
        assertEquals(WirelessProjectionDeadline.Decision.WAIT, deadline.poll(100 + 2 * twoMinutes) { owner })
    }

    @Test fun endedOrReplacedProjectionDoesNotInheritTheDeadlineExemption() {
        data class Session(val label: String)
        val first = Session("same")
        val next = Session("same")
        val deadline = WirelessProjectionDeadline(100)
        assertEquals(WirelessProjectionDeadline.Decision.RETAIN, deadline.poll(100 + twoMinutes) { first })
        assertFalse(deadline.retains(next))
        assertFalse(deadline.retains(null))
        assertEquals(WirelessProjectionDeadline.Decision.END, deadline.poll(100 + twoMinutes + 1) { next })
        assertEquals(WirelessProjectionDeadline.Decision.END, deadline.poll(100 + twoMinutes + 2) { null })
    }
}
