package com.openautolink.app.ui.projection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.openautolink.app.ui.theme.ConnectionVisuals
import androidx.compose.ui.unit.dp

internal data class PhoneConnectionAction(val text: String, val onClick: () -> Unit)

internal val ConnectionSlate = ConnectionVisuals.Surface
internal val ConnectionLight = ConnectionVisuals.Text

/** A single heading, one next step and only actions that apply to this transport. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneConnectionPanel(
    title: String,
    detail: String,
    primary: PhoneConnectionAction? = null,
    additional: List<PhoneConnectionAction> = emptyList(),
    otherChoice: PhoneConnectionAction? = null,
    needsAttention: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(modifier.widthIn(max = 540.dp), shape = RoundedCornerShape(16.dp),
        color = ConnectionSlate, contentColor = ConnectionLight) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall,
                color = if (needsAttention) ConnectionVisuals.Attention else ConnectionLight)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodyLarge, color = ConnectionVisuals.Muted)
            if (primary != null || otherChoice != null || additional.isNotEmpty()) FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOfNotNull(primary, otherChoice).forEach { action ->
                    Button(onClick = action.onClick, modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ConnectionVisuals.Action, contentColor = ConnectionVisuals.OnAction)) {
                        Text(action.text)
                    }
                }
                additional.forEach { action ->
                    TextButton(onClick = action.onClick, modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = ConnectionVisuals.Action)) { Text(action.text) }
                }
            }
        }
    }
}
