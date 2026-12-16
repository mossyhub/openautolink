package com.openautolink.app.ui.projection

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionStartupGeometryTest {
    @Test fun uninitializedProjectionCannotPresentTheFreshInstallModeAsSaved() {
        assertEquals("A cold projection must not lay out with a guessed display mode", "", ProjectionUiState().displayMode)
        assertEquals("fullscreen_immersive", ProjectionUiState(displayMode = "fullscreen_immersive").displayMode)
        assertEquals("system_ui_visible", ProjectionUiState(displayMode = "system_ui_visible").displayMode)
    }

    @Test fun viewportCannotMeasureBeforeSavedDisplayModeIsKnown() {
        val screen = source("ui/projection/ProjectionScreen.kt")
        val gate = screen.indexOf("if (uiState.displayMode.isEmpty())")
        assertTrue("Projection must not compose a viewport from the default before preference hydration", gate >= 0)
        assertTrue(gate < screen.indexOf("if (carPlayState.selected)"))
        assertTrue(gate < screen.indexOf("ProjectionViewport(\n        uiState.displayMode"))
        val measurement = screen.substringAfter("val rrW = constraints.maxWidth").substringBefore("// ── Video surface rendering")
        assertTrue("Mode/size must publish synchronously, not from a cancelable initial effect",
            measurement.contains("SideEffect {") && measurement.contains("viewModel.setRenderRect(rrW, rrH, panelDpi, uiState.displayMode)"))
        assertTrue(!measurement.contains("LaunchedEffect(rrW, rrH, panelDpi, uiState.displayMode)"))
    }

    @Test fun nativeGeometryCannotReuseAReceiptFromAnotherMode() {
        val manager = source("session/SessionManager.kt")
        val await = manager.substringAfter("suspend fun awaitRenderRect(").substringBefore("// Audio player")
        assertTrue(await.contains("expectedMode"))
        assertTrue(await.contains("lastDisplayMode == expectedMode"))
        assertTrue("Geometry timeout must not depend on wall clock", await.contains("withTimeoutOrNull(timeoutMs)"))
        val publicStart = manager.substringAfter("suspend fun start(").substringBefore("private suspend fun startSession(")
        val reconnect = manager.substringAfter("suspend fun reconnect(").substringBefore("private suspend fun doReconnectAfterCancel(")
        assertTrue("Start must wait before taking the lifecycle mutex", publicStart.indexOf("awaitSavedRenderRect(") in 0 until publicStart.indexOf("startMutex.lock()"))
        assertTrue("Reconnect must wait before taking the lifecycle mutex", reconnect.indexOf("awaitSavedRenderRect(") in 0 until reconnect.indexOf("startMutex.lock()"))
        val start = manager.substringAfter("private suspend fun startSession(").substringBefore("private suspend fun stopWithClusterHostRetention(")
        assertFalse("Native start must not wait while holding the lifecycle mutex", start.contains("awaitRenderRect(expectedMode = savedDisplayMode)"))
        assertTrue("A stale previous-mode receipt must not be sent as panel dimensions",
            start.contains("if (hasRenderRect && lastDisplayMode == savedDisplayMode)"))
    }

    @Test fun modeMismatchRejectsStaleGeometryAndMatchingReceiptCompletes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val manager = com.openautolink.app.session.SessionManager(scope)
        try {
            manager.setRenderRect(2914, 967, 160, "system_ui_visible")
            assertFalse(manager.awaitRenderRect(timeoutMs = 1, expectedMode = "fullscreen_immersive"))
            manager.setRenderRect(2914, 1134, 160, "fullscreen_immersive")
            assertTrue(manager.awaitRenderRect(timeoutMs = 1, expectedMode = "fullscreen_immersive"))
        } finally { scope.cancel() }
    }

    @Test fun geometryWaitCanBeRevokedWithoutWaitingForDeadline() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val manager = com.openautolink.app.session.SessionManager(scope)
        try {
            val method = manager.javaClass.methods.firstOrNull { it.name == "awaitRenderRect" && it.parameterTypes.any { it == kotlin.jvm.functions.Function0::class.java } }
            assertNotNull("Geometry wait must accept live revocation", method)
            val result = suspendCancellableCoroutine<Boolean> { continuation ->
                val outcome = method!!.invoke(manager, 1000L, "fullscreen_immersive", { false }, object : Continuation<Boolean> {
                    override val context = continuation.context
                    override fun resumeWith(value: Result<Boolean>) { continuation.resumeWith(value) }
                })
                if (outcome is Boolean) continuation.resume(outcome)
            }
            assertFalse(result)
        } finally { scope.cancel() }
    }

    private fun source(path: String): String {
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, "app/src/main/java/com/openautolink/app/$path").readText()
    }
}
