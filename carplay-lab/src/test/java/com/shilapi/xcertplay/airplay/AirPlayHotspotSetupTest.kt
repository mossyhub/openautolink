// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.airplay

import com.openautolink.carplaylab.network.CarPlaySocketBinding
import com.openautolink.carplaylab.network.ReceiverPortBindException
import com.openautolink.carplaylab.network.ReceiverPortRole
import com.openautolink.carplaylab.network.ReceiverPorts
import com.openautolink.carplaylab.network.sharedTestPorts
import com.shilapi.xcertplay.media.MicrophoneCapability
import org.junit.Assert.*
import org.junit.Test
import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AirPlayHotspotSetupTest {
    private val local = InetAddress.getByName("127.0.0.1")
    private val peer = InetAddress.getByName("127.0.0.2")

    @Test fun authenticatedSetupAdvertisesLiveEventTimingAndKeepaliveWithoutChangingScreenScope() {
        val auxiliary = List(2) { ServerSocket(0, 2, local) }.let { sockets ->
            try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
        }
        val udp = List(2) { DatagramSocket(InetSocketAddress(local, 0)) }.let { sockets ->
            try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
        }
        withSession(auxiliary, udp) { session, phone, secrets, _ ->
            val command = Wire(phone, secrets.control)
            command.send("SETUP", mapOf("keepAliveLowPower" to true))
            val reply = command.read()
            assertEquals("200", reply.path)
            val ports = BplistCodec.decode(reply.body) as Map<*, *>
            assertEquals(auxiliary.first(), (ports["eventPort"] as Number).toInt())
            assertEquals(udp.first(), (ports["timingPort"] as Number).toInt())
            assertEquals(udp.last(), (ports["keepAlivePort"] as Number).toInt())
            for (port in udp) {
                assertThrows(java.net.BindException::class.java) {
                    DatagramSocket(InetSocketAddress(local, port)).close()
                }
            }
            Socket().use { event ->
                event.soTimeout = 2_000
                event.bind(InetSocketAddress(peer, 0))
                event.connect(InetSocketAddress(local, auxiliary.first()), 2_000)
                val wire = Wire(event, secrets.event)
                wire.send("OPTIONS")
                assertEquals("200", wire.read().path)
                ScreenStream(ByteArray(32), socketBinding = session.socketBinding).use { screen ->
                    assertEquals(auxiliary.last(), screen.listen(object : ScreenStream.Listener {}))
                }
            }
        }
    }

    @Test fun exhaustedEventPortClosesControlAndReleasesEarlierTimingBind() {
        ServerSocket(0, 2, local).use { unrelated ->
            val timing = DatagramSocket(InetSocketAddress(local, 0)).use { it.localPort }
            withSession(listOf(unrelated.localPort), listOf(timing)) { _, phone, secrets, failures ->
                Wire(phone, secrets.control).send("SETUP")
                val failure = checkNotNull(failures.poll(2, TimeUnit.SECONDS))
                assertEquals(ReceiverPortRole.EVENT, failure.role)
                assertEquals(-1, phone.getInputStream().read())
            }
            DatagramSocket(InetSocketAddress(local, timing)).use { assertEquals(timing, it.localPort) }
        }
    }

    @Test fun disabledAudioLeavesExactEventScreenAndDataPortsAvailableWithoutOpeningAudio() {
        exerciseAudioChoice(config().copy(disableAudioOutput = true))
    }

    @Test fun defaultAudioAdvertisesInputAndOutputAndAllocatesExactAudioPorts() {
        exerciseAudioChoice(config())
    }

    @Test fun reportsType130SetupRejectionReplyAndRealTcpAttachmentSeparately() {
        val auxiliary = List(2) { ServerSocket(0, 2, local) }.let { sockets ->
            try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
        }
        val timing = DatagramSocket(InetSocketAddress(local, 0)).use { it.localPort }
        val receipts = ArrayBlockingQueue<String>(16)
        val engine = CarPlayMediaEngine(object : MediaSink {}, onDiagnostic = { _, message ->
            if (Iap2TunnelMilestone.fromReceipt(message) != null) receipts.add(message)
        }).apply { setRuntimeTunnelHandler { _, _ -> true } }
        fun expect(stage: Iap2TunnelMilestone) = assertEquals(stage.receipt, receipts.poll(2, TimeUnit.SECONDS))
        withSession(auxiliary, listOf(timing), media = engine) { _, phone, secrets, _ ->
            val command = Wire(phone, secrets.control)
            command.send("SETUP")
            command.readPlist()
            val request = mapOf("type" to 130, "clientTypeUUID" to "E9459FD0-BCAD-4C45-820F-1E72447EF2F2")
            command.send("SETUP", mapOf("streams" to listOf(request))) // Missing seed: no listener.
            assertEquals(emptyList<Any>(), command.readPlist()["streams"])
            expect(Iap2TunnelMilestone.SETUP_REQUESTED)
            expect(Iap2TunnelMilestone.SETUP_REJECTED)
            command.send("SETUP", mapOf("streams" to listOf(request + ("seed" to 130L))))
            val row = (command.readPlist()["streams"] as List<*>).single() as Map<*, *>
            val port = (row["dataPort"] as Number).toInt()
            expect(Iap2TunnelMilestone.SETUP_REQUESTED)
            expect(Iap2TunnelMilestone.LISTENER_BOUND)
            expect(Iap2TunnelMilestone.SETUP_REPLY_SENT)
            Socket().use { tunnel ->
                tunnel.bind(InetSocketAddress(peer, 0))
                tunnel.connect(InetSocketAddress(local, port), 2_000)
                expect(Iap2TunnelMilestone.TCP_CONNECTED)
                assertTrue("TCP by itself does not qualify iAP2 data or authentication", receipts.isEmpty())
            }
            expect(Iap2TunnelMilestone.TRANSPORT_ENDED)
        }
    }

    @Test fun disabledAudioDeclinesBufferedSetupEvenWhenBufferedAudioIsConfigured() {
        val media = object : AirPlayMediaHandler {
            override fun onBufferedAudio(session: AirPlaySession, stream: Map<String, Any?>): Map<String, Any?> =
                error("Disabled audio reached the buffered media handler")
        }
        val tcp = ServerSocket(0, 2, local).use { listOf(it.localPort) }
        val udp = DatagramSocket(InetSocketAddress(local, 0)).use { listOf(it.localPort) }
        val config = config().copy(disableAudioOutput = true, mainBufferedAudio = true)
        withSession(tcp, udp, config, media) { _, phone, secrets, _ ->
            val command = Wire(phone, secrets.control)
            command.send("SETUP", mapOf("features" to listOf("mainBuffered")))
            assertEquals(listOf("iAPChannel", "viewAreas"), command.readPlist()["enabledFeatures"])
            command.send("SETUP", mapOf("streams" to listOf(mapOf("type" to 103))))
            assertEquals(emptyList<Any>(), command.readPlist()["streams"])
        }
    }

    private fun exerciseAudioChoice(config: AirPlayConfig) {
        val auxiliary = List(3) { ServerSocket(0, 2, local) }.let { sockets ->
            try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
        }
        val udp = List(8) { DatagramSocket(InetSocketAddress(local, 0)) }.let { sockets ->
            try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
        }
        val audioRequests = listOf(
            mapOf("type" to 100, "audioType" to "default", "audioFormat" to 0x40L, "streamConnectionID" to 100L),
            mapOf("type" to 101, "audioType" to "default", "audioFormat" to 0x40L, "streamConnectionID" to 101L),
            mapOf("type" to 102, "audioType" to "media", "audioFormat" to 0x800000L, "streamConnectionID" to 102L),
        )
        val engine = CarPlayMediaEngine(object : MediaSink {
            // Standalone host: accept this fixture's advertised AAC-LC without a platform decoder.
            override fun supportsAudio(format: AudioFormat) = format.codec in setOf(AudioCodecKind.LPCM, AudioCodecKind.AAC_LC)
        }).apply { setRuntimeTunnelHandler { _, _ -> true } }
        val audioDispatches = AtomicInteger()
        val media = object : AirPlayMediaHandler by engine {
            override fun onAudio(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Map<String, Any?>? {
                audioDispatches.incrementAndGet()
                return engine.onAudio(session, type, stream)
            }
        }
        withSession(auxiliary, udp, config, media) { session, phone, secrets, _ ->
            val command = Wire(phone, secrets.control)
            command.send("GET", path = "/info")
            val info = command.readPlist()
            assertEquals(if (config.disableAudioOutput) 0x615203a4e2L else 0x615653aee2L,
                (info["features"] as Number).toLong())
            val displays = info["displays"] as List<*>
            assertEquals(AirPlayInfoPlist.MAIN_UUID, (displays.single() as Map<*, *>)["uuid"])
            assertTrue((info["hidDevices"] as List<*>).isNotEmpty())
            assertFalse(info.containsKey("mainBufferedInfo"))
            if (config.disableAudioOutput) {
                assertFalse(info.containsKey("audioFormats"))
                assertFalse(info.containsKey("audioLatencies"))
                assertFalse(session.offeredMicrophone.available)
            } else {
                val audio = (info["audioFormats"] as List<*>).map { it as Map<*, *> }
                val main = audio.single { (it["type"] as Number).toInt() == 100 && it["audioType"] == "default" }
                assertEquals(0x40L, (main["audioInputFormats"] as Number).toLong())
                assertEquals(0x40L, (main["audioOutputFormats"] as Number).toLong())
                assertTrue(info.containsKey("audioLatencies"))
            }
            command.send("SETUP", mapOf("keepAliveLowPower" to true))
            val ports = command.readPlist()
            assertEquals(auxiliary[0], (ports["eventPort"] as Number).toInt())
            assertEquals(udp[0], (ports["timingPort"] as Number).toInt())
            assertEquals(udp[1], (ports["keepAlivePort"] as Number).toInt())

            val screen = mapOf("type" to 110, "streamConnectionID" to 110L)
            val tunnel = mapOf("type" to 130, "clientTypeUUID" to "E9459FD0-BCAD-4C45-820F-1E72447EF2F2", "seed" to 130L)
            val invalidAudio = mapOf("type" to 100, "audioType" to "default", "audioFormat" to 0x41L, "streamConnectionID" to 999L)
            command.send("SETUP", mapOf("streams" to (audioRequests + invalidAudio + screen + tunnel)))
            val rows = (command.readPlist()["streams"] as List<*>).map { it as Map<*, *> }
            fun number(row: Map<*, *>, key: String) = (row[key] as Number).toInt()
            val audioTypes = if (config.disableAudioOutput) emptyList() else listOf(100, 101, 102)
            assertEquals(audioTypes + listOf(110, 130), rows.map { number(it, "type") })
            assertEquals(if (config.disableAudioOutput) 0 else 4, audioDispatches.get())
            assertEquals(auxiliary[1], number(rows[rows.size - 2], "dataPort"))
            assertEquals(auxiliary[2], number(rows.last(), "dataPort"))
            auxiliary.drop(1).forEach { port ->
                assertThrows(BindException::class.java) { ServerSocket(port, 2, local).close() }
            }
            if (config.disableAudioOutput) {
                udp.drop(2).forEach { port -> DatagramSocket(InetSocketAddress(local, port)).use { assertEquals(port, it.localPort) } }
            } else {
                // Hotspot shares one session AUDIO_CONTROL drain socket across audio streams:
                // 3 data ports + 1 shared control port = 4 audio UDP ports (leaving 2 of 8 unused).
                val audioRows = rows.take(3)
                assertEquals(listOf(udp[2], udp[4], udp[5]), audioRows.map { number(it, "dataPort") })
                assertEquals(listOf(udp[3], udp[3], udp[3]), audioRows.map { number(it, "controlPort") })
                udp.subList(2, 6).forEach { port ->
                    assertThrows(BindException::class.java) { DatagramSocket(InetSocketAddress(local, port)).close() }
                }
                udp.drop(6).forEach { port ->
                    DatagramSocket(InetSocketAddress(local, port)).use { assertEquals(port, it.localPort) }
                }
            }
            command.send("RECORD")
            assertEquals("200", command.read().path)
            // The same authenticated session still accepts an encrypted event round trip.
            Socket().use { event ->
                event.soTimeout = 2_000
                event.bind(InetSocketAddress(peer, 0))
                event.connect(InetSocketAddress(local, auxiliary[0]), 2_000)
                val wire = Wire(event, secrets.event)
                wire.send("OPTIONS")
                assertEquals("200", wire.read().path)
            }
        }
    }

    private fun config() = AirPlayConfig("test", "test", "test", "950.7.1", AirPlayDisplayConfig(800, 480), microphone = true)

    private data class Secrets(val control: ControlCipher, val event: ControlCipher)
    private fun withSession(tcp: List<Int>, udp: List<Int>, config: AirPlayConfig = config(),
        media: AirPlayMediaHandler = object : AirPlayMediaHandler {}, block: (AirPlaySession, Socket, Secrets,
        ArrayBlockingQueue<ReceiverPortBindException>) -> Unit) {
        ServerSocket(0, 2, local).use { listener ->
            Socket().use { phone ->
                phone.soTimeout = 2_000
                phone.bind(InetSocketAddress(peer, 0))
                phone.connect(InetSocketAddress(local, listener.localPort), 2_000)
                listener.soTimeout = 2_000
                listener.accept().use { control ->
                    val store = PairingStore()
                    val failures = ArrayBlockingQueue<ReceiverPortBindException>(1)
                    val plan = sharedTestPorts(local, listOf(listener.localPort) + tcp, udp)
                    val session = AirPlaySession(control, config, AirPlayIdentity.generate(), store, null,
                        object : AirPlaySessionListener {
                            override fun onHotspotPortBindFailed(session: AirPlaySession, failure: ReceiverPortBindException) {
                                failures.offer(failure)
                            }
                        }, media, socketBinding = CarPlaySocketBinding(local, peer, plan),
                        microphoneCapability = MicrophoneCapability.of(mapOf("default" to setOf(0x40L))),
                        availableAudioFormats = setOf(0x40L, 0x800000L))
                    try {
                        val secrets = verify(session, store)
                        session.start()
                        block(session, phone, secrets, failures)
                    } finally {
                        session.close()
                        session.awaitControlStopped()
                    }
                }
            }
        }
    }

    private fun verify(session: AirPlaySession, store: PairingStore): Secrets {
        val controller = AirPlayCrypto.ed25519Generate()
        val identity = "port-policy-fixture"
        val id = identity.toByteArray()
        store.save(identity, controller.publicKey)
        val eph = AirPlayCrypto.x25519Generate()
        fun tlv(vararg pairs: Pair<Int, ByteArray>) = Tlv8Codec.encode(pairs.map { Tlv8Item(it.first, it.second) })
        val response = Tlv8Codec.decode(session.pairVerify.handle(tlv(6 to byteArrayOf(1), 3 to eph.publicKey)))
        val remote = response.getValue(3)
        val secret = AirPlayCrypto.x25519Shared(eph.privateKey, remote)
        fun derive(salt: String, info: String, length: Int = 32) = AirPlayCrypto.hkdfSha512(secret, salt.toByteArray(), info.toByteArray(), length)
        val key = derive("Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info")
        val signature = AirPlayCrypto.ed25519Sign(controller.privateKey, eph.publicKey + id + remote)
        session.pairVerify.handle(tlv(6 to byteArrayOf(3), 5 to AirPlayCrypto.chachaSeal(key,
            AirPlayCrypto.nonceLabel("PV-Msg03"), tlv(1 to id, 10 to signature))))
        assertTrue(session.finishControlAuthentication())
        val control = checkNotNull(session.pairVerify.controlKeys)
        return Secrets(ControlCipher(control.writeKey, control.readKey), ControlCipher(
            derive("Events-Salt", "Events-Write-Encryption-Key"), derive("Events-Salt", "Events-Read-Encryption-Key")))
    }

    private class Wire(private val socket: Socket, private val cipher: ControlCipher) {
        fun send(method: String, body: Map<String, Any?> = emptyMap(), path: String = "/") {
            val payload = BplistCodec.encode(body)
            val head = "$method $path RTSP/1.0\r\nCSeq: 1\r\nContent-Length: ${payload.size}\r\n\r\n"
            socket.getOutputStream().write(cipher.encrypt(head.toByteArray(Charsets.US_ASCII) + payload))
        }
        fun readPlist(): Map<*, *> {
            val response = read()
            assertEquals("200", response.path)
            return BplistCodec.decode(response.body) as Map<*, *>
        }
        fun read(): RtspMessage.Request {
            var plain = ByteArray(0)
            repeat(8) {
                val input = socket.getInputStream()
                val header = input.readNBytes(2)
                check(header.size == 2) { "Unexpected encrypted EOF" }
                val n = (header[0].toInt() and 255) or ((header[1].toInt() and 255) shl 8)
                val rest = input.readNBytes(n + 16)
                check(rest.size == n + 16) { "Short encrypted record" }
                plain += cipher.decrypt(header + rest).data
                val messages = RtspMessage.parseMessages(plain).messages
                if (messages.isNotEmpty()) return messages.single()
            }
            error("Finite RTSP record budget exceeded")
        }
    }
}
