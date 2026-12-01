package com.openautolink.app.secondary

import android.app.Application
import android.graphics.SurfaceTexture
import android.media.MediaCodecInfo
import android.view.Surface
import com.openautolink.app.cluster.*
import com.openautolink.app.data.ClusterOutputPreferences
import com.openautolink.app.data.SecondaryDisplayPreferences
import com.openautolink.app.transport.aasdk.AasdkClusterVideoOffer
import com.openautolink.app.transport.aasdk.AasdkClusterVideoStream
import com.openautolink.app.transport.aasdk.AasdkSdrConfig
import com.openautolink.app.transport.aasdk.AasdkSecondaryVideoOffer
import com.openautolink.app.transport.aasdk.AasdkSecondaryVideoStreams
import com.openautolink.app.ui.settings.aaResolutionLabel
import com.openautolink.app.video.NalParser
import com.shilapi.xcertplay.airplay.VideoCodec
import com.shilapi.xcertplay.media.VideoDecoderProbe
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE, application = Application::class)
class AaSecondaryResolutionTest {
    /** A wide 3904x1320 driver display with its default Directions area, as measured on a vehicle. */
    private val wide = PixelSize(3904, 1320)
    private val target = SecondaryRenderTarget(SecondaryOutputId("test.wide"), 1, 2, wide, wide.bounds,
        PixelRect(1089, 114, 3307, 1089))

    @Test fun largerFramesGiveTheWidePanelProportionallyMoreSourcePixels() {
        val standard = SecondaryVideoMapping.androidAuto(target)
        assertEquals(PixelSize(1280, 720), standard.codedSize)
        assertEquals(PixelRect(0, 144, 1280, 576), standard.codecCrop) // unchanged 720p mapping
        val quad = SecondaryVideoMapping.androidAuto(target, AaSecondaryResolution.QUAD_HD.codedSize)
        assertEquals(PixelSize(2560, 1440), quad.codedSize)
        assertEquals(PixelRect(0, 287, 2560, 1153), quad.codecCrop)
        assertEquals(quad.codecCrop.top, 1440 - quad.codecCrop.bottom) // centred, as the offer requires
    }

    @Test fun offerAcceptsOnlyTheAdvertisedSizeAndCodecPairs() {
        fun offer(width: Int, height: Int, codec: Int, channel: Int = 19, display: Int = 2) =
            AasdkSecondaryVideoOffer.create(channel, display, 2, cropRight = width, cropBottom = height,
                codedWidth = width, codedHeight = height, codecType = codec)
        assertEquals(3, AasdkSecondaryVideoOffer.create(19, 2, 2).codecType) // defaults stay 720p H.264
        for (size in AaSecondaryResolution.entries) {
            val accepted = offer(size.codedSize.width, size.codedSize.height, size.codecType)
            assertEquals(size.codedSize, PixelSize(accepted.codedWidth, accepted.codedHeight))
        }
        assertThrows(IllegalArgumentException::class.java) { offer(1920, 1080, 3) } // padded H.264 not offered
        assertThrows(IllegalArgumentException::class.java) { offer(1280, 720, 7) }
        assertThrows(IllegalArgumentException::class.java) { offer(1600, 900, 7) }

        // A 720p crop inside a larger frame is not centred, so it is rejected.
        assertThrows(IllegalArgumentException::class.java) {
            AasdkSecondaryVideoOffer.create(19, 2, 2, cropTop = 144, cropRight = 1280, cropBottom = 576,
                codedWidth = 2560, codedHeight = 1440, codecType = 7)
        }
    }

