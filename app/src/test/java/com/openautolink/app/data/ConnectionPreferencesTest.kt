package com.openautolink.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConnectionPreferencesTest {
    @Test fun displayModeReadDistinguishesImplicitDefaultFromExplicitChoice() = runTest {
        withPreferences { preferences ->
            assertEquals("system_ui_visible", preferences.displayMode.first())
            assertEquals(AppPreferences.DisplayModePreference("system_ui_visible", false),
                preferences.displayModePreference.first())

            for (saved in listOf("fullscreen_immersive", "system_ui_visible", "status_bar_hidden", "nav_bar_hidden")) {
                preferences.setDisplayMode(saved)
                assertEquals(saved, preferences.displayMode.first())
                assertEquals(AppPreferences.DisplayModePreference(saved, true), preferences.displayModePreference.first())
            }
        }
    }

    @Test fun savedPhoneModeControlsBothReceiversWithoutDiscardingSetup() = runTest {
        withPreferences { preferences ->
            val iphone = "02:11:22:33:44:55"
            preferences.setCarPlaySettings(CarPlaySettings(enabled = false, phoneAddress = iphone, connectionMode = "usb"))
            assertTrue(preferences.projectionConnectionPolicy.state.first { it.loaded }.androidAutoAllowed)
            assertFalse(preferences.effectiveCarPlaySettings.first().enabled)

            withContext(Dispatchers.IO) { preferences.savePhoneProjectionMode(PhoneProjectionMode.CARPLAY, { it }) {} }
            assertFalse(preferences.projectionConnectionPolicy.androidAutoAllowed)
            assertTrue(preferences.effectiveCarPlaySettings.first().enabled)
            assertEquals(iphone, preferences.effectiveCarPlaySettings.first().phoneAddress)
            assertEquals("usb", preferences.effectiveCarPlaySettings.first().connectionMode)

            withContext(Dispatchers.IO) { preferences.savePhoneProjectionMode(PhoneProjectionMode.BOTH, { it }) {} }
            assertTrue(preferences.projectionConnectionPolicy.androidAutoAllowed)
            assertTrue(preferences.effectiveCarPlaySettings.first().enabled)

            withContext(Dispatchers.IO) { preferences.savePhoneProjectionMode(PhoneProjectionMode.ANDROID_AUTO, { it }) {} }
            assertTrue(preferences.projectionConnectionPolicy.androidAutoAllowed)
            assertFalse(preferences.effectiveCarPlaySettings.first().enabled)
            assertEquals(iphone, preferences.effectiveCarPlaySettings.first().phoneAddress)
        }
    }

    @Test fun rejectedModeSaveLeavesPreviousReceiverAdmissionAndIphoneSetupIntact() = runTest {
        withPreferences { preferences ->
            preferences.setCarPlaySettings(CarPlaySettings(enabled = false, connectionMode = "usb"))
            val rejected = runCatching {
                preferences.savePhoneProjectionMode(PhoneProjectionMode.CARPLAY, { it }) { error("not ready") }
            }
            assertTrue(rejected.isFailure)
            assertTrue(preferences.projectionConnectionPolicy.state.first { it.loaded }.androidAutoAllowed)
            assertFalse(preferences.effectiveCarPlaySettings.first().enabled)
        }
    }

    @Test fun sharedTransportMakesBothWirelessOrBothUsbWithoutErasingNetworkSetup() = runTest {
        withPreferences { preferences ->
            preferences.setDirectTransport("usb")
            preferences.setCarPlaySettings(CarPlaySettings(enabled = false, connectionMode = "usb", ssid = "kept"))
            assertEquals("usb", preferences.effectiveDirectTransport.first())
            assertEquals("usb", preferences.effectiveCarPlaySettings.first().connectionMode)
            withContext(Dispatchers.IO) { preferences.saveConnectionTransport(wired = false) }
            assertEquals("wpp", preferences.effectiveDirectTransport.first())
            val wireless = preferences.effectiveCarPlaySettings.first()
            assertEquals("wireless", wireless.connectionMode)
            assertFalse(wireless.enabled)
            assertEquals("kept", wireless.ssid)
            withContext(Dispatchers.IO) { preferences.saveConnectionTransport(wired = true) }
            assertEquals("usb", preferences.effectiveDirectTransport.first())
            assertEquals("usb", preferences.effectiveCarPlaySettings.first().connectionMode)
            assertEquals(wireless, preferences.carPlaySettings.first())
            assertEquals("wpp", preferences.directTransport.first())
        }
    }

    @Test fun startupChoiceIsDurableButOnlyAppliesToBothWirelessPaths() = runTest {
        withPreferences { preferences ->
            withContext(Dispatchers.IO) {
                preferences.setDirectTransport(AppPreferences.DIRECT_TRANSPORT_WPP)
                preferences.setCarPlaySettings(CarPlaySettings(enabled = true, connectionMode = "wireless",
                    phoneAddress = "02:11:22:33:44:55"))
                assertFalse(preferences.projectionConnectionPolicy.state.first { it.loaded }.askAtStartup)
                preferences.saveProjectionAdmission(askAtStartup = true)
                val both = preferences.projectionConnectionPolicy.state.value
                assertTrue(both.askAtStartup)
                assertTrue(both.askForWirelessProtocol)
                preferences.saveProjectionAdmission(wired = true)
                assertTrue(preferences.projectionConnectionPolicy.state.value.askAtStartup)
                assertFalse(preferences.projectionConnectionPolicy.state.value.askForWirelessProtocol)
                preferences.saveProjectionAdmission(wired = false, androidAuto = false)
                assertTrue(preferences.projectionConnectionPolicy.state.value.askAtStartup)
                assertFalse(preferences.projectionConnectionPolicy.state.value.askForWirelessProtocol)
            }
        }
    }

    @Test fun commonWifiWriteUpdatesOnlyProvidedValuesInOneSnapshot() = runTest {
        withPreferences { preferences ->
            preferences.setHotspotSsid("old-network")
            preferences.setHotspotPassword("old-passphrase")

            preferences.setCommonWifi(ssid = "new-network", password = null)
            assertEquals("new-network", preferences.hotspotSsid.first())
            assertEquals("old-passphrase", preferences.hotspotPassword.first())

            preferences.setCommonWifi(ssid = null, password = "new-passphrase")
            assertEquals("new-network", preferences.hotspotSsid.first())
            assertEquals("new-passphrase", preferences.hotspotPassword.first())
        }
    }

    @Test fun displayModeExplicitFlagIsNotWrittenByRead() = runTest {
        withPreferences { preferences ->
            assertFalse(preferences.displayModePreference.first().explicitlySaved)
            assertTrue(preferences.displayMode.first().isNotBlank())
            assertFalse(preferences.displayModePreference.first().explicitlySaved)
        }
    }

    private suspend fun withPreferences(block: suspend (AppPreferences) -> Unit) {
        val directory = File("build/tmp/connection-preferences-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { File(directory, "settings.preferences_pb") })
        val constructor = AppPreferences::class.java.getDeclaredConstructor(DataStore::class.java).apply { isAccessible = true }
        try { block(constructor.newInstance(store)) }
        finally { job.cancelAndJoin(); directory.deleteRecursively() }
    }
}
