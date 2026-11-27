package com.openautolink.app.carplay

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CarPlayConnectionLoggingWiringTest {
    @Test fun setupFailuresAndEndpointRepliesReachSanitizedRuntimeSink() {
        val source = File("src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt").readText()
        assertTrue("last setup stage must survive failure", source.contains("CarPlay connection stage=$"))
        assertTrue(source.contains("reason=${'$'}reason"))
        assertTrue(source.contains("CarPlay endpoint reply id=${'$'}{frame.messageId} result=sent"))
        assertTrue(source.contains("connectionStage(\"permissions\")"))
        assertTrue(source.contains("connectionStage(\"receiver-identity\")"))
        assertTrue(source.contains("connectionStage(\"listener\")"))
    }

    @Test fun wirelessOfferAndActivationUseTheSameLocalAddressAsTheListener() {
        val source = File("src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt").readText()
        val offer = source.substringAfter("val offer = EndpointOffer(", "").substringBefore("projection.setRuntimeReply")
        assertTrue("Offer must advertise the bound address, not every interface address", offer.contains("\n            network.advertisedAddresses,"))
        assertFalse(offer.contains("sharedWifiOverride"))
        val activation = source.substringAfter("network.manualPeer?.let { peer ->", "").substringBefore("activation.start()")
        assertTrue("Shared Wi-Fi must not leave the activation source address to Android", activation.contains("val binding = CarPlaySocketBinding(network.local, peer)"))
        assertTrue(activation.contains("config.receiverAddress, binding, ::status"))
    }
}
