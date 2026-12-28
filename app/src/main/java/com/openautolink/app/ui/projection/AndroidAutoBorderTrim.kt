package com.openautolink.app.ui.projection

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import com.openautolink.app.data.AppPreferences

/**
 * Pushes the empty gap Android Auto draws around its cards off the panel edge.
 *
 * The gap is part of the phone's own layout, so no margin or scaling value removes it. Instead the
 * projection is laid out in a rectangle slightly larger than the visible one, overhanging the top,
 * the bottom and the side opposite the Android Auto rail. Because the same enlarged rectangle is
 * reported as the render rect, the phone composes for its aspect ratio and pixels stay square.
 * Touch is measured inside that rectangle too, so it needs no separate correction.
 */
internal data class AndroidAutoBorderTrim(val left: Int = 0, val vertical: Int = 0, val right: Int = 0) {
    companion object {
        /** Letterbox promises the full frame, so only Fill mode trims. */
        fun resolve(trimPx: Int, scalingMode: String, driveSide: String): AndroidAutoBorderTrim {
            val trim = trimPx.coerceIn(0, AppPreferences.MAX_AA_BORDER_TRIM_PX)
            return when {
                trim == 0 || scalingMode != "crop" -> AndroidAutoBorderTrim()
                driveSide == "right" -> AndroidAutoBorderTrim(left = trim, vertical = trim)
                else -> AndroidAutoBorderTrim(vertical = trim, right = trim)
            }
        }
    }
}

/** Keeps the visible size, but measures the content larger and lets it overhang by [trim]. */
internal fun Modifier.overhang(trim: AndroidAutoBorderTrim): Modifier =
    if (trim == AndroidAutoBorderTrim()) this
    else layout { measurable, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val placeable = measurable.measure(
            Constraints.fixed(width + trim.left + trim.right, height + 2 * trim.vertical),
        )
        // Absolute placement: an RTL locale must not swap the trimmed side.
        layout(width, height) { placeable.place(-trim.left, -trim.vertical) }
    }
