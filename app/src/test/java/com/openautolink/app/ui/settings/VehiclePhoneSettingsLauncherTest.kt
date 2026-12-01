package com.openautolink.app.ui.settings

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class VehiclePhoneSettingsLauncherTest {
    private val gm = ComponentName("com.gm.hmi.connection", "com.gm.connection.phones.PhonesActivity")
    private val gmAction = "com.gm.settings.app.PHONES"
    private val fallback = ComponentName("com.android.car.settings", "com.android.car.settings.TestBluetoothActivity")
    private lateinit var controller: ActivityController<RecordingActivity>
    private val activity get() = controller.get()

    @get:Rule val activityRule = object : ExternalResource() {
        override fun before() { controller = Robolectric.buildActivity(RecordingActivity::class.java).setup() }
        override fun after() { controller.pause().stop().destroy() }
    }

    @Test fun `verified GM Phones opens directly without extras or task flags`() {
        installGm()
        install(fallback, Settings.ACTION_BLUETOOTH_SETTINGS)
        assertEquals(VehiclePhoneSettingsLauncher.Result.GM_PHONES, launch())
        assertIntent(activity.starts.single(), gmAction, gm)
    }

    @Test fun `missing GM action falls back to the public Bluetooth Settings action`() {
        install(gm, Settings.ACTION_BLUETOOTH_SETTINGS)
        install(fallback, Settings.ACTION_BLUETOOTH_SETTINGS)
        assertEquals(VehiclePhoneSettingsLauncher.Result.BLUETOOTH_SETTINGS, launch())
        assertIntent(activity.starts.single(), Settings.ACTION_BLUETOOTH_SETTINGS, fallback)
    }

    @Test fun `nonexported or permission protected GM component is never retried via fallback`() {
        val info = installGm()
        install(fallback, Settings.ACTION_BLUETOOTH_SETTINGS)
        info.exported = false
        assertEquals(VehiclePhoneSettingsLauncher.Result.BLUETOOTH_SETTINGS, launch())
        info.exported = true
        info.permission = "vendor.permission.PRIVATE"
        assertEquals(VehiclePhoneSettingsLauncher.Result.BLUETOOTH_SETTINGS, launch())
        info.permission = null
        info.applicationInfo.permission = "vendor.permission.APP_PRIVATE"
        assertEquals(VehiclePhoneSettingsLauncher.Result.BLUETOOTH_SETTINGS, launch())
        assertEquals(List(3) { fallback }, activity.starts.map { it.component })
    }

    @Test fun `disabled OEM component never starts`() {
        installGm()
        activity.packageManager.setComponentEnabledSetting(gm, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertEquals(VehiclePhoneSettingsLauncher.Result.UNAVAILABLE, launch())
        assertTrue(activity.starts.isEmpty())
    }

    @Test fun `non-system apps cannot impersonate either destination`() {
        for (info in listOf(installGm(), install(fallback, Settings.ACTION_BLUETOOTH_SETTINGS))) {
            info.applicationInfo.flags = info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM.inv()
        }
        assertEquals(VehiclePhoneSettingsLauncher.Result.UNAVAILABLE, launch())
        assertTrue(activity.starts.isEmpty())
    }

    @Test fun `security or removal race tries a different verified Bluetooth Settings handler once`() {
        installGm()
        install(fallback, Settings.ACTION_BLUETOOTH_SETTINGS)
        for (failure in listOf(SecurityException("private detail"), ActivityNotFoundException("private detail"))) {
            activity.starts.clear()
            activity.rejectGm = failure
            assertEquals(VehiclePhoneSettingsLauncher.Result.BLUETOOTH_SETTINGS, launch())
            assertEquals(listOf(gm, fallback), activity.starts.map { it.component })
        }
    }

    @Test fun `background or unknown Park cannot launch either destination`() {
        installGm()
        install(fallback, Settings.ACTION_BLUETOOTH_SETTINGS)
        assertEquals(VehiclePhoneSettingsLauncher.Result.FOREGROUND_REQUIRED,
            VehiclePhoneSettingsLauncher.launch(activity, foregroundOnMainDisplay = false) { error("stale click") })
        assertEquals(VehiclePhoneSettingsLauncher.Result.PARK_REQUIRED,
            VehiclePhoneSettingsLauncher.launch(activity, foregroundOnMainDisplay = true) { false })
        assertTrue(activity.starts.isEmpty())
    }

    private fun launch() = VehiclePhoneSettingsLauncher.launch(activity, foregroundOnMainDisplay = true) { true }

    private fun installGm(): ActivityInfo = install(gm, gmAction, Settings.ACTION_BLUETOOTH_SETTINGS)

    private fun install(component: ComponentName, vararg actions: String): ActivityInfo {
        val pm = shadowOf(activity.packageManager)
        val info = pm.addActivityIfNotPresent(component).apply {
            exported = true
            enabled = true
            applicationInfo.enabled = true
            applicationInfo.flags = applicationInfo.flags or ApplicationInfo.FLAG_SYSTEM
        }
        for (action in actions) pm.addIntentFilterForActivity(component, IntentFilter(action).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
        return info
    }

    private fun assertIntent(intent: Intent, action: String, component: ComponentName) {
        assertEquals(action, intent.action)
        assertEquals(component, intent.component)
        assertEquals(0, intent.flags)
        assertNull(intent.extras)
        assertNull(intent.data)
    }

    class RecordingActivity : Activity() {
        val starts = mutableListOf<Intent>()
        var rejectGm: RuntimeException? = null
        override fun startActivity(intent: Intent) {
            starts += intent
            if (intent.component?.packageName == "com.gm.hmi.connection") rejectGm?.let { throw it }
        }
    }
}
