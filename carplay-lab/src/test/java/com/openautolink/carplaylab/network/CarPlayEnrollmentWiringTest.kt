package com.openautolink.carplaylab.network

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.*
import org.junit.Test

/** Integration guards supplement the behavioral identity/admission/crypto tests. */
class CarPlayEnrollmentWiringTest {
    private fun source(relative: String): String = listOf(Path.of(".."), Path.of("."))
        .map { it.resolve(relative) }.first { Files.exists(it) }.toFile().readText()

    @Test fun receiverUsesGeneratedIdentityInsteadOfRequiringCopiedState() {
        val receiver = source("carplay-lab/src/main/java/com/openautolink/carplaylab/media/ProjectionReceiver.kt")
        assertFalse(receiver.contains("pairing-probe/state.bin"))
        assertTrue(receiver.contains("PairingPersistence.openReceiver"))
    }

    @Test fun runtimeUsesTrustedOnlyAdmissionWithoutPreexistingStatePrerequisite() {
        val runtime = source("app/src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt")
        assertFalse(runtime.contains("pairing-probe/state.bin"))
        assertTrue(runtime.contains("trustedOnly = true"))
        assertTrue(runtime.contains("projection.startSharedIpv4(network)")) // Exact admission, proven IPv4 transport.
        val receiver = source("carplay-lab/src/main/java/com/openautolink/carplaylab/media/ProjectionReceiver.kt")
        assertTrue(receiver.contains("admission.allowsPairSetup(owner)"))
        assertTrue(receiver.contains("trustedControllers, trustedOnly"))
        assertTrue(receiver.contains("session.controllerId in trustedControllers"))
        assertTrue(receiver.contains("enrollmentWindowMillis = firstEnrollmentWindowMillis"))
    }

    @Test fun listenerPrecedesRequestScopedEnrollmentAndCredentialReplyGate() {
        val runtime = source("app/src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt")
        assertTrue(runtime.contains("WirelessEnrollmentConsentGate"))
        val listener = runtime.indexOf("projection.startOnCarHotspot(network, hotspotPorts)")
        val request = runtime.indexOf("enrollmentGate.observe(frame)")
        val authorize = runtime.indexOf("projection.authorizeControllerEnrollment(120_000)", request)
        assertTrue("listener starts before phone request is read", listener in 0 until request)
        assertTrue("only a qualifying request authorizes additional setup", request in 0 until authorize)
        assertTrue(runtime.contains("enrollmentGate.mayReplyTo(frame)"))
        assertFalse(runtime.contains("boundary=bonded-mfi-bootstrap; first-client race remains possible"))
        assertFalse(runtime.contains("CarPlay phone authentication accepted"))
        assertTrue(runtime.contains("CarPlay receiver MFi authentication accepted"))
    }

    @Test fun explicitManualPeerHasOneBoundedSetupGrantBeforeActivationWithoutAwakeningWifiReplyGate() {
        val runtime = source("app/src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt")
        val auth = runtime.indexOf("Iap2MfiAuthenticationClient(auth).run")
        val listener = runtime.indexOf("projection.startOnCarHotspot(network, hotspotPorts)")
        val manual = runtime.indexOf("network.manualPeer?.let { peer ->", listener)
        val boundedGrant = runtime.indexOf("projection.authorizeControllerEnrollment(120_000)", manual)
        val activation = runtime.indexOf("activation.start()", manual)
        assertTrue(auth in 0 until listener && listener < manual && manual < boundedGrant && boundedGrant < activation)
        val manualBlock = runtime.substring(manual, activation)
        assertTrue(manualBlock.contains("CarPlaySocketBinding(network.local, peer)"))
        assertFalse(manualBlock.contains("enrollmentGate.observe"))
        assertFalse(manualBlock.contains("bootstrap.send"))
        assertTrue(runtime.contains("enrollmentGate.observe(frame) && network.manualPeer == null"))
    }

    @Test fun cancellationFencesPendingAdmissionBeforeResourceRetirement() {
        val runtime = source("app/src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt")
        assertTrue(runtime.contains("receiver?.revokePendingAdmission()"))
        val receiver = source("carplay-lab/src/main/java/com/openautolink/carplaylab/media/ProjectionReceiver.kt")
        assertTrue(receiver.contains("fun revokePendingAdmission()"))
        assertTrue(receiver.contains("peerAdmission?.retire()"))
        assertTrue(receiver.contains("admission.persistEnrollment(session, id, key, persistence.pairings)"))
        assertTrue(receiver.contains("!admissionRevoked.get() && session in sessions"))
    }

    @Test fun usbBootstrapAuthorizesAdditionalPhonesNotJustEmptyInstall() {
        val runtime = source("app/src/main/java/com/openautolink/app/carplay/OalUsbCarPlayRuntime.kt")
        assertFalse(runtime.contains("if(projection.requiresControllerEnrollment)"))
        assertTrue(runtime.contains("projection.authorizeControllerEnrollment(120000)"))
        assertTrue(runtime.indexOf("projection.authorizeControllerEnrollment") > runtime.indexOf("Iap2MfiAuthenticationClient(auth).run"))
        val receiver = source("carplay-lab/src/main/java/com/openautolink/carplaylab/media/ProjectionReceiver.kt")
        assertFalse(receiver.contains("require(trustedControllers.isEmpty()"))
        assertFalse(receiver.contains("trustedControllers.size == 1"))
    }
}
