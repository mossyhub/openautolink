package com.openautolink.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayPhoneSelectionPolicyTest {
    private val first = "02:11:22:33:44:55"
    private val second = "02:11:22:33:44:66"
    private val stale = "02:11:22:33:44:77"

    @Test fun noSavedAddressUsesPositiveIap2BondsNotNamesOrBondOrder() {
        val bonds = listOf(
            CarPlayPairedPhone(second, "iPhone", offersIap2 = true),
            CarPlayPairedPhone("not-a-mac", "iPhone", offersIap2 = true),
            CarPlayPairedPhone("FF:FF:FF:FF:FF:FF", "iPhone", offersIap2 = true),
            CarPlayPairedPhone(first, "Other iPhone", offersIap2 = true),
            CarPlayPairedPhone(stale, "iPhone", offersIap2 = false),
        )
        assertEquals(listOf(first, second, stale), CarPlayPhoneSelectionPolicy.ordered("", bonds))
    }

    @Test fun staleLegacyHintIsNeverDialedAndIncompleteSdpDoesNotExcludeFirstUse() {
        val bonds = listOf(
            CarPlayPairedPhone(first, "Missing iAP2 in cache", offersIap2 = false),
            CarPlayPairedPhone(second, "No UUID cache", offersIap2 = null),
        )
        assertEquals(listOf(second, first), CarPlayPhoneSelectionPolicy.ordered(stale, bonds))
        assertEquals(listOf(first), CarPlayPhoneSelectionPolicy.ordered("", listOf(bonds.first())))
    }

    @Test fun priorSavedTargetStillMigratesAsFallbackButDoesNotPinTheList() {
        val bonds = listOf(
            CarPlayPairedPhone(first, "First", offersIap2 = false),
            CarPlayPairedPhone(second, "Second", offersIap2 = true),
        )
        assertEquals(listOf(first, second),
            CarPlayPhoneSelectionPolicy.ordered(first, bonds))
    }

    @Test fun absentPreviousPhoneFallsThroughToSecondWithoutParallelProbes() = runBlocking {
        val attempts = mutableListOf<String>()
        val accepted = CarPlayPhoneSelectionPolicy.firstUsable(
            listOf(first, second),
            { true },
        ) { address ->
            attempts += address
            if (address == second) "authenticated-$address" else null
        }
        assertEquals("authenticated-$second", accepted)
        assertEquals(listOf(first, second), attempts)
    }

    @Test fun firstCompletedHandshakeStopsTheFallbackSequence() = runBlocking {
        val attempts = mutableListOf<String>()
        val accepted = CarPlayPhoneSelectionPolicy.firstUsable(
            listOf(first, second),
            { true },
        ) { address ->
            attempts += address
            "authenticated-$address"
        }
        assertEquals("authenticated-$first", accepted)
        assertEquals(listOf(first), attempts)
    }

    @Test fun ownerSupersessionCancelsBeforeTryingAnotherPhone() = runBlocking {
        var generation = 7
        val attempts = mutableListOf<String>()
        val accepted = CarPlayPhoneSelectionPolicy.firstUsable(
            listOf(first, second),
            { generation == 7 },
        ) { address ->
            attempts += address
            generation++
            null
        }
        assertNull(accepted)
        assertEquals(listOf(first), attempts)
    }

    @Test fun airPlayReadinessIsNotAnExactBluetoothOwnershipReceipt() {
        fun source(path: String): String {
            val root = generateSequence(java.io.File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
                .first { java.io.File(it, "app/src/main").isDirectory }
            return java.io.File(root, path).readText()
        }
        val runtime = source("app/src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt")
        val viewModel = source("app/src/main/java/com/openautolink/app/ui/projection/ProjectionViewModel.kt")
        assertTrue(runtime.contains("CarPlayPhoneSelectionPolicy.firstUsable("))
        assertTrue(runtime.contains("if (projection.runtimeReady && !wasReady)"))
        assertFalse(runtime.contains("onPhoneReady"))
        assertFalse(runtime.contains("Explicit selected bonded phone required"))
        assertTrue(viewModel.contains("automaticCarPlayPhoneCandidates("))
        assertFalse(viewModel.contains("rememberCarPlayPhoneSuccess"))
    }

    @Test fun noOemReceiptReconnectUsesAutomaticCandidatesInsteadOfLegacySavedPin() {
        val root = generateSequence(java.io.File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { java.io.File(it, "app/src/main").isDirectory }
        val viewModel = java.io.File(root,
            "app/src/main/java/com/openautolink/app/ui/projection/ProjectionViewModel.kt").readText()
        assertTrue(viewModel.contains("beginExplicitWirelessIphoneConnection()"))
        assertFalse(viewModel.contains("beginSavedIphoneConnection()"))
        assertFalse(viewModel.contains("saved.phoneAddress != request.address"))
    }

    @Test fun bothPresentWithNoHintRetainsAllEligibleChoicesAndIsNotASelectionReceipt() {
        val candidates = CarPlayPhoneSelectionPolicy.ordered("", listOf(
            CarPlayPairedPhone(second, "iPhone", true),
            CarPlayPairedPhone(first, "iPhone", true),
        ))
        assertEquals(listOf(first, second), candidates)
        assertTrue(candidates.size == 2)
    }
}
