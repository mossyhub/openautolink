package com.openautolink.app.carplay

import com.openautolink.app.data.CarPlaySettings
import org.junit.Assert.*
import org.junit.Test

class CarPlayRestrictionPolicyTest {
    @Test fun restrictionsAlwaysFollowTheSharedParkChoice() {
        val real=CarPlayRestrictionPolicy.from(CarPlaySettings())
        assertTrue(real.enabled)
        assertFalse(real.alwaysInPark)

        val overridden=CarPlayRestrictionPolicy.from(CarPlaySettings(alwaysInPark=true))
        assertTrue(overridden.enabled)
        assertTrue(overridden.alwaysInPark)
    }
}
