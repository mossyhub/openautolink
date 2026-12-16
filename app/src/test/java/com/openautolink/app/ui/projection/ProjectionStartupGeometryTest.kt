package com.openautolink.app.ui.projection

import java.io.File
import org.junit.Assert.assertEquals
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
        val start = manager.substringAfter("private suspend fun startSession(").substringBefore("private suspend fun stopWithClusterHostRetention(")
        assertTrue("Both start and reconnect share startSession's mode-qualified geometry boundary",
            start.contains("awaitRenderRect(expectedMode = savedDisplayMode)"))
        assertTrue("A stale previous-mode receipt must not be sent as panel dimensions",
            start.contains("if (hasRenderRect && lastDisplayMode == savedDisplayMode)"))
    }

    private fun source(path: String): String {
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, "app/src/main/java/com/openautolink/app/$path").readText()
    }
}