    @Test fun modernChannelThreeSelectsItsHevcOfferWithoutChangingTheLegacyAvcConsumer() {
        val qualified = requireNotNull(ClusterDisplayProfiles.qualify(
            ClusterVehicleIdentity("aegean_orange", 32, "VCUSR5-163", 239),
            listOf(ClusterDisplayBinding(ClusterVehicleRole.DRIVER_CLUSTER, 7)),
            ClusterHostGeometry(7, PixelSize(2000, 810), PixelRect(0, 135, 2000, 810), PixelRect(0, 135, 2000, 810)),
        ))
        val legacy = AasdkClusterVideoOffer.fromMapping(ClusterVideoGeometry.androidAuto(qualified))
        val before = AasdkSdrConfig(clusterOffer = legacy)
        val fallback = before.frozenSecondaryOffers().single()
        assertEquals(listOf(3, 1, 1280, 720, 3),
            listOf(fallback.channelId, fallback.protocolDisplayId, fallback.codedWidth, fallback.codedHeight, fallback.codecType))
        val legacyStream = AasdkClusterVideoStream()
        val legacyOwner = legacyStream.begin(legacy)
        legacyStream.onState(legacyOwner, 1, 7, 0, 11, true)
        assertNull(legacyStream.selection.value)
        legacyStream.onState(legacyOwner, 2, 3, 0, 12, true)
        assertEquals(12, legacyStream.selection.value?.mediaSessionId)

        val modern = AasdkSecondaryVideoOffer.create(3, 1, 2, cropRight = 1920, cropBottom = 1080,
            codedWidth = 1920, codedHeight = 1080, codecType = 7)
        val after = before.withSecondaryOffers(listOf(modern))
        assertNull(after.clusterOffer)
        assertSame(modern, after.frozenSecondaryOffers().single())
        val modernStream = AasdkSecondaryVideoStreams(after.frozenSecondaryOffers())
        val modernOwner = modernStream.begin()
        modernStream.onState(modernOwner, 3, 1, 3, 0, 21, true)
        assertTrue(modernStream.selections.value.isEmpty())
        modernStream.onState(modernOwner, 3, 2, 7, 0, 22, true)
        assertSame(modern, modernStream.selections.value.getValue(3).offer)
    }

    @Test fun stretchIsDisplayWidthOverTheUsableBandOfEachSize() {
        assertEquals(3.05, AaSecondaryResolution.HD.stretchFor(wide), 0.005)
        assertEquals(2.03, AaSecondaryResolution.FULL_HD.stretchFor(wide), 0.005)
        assertEquals(1.525, AaSecondaryResolution.QUAD_HD.stretchFor(wide), 0.005)
        assertEquals(1.017, AaSecondaryResolution.ULTRA_HD.stretchFor(wide), 0.005)
        // A display taller than 16:9 is limited by the frame's height instead of its width.
        assertEquals(2.0, AaSecondaryResolution.HD.stretchFor(PixelSize(1920, 1440)), 0.005)
        assertEquals("1440p · H.265 (1.5x)", aaResolutionLabel(AaSecondaryResolution.QUAD_HD, wide))
        assertEquals("4K · H.265 (1.0x)", aaResolutionLabel(AaSecondaryResolution.ULTRA_HD, wide))
        assertEquals("720p · H.264", aaResolutionLabel(AaSecondaryResolution.HD, null))
    }

    @Test fun missingDecodersStepDownAndEndAt720p() {
        val hevcTo1440 = VideoDecoderProbe { request ->
            if (request.codec == VideoCodec.H265 && request.height <= 1440) "test.hevc" else null
        }
        assertEquals(AaSecondaryVideoSelection(AaSecondaryResolution.QUAD_HD, "test.hevc"), AaSecondaryResolution.ULTRA_HD.select(hevcTo1440))
        assertEquals(AaSecondaryVideoSelection(AaSecondaryResolution.FULL_HD, "test.hevc"), AaSecondaryResolution.FULL_HD.select(hevcTo1440))
        assertEquals(AaSecondaryVideoSelection(AaSecondaryResolution.HD, null), AaSecondaryResolution.ULTRA_HD.select { null })
        assertEquals(AaSecondaryVideoSelection(AaSecondaryResolution.HD, null), AaSecondaryResolution.ULTRA_HD.select { error("probe failure") })
        // 720p never needs the H.265 probe.
        assertEquals(AaSecondaryVideoSelection(AaSecondaryResolution.HD, null), AaSecondaryResolution.HD.select { error("unused") })
    }

    @Test fun densityGrowsWithTheFrameSoTheInterfaceKeepsItsSize() {
        assertEquals(listOf(149, 223, 298, 447), AaSecondaryResolution.entries.map { it.density(149) })
        assertEquals(1000, AaSecondaryResolution.ULTRA_HD.density(400)) // wire limit
    }

