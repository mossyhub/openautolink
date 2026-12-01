package com.openautolink.app.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingWizardContractTest {
    @Test fun freshWizardUsesVisibleSystemBarsUntilUserChoosesACompatibleMode() {
        val policy = OnboardingPolicy.initial()
        assertEquals(OnboardingStep.PHONE_MODE, policy.step)
        assertEquals("system_ui_visible", policy.displayMode)
        assertTrue(policy.aaEnabled)
        assertFalse(policy.carPlayEnabled)
    }

    @Test fun bothModeKeepsOnlyProtocolsSelectedAndRelevantTransportFields() {
        val policy = OnboardingPolicy.initial().copy(
            phoneMode = OnboardingPhoneMode.BOTH,
            transport = OnboardingTransport.WIRELESS_AND_USB,
            aaWireless = true,
            carPlayWireless = true,
        )
        assertTrue(policy.needsAndroidAutoHotspot)
        assertTrue(policy.needsCarPlayHotspotBluetoothMac)
        assertEquals(setOf("AA hotspot SSID", "AA hotspot password", "AA AP BSSID", "CarPlay paired phone", "Head-unit Bluetooth MAC"), policy.requiredFieldLabels())
    }

    @Test fun usbOnlySuppressesWirelessCredentialsAndFakeStatus() {
        val policy = OnboardingPolicy.initial().copy(
            phoneMode = OnboardingPhoneMode.CARPLAY,
            transport = OnboardingTransport.USB_ONLY,
            aaWireless = true,
            carPlayWireless = true,
        )
        assertFalse(policy.needsAndroidAutoHotspot)
        assertFalse(policy.needsCarPlayHotspotBluetoothMac)
        assertTrue(policy.requiredFieldLabels().isEmpty())
        assertFalse(policy.doneClaimsConnectionVerified)
    }

    @Test fun wizardDefaultsAndExistingAppUseExplicitInstallSeam() {
        assertTrue(OnboardingInstallPolicy.shouldShow(explicitFreshInstallAdmission = true, wizardCompletedKey = false))
        assertFalse(OnboardingInstallPolicy.shouldShow(explicitFreshInstallAdmission = false, wizardCompletedKey = true))
        assertFalse(OnboardingInstallPolicy.shouldShow(explicitFreshInstallAdmission = false, wizardCompletedKey = false))
        assertFalse(OnboardingInstallPolicy.shouldShow(explicitFreshInstallAdmission = true, wizardCompletedKey = true))
    }

    @Test fun driverDisplayAndLogoAreRequiredFinalStepsWithoutAutoPlacement() {
        val policy = OnboardingPolicy.initial()
        assertTrue(OnboardingStep.entries.contains(OnboardingStep.DRIVER_DISPLAY))
        assertTrue(OnboardingStep.entries.contains(OnboardingStep.SCREEN_MODE))
        assertTrue(OnboardingStep.entries.contains(OnboardingStep.LOGO_PLACEMENT))
        assertFalse(policy.logoMoved)
    }
}
