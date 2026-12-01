package com.openautolink.app.ui.projection

import org.junit.Assert.*
import org.junit.Test

class GmProjectionCommandsTest {
    @Test fun retryCanReplaceItsSamePeerButCannotStealOtherHealthyProjection() {
        assertTrue(GmProjectionCommands.canReplace("aa", "AA", departed = false, explicitRetry = true))
        assertFalse(GmProjectionCommands.canReplace("aa", "AA", departed = false, explicitRetry = false))
        assertFalse(GmProjectionCommands.canReplace("aa", "bb", departed = false, explicitRetry = true))
        assertTrue(GmProjectionCommands.canReplace("aa", "bb", departed = true, explicitRetry = false))
        assertFalse(GmProjectionCommands.canReplace(null, "bb", departed = true, explicitRetry = true))
    }

    @Test fun returnSuppressesCarPlayButDoesNotSuppressExactAndroidAutoRoute() {
        assertEquals(GmProjectionCommands.Route.CARPLAY, GmProjectionCommands.route(true, true, false))
        assertEquals(GmProjectionCommands.Route.WAIT, GmProjectionCommands.route(true, true, true))
        assertEquals(GmProjectionCommands.Route.ANDROID_AUTO, GmProjectionCommands.route(false, true, true))
        assertEquals(GmProjectionCommands.Route.WAIT, GmProjectionCommands.route(true, false, false))
    }

    @Test fun gmObservationRequiresAGmPhoneSourceAndWirelessAndroidAuto() {
        assertTrue(GmProjectionCommands.observesGmHandoff(gmPhonesAvailable = true, wppTransport = true))
        assertFalse(GmProjectionCommands.observesGmHandoff(gmPhonesAvailable = false, wppTransport = true))
        assertFalse(GmProjectionCommands.observesGmHandoff(gmPhonesAvailable = true, wppTransport = false))
    }
}