    @Test fun savedSizeIsOptionalPerOutputAndUnknownValuesFailClosed() {
        val legacy = ClusterOutputPreferences(ClusterOutputSelection(), null)
        val id = SecondaryOutputId("a")
        fun raw(value: String? = null) = """{"version":1,"revision":0,"outputs":{"a":{"enabled":true,"aaRole":"AUXILIARY","androidAuto":false,"carPlay":false,"layout":null${value?.let { ",\"aaResolution\":$it" } ?: ""}}}}"""
        // Absent remains unset on disk and prefers 1080p at runtime.
        val absent = SecondaryDisplayPreferences.read(raw(), legacy)
        assertNull(absent.error)
        assertNull(absent.outputs.getValue(id).aaResolution)
        assertEquals(AaSecondaryResolution.FULL_HD, AaSecondaryResolution.requested(absent.outputs.getValue(id).aaResolution))
        assertEquals(raw(), SecondaryDisplayPreferences.encode(absent))
        for (size in AaSecondaryResolution.entries) {
            val saved = SecondaryDisplayPreferences.read(raw("\"${size.name}\""), legacy)
            assertEquals(size, saved.outputs.getValue(id).aaResolution)
            assertEquals(size, AaSecondaryResolution.requested(saved.outputs.getValue(id).aaResolution))
            assertEquals(raw("\"${size.name}\""), SecondaryDisplayPreferences.encode(saved))
        }
        for (value in listOf("\"1440p\"", "\"\"", "7", "{}"))
            assertNotNull("accepted $value", SecondaryDisplayPreferences.read(raw(value), legacy).error)
    }

    @Test fun inBandParameterSetsConfigureTheNamedHevcDecoderAtTheAdvertisedSize() {
        withHevcBridge { bridge, lease, configured, submitted ->
            val stream = bridge.beginStream(lease, Any()) { true }!!
            assertFalse(bridge.annexB(lease, stream, idr, 0))
            assertFalse(bridge.annexB(lease, stream, parameterSets(1920, 1080), 0))
            assertTrue(bridge.annexB(lease, stream, parameterSets(2560, 1440) + idr, 1))
            val config = configured.get(3, TimeUnit.SECONDS)
            assertEquals("test.hevc", config.decoderName)
            assertEquals(VideoCodec.H265, config.codec)
            assertEquals(PixelSize(2560, 1440), config.decoderCodedSize)
            assertEquals(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain, config.profile)
            assertEquals(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5, config.level)
            assertTrue(submitted.get(3, TimeUnit.SECONDS).keyframe)
            assertEquals(1L, bridge.status.value.configurations)
        }
    }

    @Test fun splitHevcSetsAreRetainedOnlyWithinTheCurrentStream() {
        withHevcBridge { bridge, lease, configured, submitted ->
            val old = bridge.beginStream(lease, Any()) { true }!!
            val sps = sps(2560, 1440)
            bridge.annexB(lease, old, vps + sps, 0)
            assertFalse(configured.isDone)
            val stream = bridge.beginStream(lease, Any()) { true }!!
            assertFalse(bridge.annexB(lease, old, vps + sps + pps + idr, 1))
            bridge.annexB(lease, stream, pps, 2)
            assertFalse(bridge.annexB(lease, stream, idr, 3))
            assertEquals(0L, bridge.status.value.configurations)
            bridge.annexB(lease, stream, vps, 4)
            assertEquals(0L, bridge.status.value.configurations)
            assertTrue(bridge.annexB(lease, stream, sps, 5))
            assertTrue(bridge.annexB(lease, stream, idr, 6))
            assertArrayEquals(vps + sps + pps, configured.get(3, TimeUnit.SECONDS).sps)
            assertEquals(6L, submitted.get(3, TimeUnit.SECONDS).presentationTimeUs)
        }
    }

    @Test fun hevcSpsMustDescribeTheAdvertisedVisibleCanvasRatherThanJustFitTheBufferBound() {
        withHevcBridge { bridge, lease, configured, submitted ->
            val stream = bridge.beginStream(lease, Any()) { true }!!
            assertFalse(bridge.annexB(lease, stream, vps + sps(2560, 1456) + pps + idr, 0))
            assertFalse(bridge.annexB(lease, stream, vps + sps(2560, 1440, bottomCrop = 8) + pps + idr, 1))
            assertEquals(0L, bridge.status.value.configurations)
            assertTrue(bridge.annexB(lease, stream, vps + sps(2560, 1456, bottomCrop = 8) + pps + idr, 2))
            assertEquals(PixelSize(2560, 1456), configured.get(3, TimeUnit.SECONDS).decoderCodedSize)
            assertEquals(2L, submitted.get(3, TimeUnit.SECONDS).presentationTimeUs)
            assertFalse(bridge.annexB(lease, stream, sps(2560, 1456) + idr, 3))
            assertEquals(1L, bridge.status.value.received)
        }
    }

