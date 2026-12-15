package com.openautolink.app.ui.settings

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.openautolink.app.ui.testing.createOalComposeRule
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class, qualifiers = "w960dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class LauncherIconSettingTest {
    @get:Rule val compose = createOalComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private fun state(icon: LauncherIcon) =
        app.packageManager.getComponentEnabledSetting(ComponentName(app, icon.aliasClass))
    private fun radio(icon: LauncherIcon) =
        compose.onNode(hasAnyAncestor(hasTestTag("launcherIcon_${icon.name}")) and isSelectable(), useUnmergedTree = true)

    @Test fun switchingEnablesTheNewEntryBeforeHidingTheOtherAndCanReturnToDefaults() {
        assertEquals(LauncherIcon.STANDARD, LauncherIconSwitcher.current(app))
        assertTrue(LauncherIconSwitcher.select(app, LauncherIcon.GM_LINE))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state(LauncherIcon.GM_LINE))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state(LauncherIcon.STANDARD))
        assertEquals(LauncherIcon.GM_LINE, LauncherIconSwitcher.current(app))
        assertTrue(LauncherIconSwitcher.select(app, LauncherIcon.STANDARD))
        assertEquals("manifest default: enabled", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, state(LauncherIcon.STANDARD))
        assertEquals("manifest default: disabled", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, state(LauncherIcon.GM_LINE))
        assertEquals(LauncherIcon.STANDARD, LauncherIconSwitcher.current(app))
    }

    @Test fun settingShowsTheCurrentIconAndSwitchesOnTap() {
        compose.setContent { MaterialTheme { LauncherIconSetting() } }
        radio(LauncherIcon.STANDARD).assertIsSelected()
        compose.onNodeWithTag("launcherIcon_GM_LINE").performClick()
        assertEquals(LauncherIcon.GM_LINE, LauncherIconSwitcher.current(app))
        radio(LauncherIcon.GM_LINE).assertIsSelected()
        radio(LauncherIcon.STANDARD).assertIsNotSelected()
        compose.onNodeWithTag("launcherIcon_STANDARD").performClick()
        assertEquals(LauncherIcon.STANDARD, LauncherIconSwitcher.current(app))
        radio(LauncherIcon.STANDARD).assertIsSelected()
    }
}

class LauncherIconManifestTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private val manifest: Element = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml")).documentElement
    private fun Element.children(tag: String) =
        getElementsByTagName(tag).let { list -> (0 until list.length).map { list.item(it) as Element } }
    private fun Element.attr(name: String): String = getAttributeNS(ns, name)
    private fun Element.isLauncherEntry() = children("intent-filter").any { filter ->
        filter.children("action").any { it.attr("name") == "android.intent.action.MAIN" } &&
            filter.children("category").any { it.attr("name") == "android.intent.category.LAUNCHER" }
    }

    @Test fun onlyTheIconAliasesAreLauncherEntriesAndTheyMatchTheSwitcher() {
        val main = manifest.children("activity").single { it.attr("name") == ".MainActivity" }
        assertFalse("MainActivity itself must not be a launcher entry", main.isLauncherEntry())
        val aliases = manifest.children("activity-alias").associateBy { it.attr("name") }
        assertEquals(setOf(".LauncherStandardIcon", ".LauncherGmLineIcon"), aliases.keys)
        for ((name, alias) in aliases) {
            assertEquals(".MainActivity", alias.attr("targetActivity"))
            assertTrue("$name is a launcher entry", alias.isLauncherEntry())
            assertTrue("$name stays usable while driving", alias.children("meta-data").any {
                it.attr("name") == "distractionOptimized" && it.attr("value") == "true" })
        }
        assertEquals("true", aliases.getValue(".LauncherStandardIcon").attr("enabled"))
        assertEquals("false", aliases.getValue(".LauncherGmLineIcon").attr("enabled"))
        for (attribute in listOf("icon", "roundIcon"))
            assertEquals("@drawable/ic_launcher_gm_line", aliases.getValue(".LauncherGmLineIcon").attr(attribute))
        assertEquals("com.openautolink.app.LauncherStandardIcon", LauncherIcon.STANDARD.aliasClass)
        assertEquals("com.openautolink.app.LauncherGmLineIcon", LauncherIcon.GM_LINE.aliasClass)
    }

    @Test fun gmLineIconIsWhiteLineArtWithNoTile() {
        val glyph = File("src/main/res/drawable/ic_launcher_gm_line.xml").readText()
        // Android draws adaptive icons on an opaque tile (black behind transparency).
        assertTrue(glyph.contains("<vector") && !glyph.contains("<adaptive-icon"))
        assertTrue(glyph.contains("android:strokeColor=\"#FFFFFFFF\""))
        assertFalse("no filled shapes", Regex("android:fillColor=\"#(?!00)").containsMatchIn(glyph))
    }
}
