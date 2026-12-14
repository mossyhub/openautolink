package com.openautolink.app.session

internal data class AndroidAutoControlArea(
    val top: Int,
    val bottom: Int,
    val left: Int,
    val right: Int,
)

/** Android Auto owns layout inside this receiver-supplied control-safe rectangle in every display mode. */
internal object AndroidAutoControlAreaPolicy {
    @Suppress("UNUSED_PARAMETER")
    fun effectiveInsets(
        displayMode: String,
        top: Int,
        bottom: Int,
        left: Int,
        right: Int,
    ) = AndroidAutoControlArea(
        top.coerceAtLeast(0),
        bottom.coerceAtLeast(0),
        left.coerceAtLeast(0),
        right.coerceAtLeast(0),
    )
}
