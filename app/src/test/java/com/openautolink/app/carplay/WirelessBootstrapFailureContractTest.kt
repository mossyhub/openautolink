package com.openautolink.app.carplay

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessBootstrapFailureContractTest {
    private val source: String = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .map { File(it, "app/src/main/java/com/openautolink/app/carplay/OalCarPlayRuntime.kt") }
        .first { it.isFile }.readText()

    @Test fun renderedProjectionDoesNotTurnBootstrapIoFailureIntoHandoff() {
        val catch = source.substringAfter("val frame = try { bootstrap.recv(1000) }")
            .substringBefore("if (frame != null")
        assertTrue("Only accessory-runtime readiness can retain legacy failure handoff",
            Regex("""catch \(failure: java\.io\.IOException\) \{\s*if \(!projection\.runtimeReady\) throw failure\s*handOffBootstrap\(\)\s*continue\s*}""").containsMatchIn(catch))
    }

    @Test fun earlyBootstrapCloseKeepsTheOriginalReadinessRequirement() {
        assertTrue("A closed bootstrap with no qualified accessory runtime is not proof of handoff",
            Regex("""if \(bootstrap\.isClosed\) \{\s*check\(projection\.runtimeReady\)\s*\{[^}]*}\s*handOffBootstrap\(\)\s*}""").containsMatchIn(source))
    }
}
