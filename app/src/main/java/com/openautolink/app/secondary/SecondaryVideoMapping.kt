package com.openautolink.app.secondary

import com.openautolink.app.cluster.*

/** Geometry-only contract consumed by each independent decoder/EGL owner. */
interface VideoMapping {
    val target: SecondaryRenderTarget
    val gmReceipt: QualifiedClusterDisplay? get() = null
    val codedSize: PixelSize
    val codecCrop: PixelRect
    val framesPerSecond: Int
    val drawableSize: PixelSize
    val codecMargins: PixelInsets
    val encodedToHost: ClusterVideoTransform
    val drawableToHost: ClusterVideoTransform
    val destination: VideoRect
    val destinationPixels: PixelRect
    val safeInDrawable: PixelRect
    val phoneSafeInsets: PixelInsets
    val stableContentInsets: PixelInsets
}

/** Local coordinates of the actual owned Surface; no physical-panel/profile transform. */
internal class RetainedWindowMapping(mapping: VideoMapping) : VideoMapping by mapping

/** Frozen aspect/crop receipt; construction fails rather than moving essential content into bars. */
class SecondaryVideoMapping private constructor(
    override val target: SecondaryRenderTarget,
    override val codedSize: PixelSize,
    override val codecCrop: PixelRect,
    override val framesPerSecond: Int,
    trimSafeToVideo: Boolean,
) : VideoMapping {
    constructor(target: SecondaryRenderTarget, codedSize: PixelSize, codecCrop: PixelRect, framesPerSecond: Int) :
        this(target, codedSize, codecCrop, framesPerSecond, trimSafeToVideo = false)
    init {
        require(codedSize.bounds.contains(codecCrop))
        require(framesPerSecond in 1..30)
    }
    override val drawableSize = PixelSize(codecCrop.width, codecCrop.height)
    override val codecMargins = PixelInsets.around(codedSize, codecCrop)
    override val encodedToHost = ClusterVideoTransform.aspectFit(codecCrop, target.output)
    override val drawableToHost = ClusterVideoTransform.aspectFit(drawableSize.bounds, target.output)
    override val destination: VideoRect get() = drawableToHost.destination
    override val destinationPixels = destination.inward()
    override val safeInDrawable = drawableToHost.inverseInward(
        if (trimSafeToVideo) target.safe.intersect(destinationPixels) ?: target.safe else target.safe)
    override val phoneSafeInsets = PixelInsets.around(drawableSize, safeInDrawable)
    override val stableContentInsets: PixelInsets get() = phoneSafeInsets
    init { require(target.output.contains(destinationPixels)) }

    companion object {
        private val CARPLAY_CODED_SIZE = PixelSize(1280, 480)

        /** Fit the selected alternate canvas inward; the default is the legacy fallback only. */
        internal fun carPlayDestination(output: PixelRect, coded: PixelSize = CARPLAY_CODED_SIZE): PixelRect =
            ClusterVideoTransform.aspectFit(coded.bounds, output).destination.inward()

        /** [coded] is the one advertised frame; the centred crop keeps the output's aspect inside it. */
        fun androidAuto(target: SecondaryRenderTarget, coded: PixelSize = PixelSize(1280, 720)): SecondaryVideoMapping {
            val output = target.output
            val width: Int
            val height: Int
            if (output.width.toDouble() / output.height >= coded.width.toDouble() / coded.height) {
                width = coded.width
                height = ClusterVideoGeometry.nearestAligned(coded.width.toDouble() * output.height / output.width, 2, coded.height)
            } else {
                height = coded.height
                width = ClusterVideoGeometry.nearestAligned(coded.height.toDouble() * output.width / output.height, 2, coded.width)
            }
            val left = (coded.width - width) / 2
            val top = (coded.height - height) / 2
            // The crop matches the output's shape only to the nearest even pixel, so the fitted
            // video can stop a pixel or two short of one pair of edges. A Directions area that
            // reaches such an edge is trimmed to the video instead of failing the whole mapping.
            return SecondaryVideoMapping(target, coded, PixelRect(left, top, left + width, top + height), 30,
                trimSafeToVideo = true)
        }

        /** Current qualified alternate AVC format only; caller supplies exact named decoder receipt. */
        fun carPlay(target: SecondaryRenderTarget, coded: PixelSize = CARPLAY_CODED_SIZE): SecondaryVideoMapping {
            return SecondaryVideoMapping(target, coded, coded.bounds, 30)
        }
    }
}
