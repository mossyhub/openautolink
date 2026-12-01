package com.openautolink.app.ui.projection


import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PhoneSwitcherPolicyTest {
    @Test fun switchRequiresWirelessAndNoWiredOwner() {
        assertTrue(PhoneSwitcherPolicy.visible(true, "wpp", false, false))
        assertTrue(PhoneSwitcherPolicy.visible(false, "usb", true, false))
        assertFalse(PhoneSwitcherPolicy.visible(true, "usb", false, false))
        assertFalse(PhoneSwitcherPolicy.visible(true, "wpp", true, true))
        assertFalse(PhoneSwitcherPolicy.visible(false, "wpp", false, false))
        assertFalse(PhoneSwitcherPolicy.visible(true, "", false, false))
    }

    @Test fun menuCallerDoesNotReadRetiredFloatingVisibilityPreference() {
        val relative = "src/main/java/com/openautolink/app/ui/projection/ProjectionScreen.kt"
        val source = listOf(File(relative), File("app/$relative")).first { it.exists() }.readText()
        assertTrue(source.contains("PhoneSwitcherPolicy.visible(uiState.androidAutoEnabled, directTransport, wirelessCarPlayConfigured, viewModel.usbOwnsProjection())"))
        assertFalse(source.contains("uiState.overlayPhoneSwitchButton"))
    }
}
