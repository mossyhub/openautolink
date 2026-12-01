package com.openautolink.app.carplay

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class CarPlayConnectionFailureTest {
    @Test fun manualTimeoutSuggestsCheckingWifiAndCurrentIpWithoutClaimingIpChanged() {
        val failure=CarPlayConnectionFailure(CarPlayFailureKind.RUNTIME_STARTUP_TIMEOUT,true)
        assertTrue(failure.userGuidance.contains("current iPhone IP"))
        assertTrue(failure.userGuidance.contains("Wi-Fi"))
        assertFalse(failure.userGuidance.contains("IP changed"))
        assertFalse(CarPlayConnectionFailure(CarPlayFailureKind.RUNTIME_STARTUP_TIMEOUT,false).userGuidance.contains("current iPhone IP"))
        assertFalse(CarPlayConnectionFailure(CarPlayFailureKind.RUNTIME_AUTHENTICATION,true).userGuidance.contains("current iPhone IP"))
        assertTrue(CarPlayConnectionFailure(CarPlayFailureKind.LISTENER_BIND,true).userGuidance.contains("listener"))
    }
    @Test fun manualFallbackSharesScopedEnrollmentWithoutWaitingForAutomaticWifiProvisioning() {
        val relative="app/src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt"
        val runtime=listOf(Path.of(".."),Path.of(".")).map {it.resolve(relative)}.first { Files.exists(it) }.toFile().readText()
        val manualActivation = runtime.indexOf("network.manualPeer?.let { peer ->")
        val receiveLoop = runtime.indexOf("val frame = try { bootstrap.recv(1000) }")
        assertTrue("Manual activation is installed before the bootstrap receive loop", manualActivation >= 0 && receiveLoop > manualActivation)
        val manual = runtime.substring(manualActivation, receiveLoop)
        val grant = manual.indexOf("projection.authorizeControllerEnrollment(120_000)")
        val activation = manual.indexOf("activation.start()")
        assertTrue("Exact-peer setup is bounded and authorized before activation", grant in 0 until activation)
        assertTrue(manual.contains("CarPlaySocketBinding(network.local, peer)"))
        assertFalse("Manual setup must not authorize Wi-Fi configuration replies", manual.contains("enrollmentGate.observe("))
        assertTrue(runtime.contains("projection.prepareWirelessListener()"))
        val automatic = runtime.substring(receiveLoop)
        assertTrue(automatic.contains("if (enrollmentGate.observe(frame) && network.manualPeer == null)"))
        assertTrue(automatic.contains("enrollmentGate.mayReplyTo(frame)"))
        assertTrue(runtime.contains("CarPlayConnectionFailure(CarPlayFailureKind.RUNTIME_STARTUP_TIMEOUT"))
        assertTrue(runtime.contains("projection.runtimeFailureStage"))
    }
}
