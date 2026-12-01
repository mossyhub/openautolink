package com.openautolink.app.data

import android.app.Application
import android.content.pm.PackageInfo
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class DisplayModeUpgradeTest {
    private val cutoff = 1796091000000L
    private val key = stringPreferencesKey("display_mode")
    private val unrelated = stringPreferencesKey("unrelated_test_setting")

    @Test fun oldImplicitFullscreenSurvivesUpgrade() = exercise(cutoff - 86_400_000, cutoff + 900_000, null,
        "fullscreen_immersive", false)

    @Test fun explicitFullScreenAndVisibleAreNeverReplaced() {
        exercise(cutoff - 86_400_000, cutoff + 900_000, "system_ui_visible", "system_ui_visible", true)
        exercise(cutoff - 86_400_000, cutoff + 900_000, "fullscreen_immersive", "fullscreen_immersive", true)
    }

    @Test fun freshAndNewDefaultCohortKeepBarsVisible() {
        exercise(cutoff + 900_000, cutoff + 900_000, null, "system_ui_visible", false)
        exercise(cutoff + 900_000, cutoff + 1_000_000, null, "system_ui_visible", false)
    }

    @Test fun missingOrInvertedInstallTimesDoNotTriggerRecovery() {
        exercise(0, cutoff + 900_000, null, "system_ui_visible", false)
        exercise(cutoff + 1_000_000, cutoff - 1, null, "system_ui_visible", false)
    }

    @Test fun goldenPackagesUseTheirOwnCutoffAndKeepExplicitChoices() {
        val golden = 1796094900000L
        for (pkg in listOf("com.openautolink.app") + (2..5).map { "com.openautolink.app.group$it" }) {
            exercise(golden - 1000, golden + 1000, null, "fullscreen_immersive", false, packageName = pkg)
            exercise(golden - 1000, golden + 1000, "system_ui_visible", "system_ui_visible", true, packageName = pkg)
            exercise(golden + 1000, golden + 1000, null, "system_ui_visible", false, packageName = pkg)
        }
    }

    @Test fun unknownPackageDoesNotInheritFullscreen() = exercise(cutoff - 86_400_000, cutoff + 900_000, null,
        "system_ui_visible", false, packageName = "com.example.repack")

    private fun exercise(first: Long, last: Long, saved: String?, expected: String, explicit: Boolean,
        packageName: String = "com.openautolink.app.ring0") = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val packageInfo = PackageInfo().apply {
            this.packageName = packageName
            firstInstallTime = first
            lastUpdateTime = last
        }
        val file = app.preferencesDataStoreFile("display-test-${java.util.UUID.randomUUID()}")
        val seedJob = SupervisorJob()
        val seed = PreferenceDataStoreFactory.create(scope = CoroutineScope(seedJob + Dispatchers.IO)) { file }
        seed.edit { row ->
            row[unrelated] = "kept"
            if (saved != null) row[key] = saved
        }
        seedJob.cancelAndJoin()
        val nextJob = SupervisorJob()
        try {
            val next = PreferenceDataStoreFactory.create(
                migrations = listOf(DisplayModeInstallMigration.forPackage(packageName, packageInfo)),
                scope = CoroutineScope(nextJob + Dispatchers.IO),
            ) { file }
            val prefs = AppPreferences::class.java.getDeclaredConstructor(DataStore::class.java)
                .apply { isAccessible = true }.newInstance(next)
            assertEquals(AppPreferences.DisplayModePreference(expected, explicit), prefs.displayModePreference.first())
            assertEquals(saved, next.data.first()[key])
            assertEquals("kept", next.data.first()[unrelated])
            prefs.setDisplayMode("system_ui_visible")
            assertEquals(AppPreferences.DisplayModePreference("system_ui_visible", true), prefs.displayModePreference.first())
        } finally { nextJob.cancelAndJoin() }
    }
}
