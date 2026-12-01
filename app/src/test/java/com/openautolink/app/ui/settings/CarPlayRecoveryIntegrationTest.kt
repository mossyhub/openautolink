package com.openautolink.app.ui.settings

import com.openautolink.app.data.CarPlaySettings
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CarPlayRecoveryIntegrationTest {
    private fun source(path: String): String {
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, "app/src/main/java/com/openautolink/app/$path").readText()
    }
    @Test fun codecPreferenceSurvivesStorageWithoutChangingAndroidAutoCodec() {
        val restored = CarPlaySettings.decode("""{"videoCodec":"hevc","resolution":"custom","widthPixels":2400,"heightPixels":960,"fps":31}""")
        assertTrue(CarPlaySettings.encode(restored).contains("\"videoCodec\":\"hevc\""))
        assertTrue(CarPlaySettings.encode(CarPlaySettings()).contains("\"videoCodec\":\"hevc\""))
        assertTrue(restored.displayRequest().preferHevc)
        assertTrue(com.openautolink.app.data.CarPlaySettingsPolicy.runtimeConfig(
            restored.copy(enabled = true), restored.displayRequest()).display.preferHevc)
        assertTrue(CarPlaySettings().displayRequest().preferHevc)
        assertFalse(CarPlaySettings(videoCodec = "h264").displayRequest().preferHevc)
        assertNull(carPlayEditError(restored))
        assertNotNull(carPlayEditError(restored.copy(videoCodec = "vp9")))
        assertEquals("h264", CarPlaySettings.decode("""{"videoCodec":"vp9"}""").videoCodec)
    }
    @Test fun projectionFitsActualQualifiedDimensionsInsteadOfHardcodedSixteenNine() {
        val layer = source("carplay/CarPlayProjectionLayer.kt")
        assertFalse(layer.contains("aspectRatio(16f / 9f"))
        assertTrue(layer.contains("viewModel.carPlayDisplay"))
        assertTrue(layer.contains("aspectRatio(display.width.toFloat() / display.height"))
        assertTrue(layer.contains("onSizeChanged"))
        assertTrue(layer.contains("update ="))
    }
    @Test fun savedIphonePermissionResultUsesTheDedicatedPendingRequestNotGenericRetry() {
        val screen = source("ui/projection/ProjectionScreen.kt")
        val result = screen.substringAfter("val savedIphonePermissionLauncher =").substringBefore("val connectSavedIphone:")
        assertTrue(result.contains("val request = pendingIphonePermission"))
        assertTrue(result.contains("pendingIphonePermission = null"))
        assertTrue(result.contains("viewModel.completeSavedIphoneConnection(request)"))
        assertFalse(result.contains("viewModel.connectCarPlay()"))
        val click = screen.substringAfter("val connectSavedIphone:").substringBefore("val connectionMode by")
        val capture = click.indexOf("viewModel.beginExplicitWirelessIphoneConnection()")
        val launch = click.indexOf("savedIphonePermissionLauncher.launch")
        assertTrue(capture >= 0 && launch > capture)
        assertTrue(screen.contains("onConnectIphone = connectSavedIphone"))
    }

    @Test fun recoveryPanelNeverObscuresRenderedCarPlay() {
        val screen = source("ui/projection/ProjectionScreen.kt")
        val branch = screen.substringAfter("if (carPlayState.selected) {").substringBefore("return\n    }")
        val guard = branch.substringBefore("CarPlayRecoveryPanel(").substringAfterLast("if (")
        assertTrue(guard.contains("!carPlayState.evidence.videoRendered"))
    }
}
