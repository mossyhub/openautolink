package com.openautolink.app.ui.components

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Non-snapshot holder: written during layout, read only by the drag gesture. */
private class MeasuredGeometry {
    var value: OverlayButtonGeometry? = null
    var placed = IntOffset.Zero
}

/**
 * Lets a long press move [content], of any size, and remembers where it was left. Placement is stored
 * like the OAL button's, so "Restore button positions" resets it too. Taps still reach [content].
 */
@Composable
internal fun DraggableOverlay(
    positionKey: String,
    defaultAlignment: Alignment,
    modifier: Modifier = Modifier,
    defaultTop: Dp = 8.dp,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val physicalDensity = LocalView.current.resources.displayMetrics.density
    val prefs = remember(context) { context.getSharedPreferences("overlay_positions", Context.MODE_PRIVATE) }
    val store = remember(prefs, positionKey) { OverlayButtonPositionStore(prefs, positionKey) }
    var savedEpoch by remember(store) { mutableIntStateOf(0) }
    DisposableEffect(prefs, positionKey) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith("${positionKey}_")) savedEpoch++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // Non-null only during a drag, which a text or size change must not interrupt.
    var dragged by remember(store) { mutableStateOf<OverlayButtonPoint?>(null) }
    val measured = remember(store) { MeasuredGeometry() }

    OverlaySafeArea(modifier) {
        val origin = LocalOverlaySafeAreaOrigin.current
        Box(
            Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val edge = 8.dp.roundToPx()
                    val anchor = defaultAlignment.align(
                        IntSize(placeable.width, placeable.height),
                        IntSize((constraints.maxWidth - 2 * edge).coerceAtLeast(0), constraints.maxHeight),
                        LayoutDirection.Ltr,
                    ) + IntOffset(edge, defaultTop.roundToPx())
                    val geometry = OverlayButtonGeometry(
                        parentWidth = constraints.maxWidth.toFloat(), parentHeight = constraints.maxHeight.toFloat(),
                        anchorX = anchor.x.toFloat(), anchorY = anchor.y.toFloat(),
                        buttonWidth = placeable.width.toFloat(), buttonHeight = placeable.height.toFloat(),
                        density = physicalDensity, originX = origin.x, originY = origin.y,
                    )
                    measured.value = geometry
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        savedEpoch // Re-place after a save or reset.
                        val offset = dragged?.let(geometry::clampOffset)
                            ?: store.readOffset(geometry, OverlayButtonPoint(0f, 0f))
                        measured.placed = IntOffset((anchor.x + offset.x).roundToInt(), (anchor.y + offset.y).roundToInt())
                        placeable.place(measured.placed)
                    }
                }
                .alpha(if (dragged != null) 0.6f else 1f)
                .pointerInput(store) {
                    awaitEachGesture {
                        // The Initial pass runs before the content, so consuming here cancels its click.
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val endedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            do {
                                val change = awaitPointerEvent(PointerEventPass.Initial).changes
                                    .firstOrNull { it.id == down.id }
                            } while (change != null && change.pressed &&
                                (change.position - down.position).getDistance() <= viewConfiguration.touchSlop)
                            true
                        }
                        val start = measured.value
                        if (endedEarly != null || start == null) return@awaitEachGesture
                        var offset = OverlayButtonPoint(
                            measured.placed.x - start.anchorX, measured.placed.y - start.anchorY)
                        var moved = false
                        dragged = offset
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                event.changes.forEach { it.consume() }
                                val geometry = measured.value ?: break
                                // Follow the finger's place on screen instead of adding up deltas: Compose skips
                                // moves whose local position is unchanged, as when finger and overlay move together.
                                val next = geometry.clampOffset(OverlayButtonPoint(
                                    measured.placed.x + change.position.x - down.position.x - geometry.anchorX,
                                    measured.placed.y + change.position.y - down.position.y - geometry.anchorY,
                                ))
                                moved = moved || next != offset
                                offset = next
                                dragged = next
                                if (!change.pressed) {
                                    if (moved) store.saveOffset(geometry, offset)
                                    break
                                }
                            }
                        } finally {
                            dragged = null
                        }
                    }
                },
        ) { content() }
    }
}
