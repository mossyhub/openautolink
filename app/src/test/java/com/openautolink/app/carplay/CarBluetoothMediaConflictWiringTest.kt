package com.openautolink.app.carplay

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class CarBluetoothMediaConflictWiringTest {
    private fun source(name: String) = File("src/main/java/com/openautolink/app/carplay/$name").readText()

    @Test fun bothRuntimesHoldTheCensusAndRouteVehicleSourceSwitchesToLocalRelease() {
        for (name in listOf("OalCarPlayRuntime.kt", "OalUsbCarPlayRuntime.kt")) {
            val factory = source(name).substringAfter("runtimeMetadataFactory").substringBefore("CarPlayBluetoothDiagnosticLink(")
            assertTrue("$name must hold the census for the exact runtime's retirement list",
                factory.contains("own { CarBluetoothMediaConflict.acquire(context, receipt) }"))
            assertTrue("$name must give the metadata host a source-switch release",
                factory.contains("sourceSwitchRelease = {"))
            assertTrue("$name must release only on fresh car Bluetooth media evidence",
                factory.contains("mediaConnected() && receiver?.releaseMediaOutput(session) == true") ||
                    factory.contains("mediaConnected() == true && receiver?.releaseMediaOutput(session) == true"))
        }
    }

    @Test fun bothRuntimesReleaseTheHoldWithTheSessionAndExposeTheActiveRelease() {
        for (name in listOf("OalCarPlayRuntime.kt", "OalUsbCarPlayRuntime.kt")) {
            val factory = source(name).substringAfter("runtimeMetadataFactory").substringBefore("drivingRestrictions")
            assertTrue("$name must release the census hold with the AirPlay session's metadata link",
                factory.contains("receipt, sessionHold = carBluetoothMedia)"))
            assertTrue("$name must let play/pause toggles see a release that is still in effect",
                factory.contains("sourceSwitchReleaseActive = { receiver?.mediaReleaseActive(session) == true }"))
        }
    }

    @Test fun bluetoothMediaFallbackNeverReportsItsExpectedBluetoothAudioAsAConflict() {
        val factory = source("OalCarPlayRuntime.kt").substringAfter("runtimeMetadataFactory")
            .substringBefore("CarPlayBluetoothDiagnosticLink(")
        assertTrue(factory.contains("val carBluetoothMedia = if (useCarBluetoothAudio) null"))
    }

    @Test fun projectionShowsTheNoticeOnlyForLiveCarPlayVideoAndOpensSettingsWithoutEndingProjection() {
        val screen = File("src/main/java/com/openautolink/app/ui/projection/ProjectionScreen.kt").readText()
        val notice = File("src/main/java/com/openautolink/app/ui/projection/CarBluetoothMediaNotice.kt").readText()
        assertTrue(screen.contains("CarBluetoothMediaConflict.state.collectAsStateWithLifecycle()"))
        assertTrue(screen.contains("carBluetoothMedia.mediaConnected && carPlayState.evidence.videoRendered"))
        assertTrue("parked-only settings launch", notice.contains("VehiclePhoneSettingsLauncher.launch("))
        // Honor Always in Park exactly like AndroidBluetoothSettingsButton and the Switch-phone action,
        // so every parked-only action agrees instead of this one demanding real Park on its own.
        assertTrue("notice honors Always in Park", notice.contains("alwaysInPark || MicrophoneDiagnosticPark.isFreshPark()"))
        assertTrue("screen passes the live Always-in-Park state into the notice",
            screen.contains("CarBluetoothMediaNotice(alwaysInPark = uiState.alwaysInPark"))
        assertTrue("Hide lives in the ViewModel, so it survives the notice leaving the screen",
            screen.contains("expanded = carBluetoothMediaNoticeExpanded") &&
                screen.contains("onExpandedChange = viewModel::expandCarBluetoothMediaNotice"))
        assertTrue("no composable-local expanded state", !notice.contains("rememberSaveable"))
        assertTrue("never the Switch phone disconnect path", !notice.contains("switchViaVehiclePhones") &&
            !notice.contains("onSwitchPhone"))
    }
}
