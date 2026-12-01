package com.openautolink.app.data

import android.content.Context
import android.content.pm.PackageInfo
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey


/** Recover the old implicit Fullscreen mode only for known pre-change installs. */
internal class DisplayModeInstallMigration private constructor(private val priorFullscreenInstall: Boolean) :
    DataMigration<Preferences> {
    companion object {
        val INHERITED_MODE = stringPreferencesKey("display_mode_inherited_v1")
        private const val RING0_PACKAGE = "com.openautolink.app.ring0"
        private val GOLDEN_PACKAGES = setOf("com.openautolink.app",
            "com.openautolink.app.group2", "com.openautolink.app.group3",
            "com.openautolink.app.group4", "com.openautolink.app.group5")

        // 2026-12-01 02:10 UTC: a conservative lower bound before the first approved 618
        // artifact was built and uploaded. Installs in or after that window are not inferred.
        private const val BEFORE_RING0_SYSTEM_UI_DEFAULT_MS = 1796091000000L
        // 2026-12-01 03:15 UTC: before packaging the first non-Ring0 golden candidate.
        // The last shipped internal/public build for these packages still defaulted to Fullscreen.
        private const val BEFORE_GOLDEN_SYSTEM_UI_DEFAULT_MS = 1796094900000L

        @Suppress("DEPRECATION")
        fun forContext(context: Context): DisplayModeInstallMigration = forPackage(context.packageName,
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull())

        fun forPackage(packageName: String, info: PackageInfo?): DisplayModeInstallMigration {
            val cutoff = when (packageName) {
                RING0_PACKAGE -> BEFORE_RING0_SYSTEM_UI_DEFAULT_MS
                in GOLDEN_PACKAGES -> BEFORE_GOLDEN_SYSTEM_UI_DEFAULT_MS
                else -> return DisplayModeInstallMigration(false)
            }
            val legacy = info?.packageName == packageName && info.firstInstallTime in 1 until cutoff &&
                info.lastUpdateTime >= cutoff
            return DisplayModeInstallMigration(legacy)
        }
    }

    override suspend fun shouldMigrate(currentData: Preferences): Boolean = priorFullscreenInstall &&
        AppPreferences.DISPLAY_MODE !in currentData && INHERITED_MODE !in currentData

    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply {
        this[INHERITED_MODE] = "fullscreen_immersive"
    }

    override suspend fun cleanUp() = Unit
}