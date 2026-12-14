package com.openautolink.app.session

import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidAutoControlAreaPolicyTest {
    @Test fun controlAreaIsAppliedInBothAndroidAutoDisplayModes() {
        val expected = AndroidAutoControlArea(top = 11, bottom = 13, left = 17, right = 19)
        for (mode in listOf("system_ui_visible", "fullscreen_immersive")) {
            assertEquals(
                expected,
                AndroidAutoControlAreaPolicy.effectiveInsets(mode, 11, 13, 17, 19),
            )
        }
    }
}
