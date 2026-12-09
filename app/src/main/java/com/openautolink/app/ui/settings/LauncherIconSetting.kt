package com.openautolink.app.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.openautolink.app.MainActivity
import com.openautolink.app.R

/** One launcher entry (activity-alias in the manifest) per icon; every entry opens [MainActivity]. */
internal enum class LauncherIcon(
    aliasSimpleName: String,
    val label: String,
    val description: String,
    @DrawableRes val preview: Int,
) {
    STANDARD("LauncherStandardIcon", "Standard", "The green OpenAutoLink icon.", R.mipmap.ic_launcher),
    GM_LINE("LauncherGmLineIcon", "GM style",
        "The same logo as a white outline with no background, matching GM's taskbar icons.", R.drawable.ic_launcher_gm_line);

    // Manifest names resolve against the code namespace, not a custom application ID.
    val aliasClass: String = "${MainActivity::class.java.name.substringBeforeLast('.')}.$aliasSimpleName"
}

/** Switches the visible launcher entry. The platform keeps the choice across restarts and updates. */
internal object LauncherIconSwitcher {
    fun current(context: Context): LauncherIcon {
        val state = runCatching {
            context.packageManager.getComponentEnabledSetting(component(context, LauncherIcon.GM_LINE))
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        return if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) LauncherIcon.GM_LINE else LauncherIcon.STANDARD
    }

    /** Enables [icon]'s entry before hiding the other, so the app always has a launcher entry. */
    fun select(context: Context, icon: LauncherIcon): Boolean = runCatching {
        val pm = context.packageManager
        val standard = component(context, LauncherIcon.STANDARD)
        val gmLine = component(context, LauncherIcon.GM_LINE)
        val flags = PackageManager.DONT_KILL_APP
        if (icon == LauncherIcon.GM_LINE) {
            pm.setComponentEnabledSetting(gmLine, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, flags)
            pm.setComponentEnabledSetting(standard, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, flags)
        } else {
            // Back to the manifest defaults: standard enabled, GM line disabled.
            pm.setComponentEnabledSetting(standard, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, flags)
            pm.setComponentEnabledSetting(gmLine, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, flags)
        }
        true
    }.getOrDefault(false)

    private fun component(context: Context, icon: LauncherIcon) = ComponentName(context, icon.aliasClass)
}

/** Settings → Display → App icon. Applies immediately; it is not part of Save changes. */
@Composable
internal fun LauncherIconSetting() {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(LauncherIconSwitcher.current(context)) }
    var failed by remember { mutableStateOf(false) }
    fun choose(icon: LauncherIcon) {
        if (icon == selected) return
        failed = !LauncherIconSwitcher.select(context, icon)
        if (!failed) selected = icon
    }
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        SectionHeader("App icon")
        SettingsHelp(
            "Changes the OpenAutoLink icon in the car's app list right away. " +
                "If you pinned OpenAutoLink to the taskbar, pin it again after switching.",
        )
        LauncherIcon.entries.forEach { icon ->
            Row(
                Modifier.fillMaxWidth().clickable { choose(icon) }.padding(vertical = 10.dp)
                    .testTag("launcherIcon_${icon.name}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == icon, onClick = { choose(icon) })
                Spacer(Modifier.width(12.dp))
                LauncherIconPreview(icon)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(icon.label, style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected == icon) FontWeight.SemiBold else FontWeight.Normal)
                    Text(icon.description, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (failed) Text("The icon couldn't be changed. Try again.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun LauncherIconPreview(icon: LauncherIcon) {
    val context = LocalContext.current
    val image = remember(icon) {
        runCatching { context.getDrawable(icon.preview)?.toBitmap(144, 144)?.asImageBitmap() }.getOrNull()
    }
    // Taskbar-coloured tile, so the white line icon is visible whatever the surface behind it.
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF3C3463)),
        contentAlignment = Alignment.Center) {
        image?.let { Image(it, contentDescription = null, modifier = Modifier.size(40.dp)) }
    }
}
