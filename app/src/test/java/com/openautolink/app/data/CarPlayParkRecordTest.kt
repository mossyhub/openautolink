package com.openautolink.app.data

import org.junit.Assert.*
import org.junit.Test

class CarPlayParkRecordTest {
    @Test fun obsoleteCarPlayRestrictionCapabilityIsNotSaved() {
        val record="{\"enabled\":true,\"alwaysInPark\":true,\"drivingRestrictionsEnabled\":true}"
        val encoded=CarPlaySettings.encode(CarPlaySettings.decode(record))
        assertTrue("shared Park choice lost: $encoded", encoded.contains("\"alwaysInPark\":true"))
        assertFalse("obsolete capability leaked into record: $encoded", encoded.contains("drivingRestrictionsEnabled"))
    }
}
