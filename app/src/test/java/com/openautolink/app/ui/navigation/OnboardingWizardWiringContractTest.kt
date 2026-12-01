package com.openautolink.app.ui.navigation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingWizardWiringContractTest {
    private fun source(path: String): String {
        val candidates = listOf(java.nio.file.Paths.get("src/main/java", path), java.nio.file.Paths.get("app/src/main/java", path))
        val file = candidates.filter { java.nio.file.Files.isRegularFile(it) }.single()
        return java.nio.file.Files.readAllBytes(file).toString(Charsets.UTF_8)
    }

    @Test fun appNavHostWiresOneProductionWizardOwnerBeforeProjection() {
        val navHost = source("com/openautolink/app/ui/navigation/AppNavHost.kt")
        assertTrue(navHost.contains("OnboardingWizard("))
    }

    @Test fun productionEntryKeepsUnprovenInstallAdmissionClosedAndForwardsTheSeam() {
        val activity = source("com/openautolink/app/MainActivity.kt")
        val navHost = source("com/openautolink/app/ui/navigation/AppNavHost.kt")
        assertTrue(activity.contains("explicitFreshInstallAdmission = false"))
        assertTrue(navHost.contains("explicitFreshInstallAdmission = explicitFreshInstallAdmission"))
    }

    @Test fun wizardPasswordIsMasked() {
        val wizard = source("com/openautolink/app/ui/navigation/OnboardingWizard.kt")
        assertTrue(wizard.contains("visualTransformation = PasswordVisualTransformation()"))
    }

    @Test fun wirelessCarPlayOnboardingHasNoPhonePicker() {
        val wizard = source("com/openautolink/app/ui/navigation/OnboardingWizard.kt")
        assertTrue(wizard.contains("Pair all permitted iPhones"))
        assertFalse(wizard.contains("oobeCpPhone_"))
        assertFalse(wizard.contains("copy(phoneAddress = phone.address)"))
    }

    @Test fun fullscreenGmBarSwipeGuidanceIsPresentInWizardAndOrdinaryDisplaySettings() {
        val wizard = source("com/openautolink/app/ui/navigation/OnboardingWizard.kt")
        val settings = source("com/openautolink/app/ui/settings/SettingsScreen.kt")
        val exact = "In Fullscreen, swipe down from the top of the screen to show the GM bar again."
        assertTrue(wizard.contains(exact))
        assertTrue(wizard.contains("oobeFullscreen"))
        assertTrue(settings.contains(exact))
        val navHost = source("com/openautolink/app/ui/navigation/AppNavHost.kt")
        assertTrue(navHost.contains("explicitFreshInstallAdmission: Boolean = false"))
        assertFalse(navHost.contains("info.firstInstallTime == info.lastUpdateTime"))
    }
}
