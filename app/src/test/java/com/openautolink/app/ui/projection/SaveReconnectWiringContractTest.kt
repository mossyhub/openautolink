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

    @Test fun menuReconnectRecoversTheActiveProjectionWithoutOpeningGmPhoneSelection() {
        val nav = source("ui/navigation/AppNavHost.kt")
        val reconnect = nav.substringAfter("internal fun rememberProductionProjectionReconnectAction(")
            .substringBefore("/** Production route:")
        assertTrue(reconnect.contains("projectionViewModel.reconnectCurrentProjection(settingsViewModel::saveAndReconnect)"))
        assertFalse(reconnect.contains("VehiclePhoneSettingsLauncher"))
        val screen = source("ui/projection/ProjectionScreen.kt")
        val layer = screen.substringAfter("CarPlayProjectionLayer(").substringBefore("onSwitchPhone =")
        assertTrue(layer.contains("onReconnect = reconnectCarPlayFromMenu"))
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val dispatch = vm.substringAfter("fun reconnectCurrentProjection(").substringBefore("fun reconnectCarPlay()")
        val live = dispatch.indexOf("hasAdmittedAndroidAuto()")
        val failure = dispatch.indexOf("_carPlayState.value.failure != null")
        assertTrue("Actual AA must win over retained CarPlay failure", live >= 0 && failure > live)
        assertTrue(dispatch.contains("reconnectOwnedUsbCarPlay("))
        assertTrue(dispatch.contains("requestWirelessCarPlayReconnect("))
        assertFalse(dispatch.contains("reconnectGmSelectedPhone("))
    }

    @Test fun parkedAndroidAutoSwitchRearmsCarPlayAfterReturningWithoutAnOemReceipt() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val switch = vm.substringAfter("fun switchViaVehiclePhones(").substringBefore("private fun gmPhoneHandoffBlocked()")
        assertTrue("Only a successful settings launch can arm the foreground retry",
            switch.contains("if (openPhoneSettings()) {") && switch.contains("launchForeground = foreground"))
        assertTrue("Android Auto stays available while waiting for the external chooser",
            switch.contains("restoreNormalProjection(prepareWirelessCarPlay = launchForeground == null && reverseHold == null)"))
        val fallback = switch.substringAfter("private suspend fun resumeParkedCarPlaySwitch(", "")
        assertTrue("A resumed Activity after the chooser, not the initial launch, permits retry",
            fallback.contains("foreground != launchForeground"))
        assertTrue("Without a usable OEM receipt, reuse the normal idle-owner candidate queue",
            fallback.contains("queueWirelessCarPlay(saved, quietStartupFailure = true, stillRequested = stillRequested)"))
        assertTrue("An exact or overlapping live OEM report must not be treated as no report",
            fallback.contains("selectionForProjection()?.hasConnectedPeers"))
        assertTrue("Old owners must not be interrupted", fallback.contains("!AaWirelessBtControl.handshakeInFlight"))
        assertFalse(fallback.contains("connectForExplicitReconnect"))
    }

    @Test fun reverseParkedSwitchKeepsAndroidAutoListeningAndKeepsItsRecoveryActionReachable() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val switch = vm.substringAfter("fun switchViaVehiclePhones(").substringBefore("private fun gmPhoneHandoffBlocked()")
        assertTrue("Only after a successful chooser launch, protect the Android Auto listening opportunity",
            switch.indexOf("if (openPhoneSettings()) {") in 0 until switch.indexOf("holdCarPlayForAndroidAuto"))
        assertTrue(switch.contains("restoreNormalProjection(prepareWirelessCarPlay = launchForeground == null && reverseHold == null)"))
        assertTrue(vm.contains("driveChoice.blocksCarPlayReclaim(epoch, SystemClock.elapsedRealtime())"))
        val recovery = source("ui/projection/ProjectionScreen.kt").substringAfter("if (carPlayState.selected) {")
            .substringBefore("// Effective system inset")
        assertTrue("The CarPlay-only early return must still offer Android Auto recovery",
            recovery.contains("onAndroidAuto = (viewModel::selectWirelessAndroidAuto)"))
    }

    @Test fun ignitionDoesNotConsumeItsRetryUntilQueuedPreparationIsAdopted() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val wake = vm.substringAfter("private suspend fun restartCarPlayAfterIgnition(")
            .substringBefore("private fun cancelCarPlayWakeRestart(")
        val mutex = wake.indexOf("val accepted = usbDispatchMutex.withLock")
        val settled = wake.indexOf("adopted = preparation?.await() ?: true")
        val accepted = wake.indexOf("if (adopted) return@withTimeoutOrNull true")
        assertTrue("Await the real adoption result outside the USB/power handoff mutex",
            mutex >= 0 && settled > mutex && accepted > settled)
        assertTrue(wake.contains("onPreparationComplete = { preparation.complete(it) }"))
        assertFalse(wake.contains("adopted && enabledAa -> \"candidate-queued\""))
        val queue = vm.substringAfter("private fun queueWirelessCarPlay(").substringBefore("private val _carPlayStartupGuidance")
        assertTrue(queue.contains("onPreparationComplete(admitted)"))
        assertTrue(queue.indexOf("preparedCarPlayJob.compareAndSet(job, null)") < queue.indexOf("onPreparationComplete(admitted)"))
    }

    @Test fun audioUsesTheSharedSettingsSaveActionAndShowsItsErrors() {
        val settings = source("ui/settings/SettingsScreen.kt")
        assertFalse("Audio must not hide the shared Save changes button",
            settings.contains("showSave = selectedTab != SettingsTab.AUDIO"))
        assertFalse(settings.contains("selectedTab != SettingsTab.AUDIO && applyError.isNotEmpty()"))
        val vm = source("ui/settings/SettingsViewModel.kt")
        val save = vm.substringAfter("suspend fun commitSettings(").substringBefore("val carPlaySaved")
        assertTrue("Save waits for already queued audio persistence before reconnect", save.contains("audioMutation.withLock"))
    }

    @Test fun everyWirelessCandidateCarriesItsOwnAdmissionRatherThanTheFirstLinkIdentity() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val queue = vm.substringAfter("private fun queueWirelessCarPlay(").substringBefore("private val _carPlayStartupGuidance")
        assertTrue(queue.contains("requiredPeer?.let(::listOf) ?: automaticCarPlayPhoneCandidates(saved)"))
        assertTrue(queue.contains("peerAllowed = ::peerAllowed, isCurrent = ::live"))
        assertTrue(queue.contains("stillRequested = ::live"))
        val factory = vm.substringAfter("private fun createProjectionCarPlayRuntime(").substringBefore("fun reconnectCurrentProjection(")
        val peerCheck = factory.substringAfter("wirelessPeerStartAdmission = { address ->", "").substringBefore("})")
        assertTrue(peerCheck.contains("allowsSwitchPeer(WirelessDriveChoice.Phone.CARPLAY, address)"))
        assertTrue(peerCheck.contains("additionalPeerAdmission(address) && carPlayPeerBonded(address)"))
        val gm = vm.substringAfter("private suspend fun applyGmPhoneHandoff(").substringBefore("private suspend fun applyGmReturnToAndroidAuto()")
        val exactReceiptQueue = gm.substringAfter("queueWirelessCarPlay(saved, requiredPeer = peer.address) {", "")
            .substringBefore("}) gmLastCarPlayRevision")
        assertTrue(exactReceiptQueue.contains("current() && routeEnabled() && source.stillBonded(peer.address)"))
        assertTrue(gm.contains("if (cp.selected) return"))
        assertFalse(vm.contains("onPhoneReady ="))
        assertFalse(vm.contains("carPlayBluetoothAddress"))
        assertFalse(vm.contains("rememberCarPlayPhoneSuccess("))
    }

    @Test fun ownedUsbReconnectReoffersOnlyItsExactAttachmentWithoutRestoringNormalProjection() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val retry = vm.substringAfter("private fun reconnectOwnedUsbCarPlay(")
            .substringBefore("internal fun captureWirelessCarPlayMenuReconnect(")
        val retire = retry.indexOf("carPlayCoordinator.returnFromOwnerReceipt(carPlay, ::mayRetire)")
        val attachment = retry.indexOf("manager.pendingDevice(generation)?.let(::sameAttachment)")
        val admit = retry.indexOf("acceptUsbHotPlugLocked(generation, automatic = false)")
        assertTrue(retire >= 0 && attachment > retire && admit > attachment)
        assertTrue(retry.contains("usbOverrideGeneration == wired.generation"))
        assertTrue(retry.contains("aaOwnerIsCurrent(aa) && attached()"))
        assertTrue(retry.contains("if (pickerReceipt == null) exactUsbSerial(wired.device) ?: return@withLock"))
        assertFalse(retry.contains("restoreNormalProjection("))
        assertFalse(retry.contains("retryCandidates("))
        assertFalse(retry.contains("effectiveDirectTransport"))
    }

    @Test fun ignitionLaunchUsesAnOffEdgeReceiptAndChecksItAtTheActualStart() {
        val vm = source("ui/projection/ProjectionViewModel.kt")
        val collect = vm.substringAfter("private suspend fun collectCarPlayIgnition()")
            .substringBefore("private suspend fun restartCarPlayAfterIgnition(")
        assertTrue(collect.contains("val drive = offDrive"))
        assertTrue(collect.contains("ignition.gmProjectionEpoch().permits(drive)"))
        assertTrue(collect.contains("launch = { restoreMainActivityAfterIgnition(::driveStillRunning) }"))
        val launch = vm.substringAfter("private fun restoreMainActivityAfterIgnition(")
            .substringBefore("private suspend fun collectCarPlayIgnition()")
        assertTrue(launch.contains("if (!driveStillRunning()) return\n        runCatching { app.startActivity(launch) }"))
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
