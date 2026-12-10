package com.openautolink.carplaylab.media

import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.view.Surface
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList
import java.util.concurrent.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[32],manifest=Config.NONE)
class CarPlayReceiverMediaControlTest {
    private fun field(target: Any,name: String)=target.javaClass.getDeclaredField(name).apply { isAccessible=true }
    private fun receiver(wired: Boolean = true, onStatus: (String) -> Unit = {}): ProjectionReceiver {
        val caps=MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,1280,720))
            .setIsEncoder(false).setColorFormats(intArrayOf(2130708361))
            .setProfileLevels(arrayOf(MediaCodecInfo.CodecProfileLevel().apply { profile=MediaCodecInfo.CodecProfileLevel.AVCProfileHigh;level=MediaCodecInfo.CodecProfileLevel.AVCLevel52 })).build()
        ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName("media.avc").setIsEncoder(false).setCapabilities(caps).build())
        val surface=mock(Surface::class.java); `when`(surface.isValid).thenReturn(true)
        val app=RuntimeEnvironment.getApplication(); java.io.File(app.noBackupFilesDir,"pairing-probe").deleteRecursively()
        return ProjectionReceiver(app,"02:00:00:00:00:01",surface,mock(MfiAuthenticator::class.java),wired=wired,onStatus=onStatus)
    }
    private fun admit(receiver: ProjectionReceiver,session: AirPlaySession) {
        `when`(session.controlAuthenticated).thenReturn(true); `when`(session.encryptedEventReady).thenReturn(true)
        (field(receiver,"sessions").get(receiver) as MutableSet<AirPlaySession>).add(session)
        field(receiver,"active").set(receiver,session);field(receiver,"runtimeOwner").set(receiver,session);field(receiver,"runtimeReady").set(receiver,true)
    }
    private fun command(receiver: ProjectionReceiver,session: AirPlaySession,index: Int): Boolean {
        val method=receiver.javaClass.methods.find { it.name=="mediaCommand" }
        assertNotNull("authenticated exact-session media transport must be exposed to host",method)
        return method!!.invoke(receiver,session,index) as Boolean
    }
    @Test fun renderedProjectionProofRequiresTheExactAuthenticatedMediaOwner() {
        val receiver = receiver(wired = false)
        val engine = field(receiver, "engine").get(receiver) as com.shilapi.xcertplay.airplay.CarPlayMediaEngine
        val sink = field(receiver, "sink").get(receiver)
        val session = mock(AirPlaySession::class.java)
        @Suppress("UNCHECKED_CAST")
        val owner = field(engine, "owner").get(engine) as java.util.concurrent.atomic.AtomicReference<AirPlaySession?>
        try {
            admit(receiver, session)
            field(receiver, "runtimeReady").set(receiver, false)
            `when`(session.sharedSecret).thenReturn(ByteArray(32))
            `when`(session.acceptsScreenStream(110)).thenReturn(true)
            assertNotNull(engine.onScreen(session, 110, mapOf("streamConnectionID" to 1L)))
            assertNull(receiver.renderedWirelessProjectionOwner())
            @Suppress("UNCHECKED_CAST")
            val callback = field(sink, "diagnostic").get(sink) as (String) -> Unit
            callback("first frame rendered")
            `when`(session.controlAuthenticated).thenReturn(false)
            assertNull(receiver.renderedWirelessProjectionOwner())
            `when`(session.controlAuthenticated).thenReturn(true)
            assertSame(session, receiver.renderedWirelessProjectionOwner())
            assertNull(receiver.renderedWirelessProjectionOwner(requireAccessoryReady = true))
            field(receiver, "runtimeReady").set(receiver, true)
            assertSame(session, receiver.renderedWirelessProjectionOwner(requireAccessoryReady = true))
            owner.set(mock(AirPlaySession::class.java))
            assertNull(receiver.renderedWirelessProjectionOwner())
            owner.set(session)
            receiver.revokePendingAdmission()
            assertNull(receiver.renderedWirelessProjectionOwner())
        } finally { engine.onTeardown(session, 110); receiver.close(); assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun deadlineProofDoesNotSurvivePrimaryReplacementOrTeardownOnTheSameSession() {
        val receiver = receiver(wired = false)
        val engine = field(receiver, "engine").get(receiver) as com.shilapi.xcertplay.airplay.CarPlayMediaEngine
        val sink = field(receiver, "sink").get(receiver)
        val session = spy(AirPlaySession(java.net.Socket(),
            com.shilapi.xcertplay.airplay.AirPlayConfig("test", "test", "test", "950.7.1",
                com.shilapi.xcertplay.airplay.AirPlayDisplayConfig(800, 480)),
            com.shilapi.xcertplay.airplay.AirPlayIdentity.generate(), com.shilapi.xcertplay.airplay.PairingStore(), null,
            object : com.shilapi.xcertplay.airplay.AirPlaySessionListener {}, engine))
        @Suppress("UNCHECKED_CAST")
        fun diagnostic() = field(sink, "diagnostic").get(sink) as (String) -> Unit
        try {
            doReturn(true).`when`(session).controlAuthenticated
            doReturn(ByteArray(32)).`when`(session).sharedSecret
            (field(receiver, "sessions").get(receiver) as MutableSet<AirPlaySession>).add(session)
            field(receiver, "active").set(receiver, session)
            assertNotNull(engine.onScreen(session, 110, mapOf("streamConnectionID" to 1L)))
            val first = diagnostic()
            first("first frame rendered")
            assertSame("current authenticated primary stream is qualified", session, receiver.renderedWirelessProjectionOwner())
            assertNotNull(engine.onScreen(session, 110, mapOf("streamConnectionID" to 2L)))
            first("first frame rendered")
            assertNull("old render cannot qualify an unrendered replacement", receiver.renderedWirelessProjectionOwner())
            diagnostic()("first frame rendered")
            assertSame(session, receiver.renderedWirelessProjectionOwner())
            engine.onTeardown(session, 110)
            assertFalse("explicit primary TEARDOWN leaves AirPlay control open", session.isClosed)
            assertNull("primary TEARDOWN revokes the deadline exemption", receiver.renderedWirelessProjectionOwner())
        } finally { session.close(); receiver.close(); assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun commandUsesBoundedInputWorkerAndExactAuthenticatedSession() {
        val receiver=receiver();val session=mock(AirPlaySession::class.java);val sent=CountDownLatch(1)
        admit(receiver,session)
        `when`(session.sendMedia(org.mockito.ArgumentMatchers.eq(2),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))).thenAnswer { assertEquals("lab-media-input",Thread.currentThread().name);sent.countDown();true }
        try {
            assertTrue(command(receiver,session,2));assertTrue(sent.await(3,TimeUnit.SECONDS))
            assertFalse(command(receiver,mock(AirPlaySession::class.java),2))
            assertFalse(command(receiver,session,7))
        } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    /** Grants MEDIA focus through a real stream start and returns its request for focus changes. */
    private fun holdMediaFocus(sink: com.shilapi.xcertplay.media.AndroidMediaSink): android.media.AudioFocusRequest {
        org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java))
            .setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        sink.onAudioStarted(com.shilapi.xcertplay.airplay.AudioStreamId(100,"media"),
            requireNotNull(com.shilapi.xcertplay.media.AudioOutputSupport.negotiate(0x4000L,100,"media")),0)
        assertTrue(sink.holdsMediaFocus())
        return field(sink,"focus").get(sink) as android.media.AudioFocusRequest
    }
    private fun focusChange(request: android.media.AudioFocusRequest, change: Int) =
        (android.media.AudioFocusRequest::class.java.getDeclaredMethod("getOnAudioFocusChangeListener").invoke(request)
            as android.media.AudioManager.OnAudioFocusChangeListener).onAudioFocusChange(change)
    private fun pauses(session: AirPlaySession) =
        mockingDetails(session).invocations.count { it.method.name=="sendMedia" && it.arguments[0]==2 }
    @Test fun vehicleSourceReleaseRevokesPlayAuthorityWithoutCommandingThePhone() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val input=field(receiver,"input").get(receiver) as ExecutorService
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        val epoch=field(receiver,"mediaPlayEpoch").get(receiver) as java.util.concurrent.atomic.AtomicLong
        try {
            holdMediaFocus(sink)
            val playEpoch=epoch.get(); val resumeEpoch=sink.phoneResumeGeneration()
            assertTrue(receiver.releaseMediaOutput(session))
            input.submit {}.get(3,TimeUnit.SECONDS); statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue("an in-flight Play cannot survive the source switch",epoch.get()>playEpoch)
            assertTrue("pending phone-resume authority is revoked",sink.phoneResumeGeneration()>resumeEpoch)
            verify(session,never()).sendMedia(org.mockito.ArgumentMatchers.anyInt(),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
            verify(session,never()).sendMedia(org.mockito.ArgumentMatchers.anyInt())
            assertTrue(lines.contains("media stage=media-control index=2 outcome=withheld reason=car-bluetooth-media"))
            assertTrue("the phone still plays through OAL",receiver.mediaReleaseActive(session))
            assertFalse("only the exact authenticated media owner",receiver.releaseMediaOutput(mock(AirPlaySession::class.java)))
        } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun sessionStartReleaseBeforeAnyMediaFocusKeepsThePhonePlayingSoItsStreamStarts() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val input=field(receiver,"input").get(receiver) as ExecutorService
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        try {
            // CarMediaService switches sources as CarPlay connects, before the phone's first stream
            // has asked for focus. Not holding focus yet is not another source holding the speakers.
            assertTrue(receiver.releaseMediaOutput(session))
            input.submit {}.get(3,TimeUnit.SECONDS)
            assertEquals("the phone must not be paused before its audio starts",0,pauses(session))
            val request=holdMediaFocus(sink)
            assertFalse("the stream's own grant ends the release",receiver.mediaReleaseActive(session))
            focusChange(request,android.media.AudioManager.AUDIOFOCUS_LOSS)
            input.submit {}.get(3,TimeUnit.SECONDS); statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertEquals("a later ordinary loss keeps today's behavior",0,pauses(session))
            assertFalse(lines.any { it.startsWith("media stage=media-release-policy") })
        } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun releaseAfterAnotherSourceTookTheSpeakersKeepsThePause() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        val epoch=field(receiver,"mediaPlayEpoch").get(receiver) as java.util.concurrent.atomic.AtomicLong
        try {
            // A native app took the speakers before CarMediaService sent its STOP: no later loss will come.
            focusChange(holdMediaFocus(sink),android.media.AudioManager.AUDIOFOCUS_LOSS)
            val before=epoch.get()
            assertFalse("the phone would play unheard",receiver.releaseMediaOutput(session))
            statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertEquals("a refused release revokes nothing; the caller's Pause does",before,epoch.get())
            assertFalse(receiver.mediaReleaseActive(session))
            assertTrue(lines.contains("media stage=media-release-policy reason=focus-lost-or-denied action=pause"))
        } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun deniedStreamFocusAfterAReleaseSendsTheWithheldPause() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val input=field(receiver,"input").get(receiver) as ExecutorService
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        val shadow=org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java))
        try {
            assertTrue(receiver.releaseMediaOutput(session))
            // The new source keeps the speakers: the phone's stream is denied focus.
            shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            sink.onAudioStarted(com.shilapi.xcertplay.airplay.AudioStreamId(100,"media"),
                requireNotNull(com.shilapi.xcertplay.media.AudioOutputSupport.negotiate(0x4000L,100,"media")),0)
            input.submit {}.get(3,TimeUnit.SECONDS); statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue(sink.lostMediaFocus())
            assertEquals(1,pauses(session))
            assertTrue(lines.contains("media stage=media-release-policy reason=audio-focus-loss action=pause"))
        } finally {
            shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            receiver.close();assertTrue(receiver.awaitClosed(3000))
        }
    }
    @Test fun permanentFocusLossAfterAReleaseSendsTheWithheldPause() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val input=field(receiver,"input").get(receiver) as ExecutorService
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        try {
            val request=holdMediaFocus(sink)
            assertTrue(receiver.releaseMediaOutput(session))
            focusChange(request,android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            input.submit {}.get(3,TimeUnit.SECONDS)
            assertEquals("a transient interruption is not a takeover",0,pauses(session))
            assertTrue(receiver.mediaReleaseActive(session))
            focusChange(request,android.media.AudioManager.AUDIOFOCUS_GAIN)
            // The radio or another app takes the speakers: the phone must not keep playing unheard.
            focusChange(request,android.media.AudioManager.AUDIOFOCUS_LOSS)
            input.submit {}.get(3,TimeUnit.SECONDS); statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertEquals(1,pauses(session))
            assertFalse(receiver.mediaReleaseActive(session))
            assertTrue(lines.contains("media stage=media-release-policy reason=audio-focus-loss action=pause"))
        } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun aLaterCommandEndsTheReleaseSoAFocusLossSendsNoExtraPause() {
        val receiver=receiver(); val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val input=field(receiver,"input").get(receiver) as ExecutorService
        try {
            holdMediaFocus(sink)
            assertTrue(receiver.releaseMediaOutput(session))
            assertTrue(command(receiver,session,1)); input.submit {}.get(3,TimeUnit.SECONDS)
            assertFalse("PLAY ends the release",receiver.mediaReleaseActive(session))
            val replayed=field(sink,"focus").get(sink) as android.media.AudioFocusRequest
            assertTrue("user PLAY re-granted MEDIA focus",sink.holdsMediaFocus())
            focusChange(replayed,android.media.AudioManager.AUDIOFOCUS_LOSS)
            input.submit {}.get(3,TimeUnit.SECONDS)
            assertEquals("an ordinary loss after PLAY keeps today's behavior",0,pauses(session))
        } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun userPlayTransportWaitsForFocusGrantInsteadOfOverridingCallDenial() {
        val receiver=receiver();val session=mock(AirPlaySession::class.java);admit(receiver,session)
        val manager=RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java)
        val input=field(receiver,"input").get(receiver) as ExecutorService
        try {
            org.robolectric.Shadows.shadowOf(manager).setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            assertTrue(command(receiver,session,1));input.submit {}.get(3,TimeUnit.SECONDS)
            verify(session,never()).sendMedia(org.mockito.ArgumentMatchers.eq(1),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
            org.robolectric.Shadows.shadowOf(manager).setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            assertTrue(command(receiver,session,1));input.submit {}.get(3,TimeUnit.SECONDS)
            verify(session).sendMedia(org.mockito.ArgumentMatchers.eq(1),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
        } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun liveAssistantPlayForwardsTransportWithoutClaimingMediaGrant() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java);admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val input=field(receiver,"input").get(receiver) as ExecutorService
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        val manager=RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java)
        val shadow=org.robolectric.Shadows.shadowOf(manager)
        try {
            shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            sink.onAudioStarted(com.shilapi.xcertplay.airplay.AudioStreamId(100,"speechrecognition"),
                requireNotNull(com.shilapi.xcertplay.media.AudioOutputSupport.negotiate(0x4000L,100,"speechrecognition")),0)
            val assistant=shadow.lastAudioFocusRequest
            shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            `when`(session.sendMedia(org.mockito.ArgumentMatchers.eq(1),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))).thenReturn(true)
            assertTrue(command(receiver,session,1));input.submit {}.get(3,TimeUnit.SECONDS)
            statuses.submit {}.get(3,TimeUnit.SECONDS)
            verify(session).sendMedia(org.mockito.ArgumentMatchers.eq(1),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
            assertSame("no conflicting media request",assistant,shadow.lastAudioFocusRequest)
            assertTrue(lines.contains("media stage=media-play-disposition result=deferred transport=permitted output=withheld"))
            assertFalse(lines.contains("media stage=media-focus-recovery reason=user-play result=permitted"))
        } finally {
            shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            receiver.close();assertTrue(receiver.awaitClosed(3000))
        }
    }
    @Test fun pendingPlayCannotSurviveStopReplacementOrRevocation() {
        listOf("stop","replacement","revoke").forEach { cancellation ->
            val receiver=receiver();val session=mock(AirPlaySession::class.java);admit(receiver,session)
            val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
            val input=field(receiver,"input").get(receiver) as ExecutorService
            val shadow=org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java))
            fun start(kind: String): com.shilapi.xcertplay.airplay.AudioStreamId {
                val id=com.shilapi.xcertplay.airplay.AudioStreamId(100,kind)
                sink.onAudioStarted(id,requireNotNull(com.shilapi.xcertplay.media.AudioOutputSupport.negotiate(0x4000L,100,kind)),0)
                return id
            }
            try {
                shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                sink.onAudioStopped(start("media"))
                shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                val assistant=start("speechrecognition")
                val last=shadow.lastAudioFocusRequest
                assertTrue(command(receiver,session,1));input.submit {}.get(3,TimeUnit.SECONDS)
                verify(session).sendMedia(org.mockito.ArgumentMatchers.eq(1),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
                when(cancellation) {
                    "stop" -> { assertTrue(command(receiver,session,2));input.submit {}.get(3,TimeUnit.SECONDS);verify(session).sendMedia(org.mockito.ArgumentMatchers.eq(2),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true })) }
                    "replacement" -> admit(receiver,mock(AirPlaySession::class.java))
                    "revoke" -> receiver.revokePendingAdmission()
                }
                sink.onAudioStopped(assistant)
                start("media")
                assertSame("$cancellation must cancel old-session pending permission",last,shadow.lastAudioFocusRequest)
            } finally { receiver.close();assertTrue(receiver.awaitClosed(3000)) }
        }
    }
    @Test fun stopIngressCancelsPendingAndEarlierQueuedPlayBeforeWorkerDrain() {
        val receiver=receiver();val session=mock(AirPlaySession::class.java);admit(receiver,session)
        val sink=field(receiver,"sink").get(receiver) as com.shilapi.xcertplay.media.AndroidMediaSink
        val input=field(receiver,"input").get(receiver) as ExecutorService
        val shadow=org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java))
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        fun start(kind: String): com.shilapi.xcertplay.airplay.AudioStreamId {
            val id=com.shilapi.xcertplay.airplay.AudioStreamId(100,kind)
            sink.onAudioStarted(id,requireNotNull(com.shilapi.xcertplay.media.AudioOutputSupport.negotiate(0x4000L,100,kind)),0)
            return id
        }
        try {
            shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            sink.onAudioStopped(start("media"))
            shadow.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            val assistant=start("speechrecognition");val last=shadow.lastAudioFocusRequest
            assertTrue(command(receiver,session,1));input.submit {}.get(3,TimeUnit.SECONDS)
            input.execute { entered.countDown();release.await() };assertTrue(entered.await(3,TimeUnit.SECONDS))
            assertTrue(command(receiver,session,1))
            assertTrue(command(receiver,session,2))
            sink.onAudioStopped(assistant);start("media")
            assertSame("STOP must cancel before its HID worker can drain",last,shadow.lastAudioFocusRequest)
            release.countDown();input.submit {}.get(3,TimeUnit.SECONDS)
            verify(session,times(1)).sendMedia(org.mockito.ArgumentMatchers.eq(1),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
            verify(session).sendMedia(org.mockito.ArgumentMatchers.eq(2),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
            assertSame("earlier queued PLAY cannot rearm intent after STOP",last,shadow.lastAudioFocusRequest)
        } finally { release.countDown();receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun queuedCommandCannotReachReplacedOwner() {
        val receiver=receiver();val session=mock(AirPlaySession::class.java);admit(receiver,session)
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val input=field(receiver,"input").get(receiver) as ExecutorService
        input.execute { entered.countDown();release.await() }
        try {
            assertTrue(entered.await(3,TimeUnit.SECONDS));assertTrue(command(receiver,session,2))
            admit(receiver,mock(AirPlaySession::class.java));release.countDown()
            input.submit {}.get(3,TimeUnit.SECONDS)
            verify(session,never()).sendMedia(anyInt(),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
        } finally { release.countDown();receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun diagnosticsAreFiniteBoundedDedupedNonblockingAndExactOwnerFenced() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val statuses=field(receiver,"statuses").get(receiver) as ThreadPoolExecutor
        val release=CountDownLatch(1); val entered=CountDownLatch(1)
        val receipt="media stage=media-command-ingress command=STOP controller=car-service sequence=1 elapsedMs=10"
        try {
            val method=receiver.javaClass.methods.find { it.name=="audioDiagnostic" && it.parameterCount==2 }
            assertNotNull("exact-session bounded diagnostic ingress seam is missing",method)
            fun offer(message: String)=method!!.invoke(receiver,session,message) as Boolean
            statuses.submit {}.get(3,TimeUnit.SECONDS)
            statuses.execute { entered.countDown();release.await() }
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            assertTrue(offer(receipt))
            assertFalse("diagnostic dedupe cannot amplify STOP storms",offer(receipt))
            assertFalse(offer(receipt+" package=private"))
            assertFalse(offer(receipt.replace("car-service","private")))
            admit(receiver,mock(AirPlaySession::class.java))
            release.countDown(); statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertFalse("retired diagnostic must not adopt replacement owner",lines.contains(receipt))
            assertFalse(offer(receipt))
            admit(receiver,session)
            val next=receipt.replace("STOP","PLAY")
            assertTrue(offer(next)); statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue(lines.contains(next))
            val bt="carplay-bt event=hfp-voice state=started previous=unknown scope=device owner=unknown"
            assertTrue(offer(bt)); statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue(lines.contains(bt))
            val blocked=CountDownLatch(1); val unblock=CountDownLatch(1); val drained=CountDownLatch(1)
            try {
                statuses.execute { blocked.countDown();unblock.await() }
                assertTrue(blocked.await(3,TimeUnit.SECONDS))
                repeat(64) { index -> statuses.execute { if (index==63) drained.countDown() } }
                val overflow=receipt.replace("STOP","PREVIOUS")
                assertFalse("status rejection is truthful and cannot call consumer synchronously",offer(overflow))
                assertFalse(lines.contains(overflow))
                unblock.countDown(); assertTrue(drained.await(3,TimeUnit.SECONDS))
                assertTrue("rejected diagnostic must be retryable after queue drain",offer(overflow))
                statuses.submit {}.get(3,TimeUnit.SECONDS)
                assertTrue(lines.contains(overflow))
                assertTrue(lines.contains("media stage=status-queue drops=1"))
            } finally { unblock.countDown() }
        } finally { release.countDown();receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun distinctRapidStopsSurviveStatusExportUntilFiniteRateCap() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val stops=(1..32).map { "media stage=media-command-ingress command=STOP controller=car-service sequence=$it elapsedMs=10" }
        try {
            statuses.submit {}.get(3,TimeUnit.SECONDS)
            statuses.execute { entered.countDown();release.await() }; assertTrue(entered.await(3,TimeUnit.SECONDS))
            val accepted=stops.map { receiver.audioDiagnostic(session,it) }
            assertEquals("each distinct native callback provenance must be admitted",List(32) { true },accepted)
            assertFalse("one owner cannot flood beyond finite per-second budget",receiver.audioDiagnostic(session,stops.last().replace("sequence=32","sequence=33")))
            release.countDown();statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertEquals("both rapid STOPs and all remaining admitted originals must be exported",stops,lines.filter { it.contains("media-command-ingress") })
        } finally { release.countDown();receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun inputQueueOutcomesAndUserPlayRecoveryReasonAreExportedWithoutChangingControl() {
        val lines=CopyOnWriteArrayList<String>(); val receiver=receiver { lines.add(it) }
        val session=mock(AirPlaySession::class.java); admit(receiver,session)
        val input=field(receiver,"input").get(receiver) as ThreadPoolExecutor
        val statuses=field(receiver,"statuses").get(receiver) as ExecutorService
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        try {
            input.execute { entered.countDown();release.await() }; assertTrue(entered.await(3,TimeUnit.SECONDS))
            val drained=CountDownLatch(1)
            repeat(64) { index -> input.execute { if (index==63) drained.countDown() } }
            assertFalse(receiver.mediaCommand(session,2))
            statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue("full queue must explicitly defer rather than claim delivery",lines.contains("media stage=media-command-queue index=2 outcome=deferred reason=queue-full"))
            release.countDown();assertTrue(drained.await(3,TimeUnit.SECONDS));input.submit {}.get(3,TimeUnit.SECONDS)
            org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.media.AudioManager::class.java))
                .setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            assertTrue(receiver.mediaCommand(session,1));input.submit {}.get(3,TimeUnit.SECONDS)
            statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue(lines.contains("media stage=media-command-queue index=1 outcome=accepted reason=admitted"))
            assertTrue(lines.contains("media stage=media-focus-recovery reason=user-play result=denied"))
            verify(session,never()).sendMedia(org.mockito.ArgumentMatchers.eq(1),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
            assertFalse(receiver.mediaCommand(session,9));statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue(lines.contains("media stage=media-command-queue index=0 outcome=declined reason=invalid-index"))
            val listener=field(receiver,"listener").get(receiver) as com.shilapi.xcertplay.airplay.AirPlaySessionListener
            listener.onCommand(session,"disableBluetooth",emptyMap());statuses.submit {}.get(3,TimeUnit.SECONDS)
            assertTrue(lines.contains("BENCH_DIAG bluetoothHandoff requested=true policy=observe-only handling=unsupported-native-profile-handover"))
        } finally { release.countDown();receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
    @Test fun queuedCommandCannotReachRevokedOwner() {
        val receiver=receiver();val session=mock(AirPlaySession::class.java);admit(receiver,session)
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val input=field(receiver,"input").get(receiver) as ExecutorService
        input.execute { entered.countDown();release.await() }
        try {
            assertTrue(entered.await(3,TimeUnit.SECONDS));assertTrue(command(receiver,session,2))
            receiver.revokePendingAdmission();release.countDown()
            input.submit {}.get(3,TimeUnit.SECONDS)
            verify(session,never()).sendMedia(anyInt(),(org.mockito.ArgumentMatchers.any<() -> Boolean>() ?: { true }))
            assertFalse(command(receiver,session,2))
        } finally { release.countDown();receiver.close();assertTrue(receiver.awaitClosed(3000)) }
    }
}
