package com.openautolink.app.carplay

import org.junit.Assert.*
import org.junit.Test

class CarPlayStartupDiagnosticsTest {
    private val lines=listOf(
        "NCM startup attempt=13 timeoutMs=20 transferred=31 blockBytes=31 ready=1 writeStartMonoNs=123456789 writeElapsedUs=20123 sinceOpenUs=123456",
        "CarPlay USB stage=endpoint result=written requestMonoNs=123456789 writtenReceiptMonoNs=123456999 writeAwaitElapsedUs=210",
        "CarPlay network stage=control-accepted authentication=pending acceptedMonoNs=123456789")

    @Test fun permitsOnlyTheNumericStartupReceiptSchemas() {
        lines.forEach { assertEquals("CARPLAY_AUDIO session=1 $it",CarPlayAudioDiagnostics.sanitize(1,it)) }
        assertNotNull(CarPlayAudioDiagnostics.sanitize(1,lines[0].replace("transferred=31","transferred=-1")))
    }
    @Test fun accessPointStartupOutcomePermitsOnlyFiniteEvidenceWithoutAddresses() {
        val prefix = "CarPlay network stage=ap-startup outcome="
        for (outcome in listOf("no-tcp", "tcp-observed", "rejected", "setup-incomplete", "runtime-ready")) {
            val line = prefix + outcome
            assertEquals("CARPLAY_AUDIO session=1 $line", CarPlayAudioDiagnostics.sanitize(1, line))
            assertNull(CarPlayAudioDiagnostics.sanitize(1, "$line peer=fe80::1"))
        }
        assertNull(CarPlayAudioDiagnostics.sanitize(1, prefix + "firewall-dropped"))
    }

    @Test fun accessPointStartupOutcomeSurvivesOrdinaryStatusFloodExactlyOnce() {
        val lines = mutableListOf<String>()
        val reporter = CarPlayAudioDiagnosticReporter(1, { 0L }, { lines.add(it) })
        repeat(CarPlayAudioDiagnosticReporter.MAX_EVENTS_PER_SECOND) {
            reporter.record("CarPlay RFCOMM connected · authentication pending")
        }
        reporter.record("CarPlay network stage=ap-startup outcome=no-tcp")
        reporter.record("CarPlay network stage=ap-startup outcome=runtime-ready")
        assertEquals(listOf("CARPLAY_AUDIO session=1 CarPlay network stage=ap-startup outcome=no-tcp"),
            lines.filter { it.contains("stage=ap-startup") })
    }

    @Test fun rejectsPayloadAddressKeysUnknownFieldsAndUnboundedNumbers() {
        lines.forEach { line ->
            assertNull(CarPlayAudioDiagnostics.sanitize(1,"$line key=secret"))
            assertNull(CarPlayAudioDiagnostics.sanitize(1,"$line\nsecret"))
            assertNull(CarPlayAudioDiagnostics.sanitize(1,line.replace("123456789","fe80::1")))
            assertNull(CarPlayAudioDiagnostics.sanitize(1,line.replace("123456789","1234567890123456789012345")))
        }
    }

    @Test fun tunnelMilestonesSurviveAStatusFloodWithoutLeakingOrRepeating() {
        val lines = mutableListOf<String>()
        val reporter = CarPlayAudioDiagnosticReporter(1, { 0L }, { lines.add(it) })
        repeat(CarPlayAudioDiagnosticReporter.MAX_EVENTS_PER_SECOND) {
            reporter.record("CarPlay RFCOMM connected · authentication pending")
        }
        val prefix = "CarPlay iap2-tunnel stage="
        val stages = listOf("setup-requested", "setup-rejected", "listener-bound", "setup-reply-sent",
            "tcp-connected", "first-data", "runtime-started", "identification-passed", "authenticated",
            "transport-ended", "identification-failed", "authentication-failed", "runtime-rejected",
            "deadline-projection-retained", "deadline-no-projection")
        for (stage in stages) {
            val msg = prefix + stage
            reporter.record(msg)
            reporter.record(msg)
            assertNull(CarPlayAudioDiagnostics.sanitize(1, "$msg peer=fe80::1"))
            assertNull(CarPlayAudioDiagnostics.sanitize(1, "$msg seed=123"))
        }
        assertNull(CarPlayAudioDiagnostics.sanitize(1, prefix + "unexpected"))
        assertEquals(stages.map { "CARPLAY_AUDIO session=1 $prefix$it" }, lines.filter { prefix in it })
    }
}