    @Test fun rejectsAmbiguousOrMalformedHevcStartupBeforeConfiguring() {
        withHevcBridge { bridge, lease, configured, submitted ->
            val stream = bridge.beginStream(lease, Any()) { true }!!
            val sets = parameterSets(2560, 1440)
            // A second conflicting SPS or a truncated NAL later in the AU must not install
            // the earlier apparently good configuration as a side effect of rejecting the AU.
            assertFalse(bridge.annexB(lease, stream, sets + sps(1920, 1080) + idr, 0))
            assertFalse(bridge.annexB(lease, stream, sets + start + byteArrayOf(0x26), 1))
            assertFalse(bridge.annexB(lease, stream, idr, 2))
            assertEquals(0L, bridge.status.value.configurations)
            assertTrue(bridge.annexB(lease, stream, sets + idr, 3))
            assertArrayEquals(sets, configured.get(3, TimeUnit.SECONDS).sps)
            assertEquals(3L, submitted.get(3, TimeUnit.SECONDS).presentationTimeUs)
        }
    }

    private fun withHevcBridge(test: (ClusterProjectionOutput, ClusterOutputLease,
        CompletableFuture<ClusterCodecConfig>, CompletableFuture<ClusterEncodedFrame>) -> Unit) {
        val mapping = SecondaryVideoMapping.androidAuto(target, AaSecondaryResolution.QUAD_HD.codedSize)
        val configured = CompletableFuture<ClusterCodecConfig>()
        val submitted = CompletableFuture<ClusterEncodedFrame>()
        val driver = object : ClusterRenderDriver {
            override fun configure(config: ClusterCodecConfig) { configured.complete(config) }
            override fun submit(frame: ClusterEncodedFrame): Boolean { submitted.complete(frame); return true }
            override fun poll() = ClusterRenderProgress(0, 0)
            override fun stopDecoder() = Unit
            override fun clearOutput() = Unit
            override fun detach() = true
        }
        val bridge = ClusterProjectionOutput(mapping, ClusterRenderDriverFactory { _, _ -> driver }, "test.avc")
        bridge.aaHevcDecoderName = "test.hevc"
        val lease = ClusterOutputLease(1, 1)
        assertTrue(bridge.bindLease(lease))
        val texture = SurfaceTexture(0); val surface = Surface(texture)
        try {
            assertTrue(bridge.attach(lease, surface, target).get(3, TimeUnit.SECONDS))
            test(bridge, lease, configured, submitted)
        } finally {
            try { assertTrue(bridge.retire(lease).get(3, TimeUnit.SECONDS)) }
            finally { surface.release(); texture.release() }
        }
    }

    private val start = byteArrayOf(0, 0, 0, 1)
    private val vps = start + byteArrayOf(0x40, 1, 0x0c)
    private val pps = start + byteArrayOf(0x44, 1, 0x55)
    private val idr = start + byteArrayOf(0x26, 1, 0x55)
    private fun parameterSets(width: Int, height: Int): ByteArray = vps + sps(width, height) + pps

    /** SPS prefix through conformance window and bit depths, followed by a stop bit. */
    private fun sps(width: Int, height: Int, bottomCrop: Int = 0): ByteArray {
        val bits = StringBuilder()
        fun u(value: Int, count: Int) { for (i in count - 1 downTo 0) bits.append((value shr i) and 1) }
        fun ue(value: Int) {
            val code = value + 1
            val length = 32 - Integer.numberOfLeadingZeros(code)
            repeat(length - 1) { bits.append('0') }
            u(code, length)
        }
        u(0, 4); u(0, 3); u(1, 1)                        // vps id, max_sub_layers_minus1, nesting
        u(1, 8)                                          // profile space/tier/idc = Main
        repeat(32 + 48) { bits.append('1') }             // compatibility + constraint flags (no zero runs)
        u(150, 8)                                        // general_level_idc
        ue(0); ue(1); ue(width); ue(height)              // sps id, chroma 4:2:0, picture size
        u(if (bottomCrop == 0) 0 else 1, 1)
        if (bottomCrop != 0) { ue(0); ue(0); ue(0); ue(bottomCrop) }
        ue(0); ue(0)                                     // 8-bit luma/chroma
        bits.append('1')
        while (bits.length % 8 != 0) bits.append('0')
        val sps = byteArrayOf(0x42, 1) + ByteArray(bits.length / 8) { bits.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
        return (start + sps).also { assertEquals(width to height, NalParser.parseH265SpsResolution(it)) }
    }
}
