package com.openautolink.app.ui.projection

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SaveReconnectWiringContractTest {
    private fun source(path: String): String {
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, "app/src/main/java/com/openautolink/app/$path").readText()
    }

    @Test fun carPlayViewportOfferCannotBorrowThePreviousDisplayModeReceipt() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val runtime = vm.substringAfter("private fun createCarPlayRuntime(").substringBefore("fun reconnectCarPlay()")
        assertTrue(runtime.contains("val savedDisplayMode = preferences.displayMode.first()"))
        assertTrue(runtime.contains("carPlayViewport.first { it?.displayMode == savedDisplayMode }"))
        val layer = source("carplay/CarPlayProjectionLayer.kt")
        assertTrue(layer.contains("rememberUpdatedState(controls.displayMode)"))
        val callback = layer.substringAfter("override fun surfaceChanged(").substringBefore("override fun surfaceDestroyed(")
        assertTrue(layer.contains("parentReceipt = coordinates.size to currentDisplayMode.value"))
        assertTrue(callback.contains("publishParent(this@apply)"))
        assertTrue(callback.indexOf("publishParent(") < callback.indexOf("onCarPlaySurfaceAvailable("))
    }

    @Test fun carPlayUsesTheSharedChromeExclusionBeforeItsEarlyReturn() {
        val screen = source("ui/projection/ProjectionScreen.kt")
        val branch = screen.substringAfter("if (carPlayState.selected) {").substringBefore("return\n    }")
        val viewport = source("ui/projection/ProjectionViewport.kt")
        assertTrue("CarPlay must constrain its actual Surface parent, not merely overlay bar padding",
            branch.contains("ProjectionViewport(uiState.displayMode)"))
        assertTrue(viewport.contains("Box(modifier.fillMaxSize().background(Color.Black).padding(padding)"))
        assertTrue(viewport.contains("maxOf(bars.bottom, cutout.bottom)"))
        assertTrue(viewport.contains("if (mode == \"system_ui_visible\")"))
        assertTrue(viewport.contains("else ProjectionChrome()"))
    }

    @Test fun launchUsesOneShotSavedPreferencePolicyNotUnconditionalAndroidAuto() {
        val screen = source("ui/projection/ProjectionScreen.kt")
        assertTrue(screen.contains("viewModel.startProjectionOnce()"))
        assertFalse(screen.substringAfter("DisposableEffect(Unit)").substringBefore("if (carPlayState.selected)").contains("viewModel.connect()"))
        assertFalse("Normal launch must not retain the large top-left manual start button",
            screen.contains("testTag(\"connectCarPlay\")"))
        assertTrue("Unavailable setup must retain an explicit recovery action", screen.contains("testTag(\"carPlayRetry\")"))
    }

    @Test fun committedSaveReadsAuthoritativePreferencesBeforeDispatch() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val dispatch = vm.substringAfter("fun reconnectAfterSettingsSave(").substringBefore("fun stopCarPlay()")
        assertTrue(dispatch.indexOf("val saved = preferences.effectiveCarPlaySettings.first()") < dispatch.indexOf("usbSwitchPolicy.wirelessCarPlay("))
        assertTrue(dispatch.contains("usbSwitchPolicy.wirelessCarPlay(saved.enabled, saved.connectionMode)"))
        assertFalse(dispatch.contains("carPlayEnabled.value"))
        assertTrue(dispatch.contains("carPlayCoordinator.connectForExplicitReconnect(true, ::createCarPlayRuntime)"))
        val retirement = dispatch.indexOf("retireUsbProjection(preserveClusterHostForReconnect = retainedClusterHost)")
        val connect = dispatch.indexOf("carPlayCoordinator.connectForExplicitReconnect(")
        assertTrue("USB retirement must precede context-aware CarPlay dispatch", retirement >= 0 && connect > retirement)
        assertTrue(dispatch.contains("val aaTransport = preferences.effectiveDirectTransport.first()"))
        assertTrue(dispatch.contains("aaTransport != AppPreferences.DIRECT_TRANSPORT_USB"))
        assertFalse("Global Save keeps the passive USB watcher alive", dispatch.contains("stopUnifiedUsb()"))
    }

    @Test fun ordinaryBothSaveKeepsLiveAaOnItsReconnectPath() {
        val dispatch = source("ui/projection/ProjectionViewModel.kt")
            .substringAfter("fun reconnectAfterSettingsSave(").substringBefore("private fun cancelCarPlayWakeRestart(")
        val live = dispatch.substringAfter("if (keepLiveAa) {").substringBefore("} else if (bothWireless)")
        assertTrue("Only a saved mode that still permits AA can keep its live owner", dispatch.contains("val keepLiveAa = aaEnabled && aaActive"))
        assertTrue("Reconnect must reach AA with its existing owner intact", live.contains("reconnectAndroidAuto()"))
        assertFalse(live.contains("retireUsbProjection("))
        assertFalse(live.contains("connectSavedWirelessCarPlay("))
        assertFalse(live.contains("connectForExplicitReconnect("))
        assertTrue("Full retirement must exclude both retained AA and the guarded Both path",
            dispatch.contains("if (!keepLiveAa && !bothWireless) {"))
        val both = dispatch.substringAfter("} else if (bothWireless) {").substringBefore("} else if (wirelessCarPlay)")
        assertTrue(both.indexOf("rearmAndroidAuto()") in 0 until both.indexOf("queueWirelessCarPlay(saved)"))
        val rearm = dispatch.substringAfter("fun rearmAndroidAuto() {").substringBefore("if (!wirelessCarPlay")
        assertTrue(rearm.contains("permitsWireless(WirelessDriveChoice.Phone.ANDROID_AUTO)) reconnectAndroidAuto()"))
        val liveCheck = dispatch.substringAfter("val aaActive =").substringBefore("val actualUsb =")
        assertTrue(liveCheck.contains("sessionManager.admittedWppPeer() != null"))
        assertFalse("A listener alone must never establish a live AA owner", liveCheck.contains("hasCurrentWppOwner()"))
        assertTrue(both.contains("connectSavedWirelessCarPlay(saved)"))
        assertFalse(both.contains("connectForExplicitReconnect("))
    }

    @Test fun globalSaveDoesNotReuseSelectedOnlyOverlayReconnect() {
        val nav = source("ui/navigation/AppNavHost.kt")
        val save = nav.substringAfter("internal fun rememberProductionSettingsSaveAction(")
            .substringBefore("/** Exact callback used by the rendered projection Reconnect menu")
        assertEquals("Both real Settings destinations must share the tested production callback", 2,
            Regex("onSaveAndConnect = rememberProductionSettingsSaveAction").findAll(nav).count())
        assertTrue("Successful committed save must dispatch from saved preferences, including enabled but unselected CarPlay",
            save.contains("projectionViewModel.reconnectAfterSettingsSave(settingsViewModel::saveAndReconnect)"))
        // The per-click receipt may report UI protocol; it must not select reconnect policy.
        val dispatch = save.lineSequence().filterNot { it.trimStart().startsWith("receipt.event(") }.joinToString("\n")
        assertTrue("Actual dispatch must exist within shared Save", save.contains("projectionViewModel.reconnectAfterSettingsSave"))
        assertFalse("Save cannot dispatch from the captured UI selection", dispatch.contains("if (projectionViewModel.carPlayState"))
        assertFalse(dispatch.contains("when (projectionViewModel.carPlayState"))
        assertFalse(dispatch.contains("if (carPlayState"))
        assertFalse(dispatch.contains("when (carPlayState"))
        assertFalse("Save must not reuse the stale selected-only reconnect closure", save.contains("\n                                    reconnectProjection,"))
    }
}
