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
import java.io.DataOutputStream
import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** End-to-end qualification of CarPlay Main Buffered Audio (type 103 over hotspot TCP). */
class BufferedAudioHotspotTest {
    private val local = InetAddress.getByName("127.0.0.1")
    private val peer = InetAddress.getByName("127.0.0.2")

    @Test fun infoAdvertisesMainBufferedOnlyWhenEnabledAndAacDecoderAvailable() {
        val enabled = config(mainBufferedAudio = true)
        val withAac = AirPlayInfoPlist.build(enabled, availableAudioFormats = setOf(0x8000L, 0x800000L))
        assertTrue("mainBufferedInfo must be present when enabled with AAC-LC", withAac.containsKey("mainBufferedInfo"))
        val rows = (withAac["audioFormats"] as List<*>).map { it as Map<*, *> }
        val row103 = rows.single { (it["type"] as Number).toInt() == 103 }
        assertEquals("media", row103["audioType"])
        assertEquals(0x800000L, (row103["audioOutputFormats"] as Number).toLong())

        // Without AAC-LC decoder support, never advertise mainBufferedInfo or a 103 row.
        val noAac = AirPlayInfoPlist.build(enabled, availableAudioFormats = setOf(0x8000L))
        assertFalse(noAac.containsKey("mainBufferedInfo"))
        val noAacRows = (noAac["audioFormats"] as List<*>).map { it as Map<*, *> }
        assertTrue(noAacRows.none { (it["type"] as Number).toInt() == 103 })

        // With audio output disabled, never advertise mainBufferedInfo.
        val disabled = AirPlayInfoPlist.build(enabled.copy(disableAudioOutput = true), availableAudioFormats = setOf(0x800000L))
        assertFalse(disabled.containsKey("mainBufferedInfo"))
    }

    @Test fun bufferedMusicOverHotspotTcpUsesZeroUdpPortsAndDeliversFramedAudio() {
        val tcp = freeTcpPorts(4) // event, screen, tunnel/buffered, spare
        val udp = freeUdpPorts(5) // timing, keepalive, + 3 free for nav + siri
        val started = LinkedBlockingQueue<AudioStreamId>()
        val delivered = LinkedBlockingQueue<Pair<AudioStreamId, Int>>()
        val stopped = LinkedBlockingQueue<AudioStreamId>()
        val engine = CarPlayMediaEngine(object : MediaSink {
            override fun supportsAudio(format: AudioFormat) = format.codec in setOf(AudioCodecKind.LPCM, AudioCodecKind.AAC_LC)
            override fun onAudioStarted(id: AudioStreamId, format: AudioFormat, firstSample: Int) {
                started.add(id)
            }
            override fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {
                delivered.add(id to sample)
            }
            override fun onAudioStopped(id: AudioStreamId) {
                stopped.add(id)
            }
        })
        withSession(tcp, udp, config(mainBufferedAudio = true), media = engine) { _, phone, secrets, failures ->
            val command = Wire(phone, secrets.control)
            command.send("GET", path = "/info")
            val info = command.readPlist()
            assertTrue(info.containsKey("mainBufferedInfo"))

            command.send("SETUP", mapOf("keepAliveLowPower" to true, "features" to listOf("mainBuffered")))
            val initial = command.readPlist()
            assertTrue("mainBuffered" in (initial["enabledFeatures"] as List<*>))

            val shk = ByteArray(32) { (it + 19).toByte() }
            command.send("SETUP", mapOf("streams" to listOf(mapOf(
                "type" to 103,
                "audioFormat" to 0x800000L,
                "ct" to 4,
                "spf" to 1024,
                "shk" to shk,
                "streamConnectionID" to 103L,
            ))))
            val setupReply = command.readPlist()
            val row = (setupReply["streams"] as List<*>).single() as Map<*, *>
            val bufferedPort = (row["dataPort"] as Number).toInt()
            assertEquals(103, (row["type"] as Number).toInt())
            assertTrue("buffered audio must use a configured hotspot TCP port", bufferedPort in tcp)
            assertEquals(8 * 1024 * 1024, (row["audioBufferSize"] as Number).toInt())

            // Zero additional UDP ports consumed: the 3 non-timing/keepalive UDP ports are still free.
            udp.drop(2).forEach { port ->
                DatagramSocket(InetSocketAddress(local, port)).use { assertEquals(port, it.localPort) }
            }

            // Connect from the authenticated peer and stream 3 encrypted AAC-LC frames.
            Socket().use { audioTcp ->
                audioTcp.soTimeout = 3_000
                audioTcp.bind(InetSocketAddress(peer, 0))
                audioTcp.connect(InetSocketAddress(local, bufferedPort), 2_000)
                val out = DataOutputStream(audioTcp.getOutputStream())
                for (i in 1..3) {
                    val sample = i * 1024
                    val frame = sealBufferedFrame(shk, seq = i, timestamp = sample, payload = byteArrayOf(0x21, i.toByte(), 0x33, 0x44))
                    out.writeShort(frame.size + 2)
                    out.write(frame)
                }
                out.flush()

                // Start playback via SETRATE at sample 1024.
                command.send("SETRATE", mapOf("rate" to 1, "rtpTime" to 1024L))
                val anchor = command.readPlist()
                assertEquals(1024L, (anchor["rtpTime"] as Number).toLong())
                assertEquals(1, (anchor["rate"] as Number).toInt())
                assertNotNull(anchor["networkTimeSecs"])
                assertNotNull(anchor["networkTimeFrac"])

                assertEquals(AudioStreamId(103, "media"), started.poll(3, TimeUnit.SECONDS))
                val receivedSamples = List(3) { checkNotNull(delivered.poll(3, TimeUnit.SECONDS)) }
                assertEquals(listOf(1024, 2048, 3072), receivedSamples.map { it.second })
                assertTrue(receivedSamples.all { it.first == AudioStreamId(103, "media") })

                // GETANCHOR returns the active anchor.
                command.send("GETANCHOR")
                val fetched = command.readPlist()
                assertEquals(1, (fetched["rate"] as Number).toInt())

                // Pause via SETRATEANCHORTIME rate=0 stops sink output immediately.
                command.send("SETRATEANCHORTIME", mapOf("rate" to 0))
                val paused = command.readPlist()
                assertEquals(0, (paused["rate"] as Number).toInt())
                assertEquals(AudioStreamId(103, "media"), stopped.poll(3, TimeUnit.SECONDS))

                // FLUSHBUFFERED drops frames before 3072 without breaking the stream.
                command.send("FLUSHBUFFERED", mapOf("flushUntilTS" to 3072L))
                assertEquals("200", command.read().path)

                // Navigation (101) AND Siri/Call (100) BOTH fit simultaneously in UDP while 103 is active!
                command.send("SETUP", mapOf("streams" to listOf(
                    mapOf("type" to 101, "audioType" to "default", "audioFormat" to 0x8000L, "streamConnectionID" to 101L),
                    mapOf("type" to 100, "audioType" to "default", "audioFormat" to 0x8000L, "streamConnectionID" to 100L),
                )))
                val udpRows = (command.readPlist()["streams"] as List<*>).map { it as Map<*, *> }
                assertEquals(listOf(101, 100), udpRows.map { (it["type"] as Number).toInt() })
                assertNull(failures.poll())

                // TEARDOWN type=103 cleanly retires buffered audio.
                command.send("TEARDOWN", mapOf("streams" to listOf(mapOf("type" to 103))))
                assertEquals("200", command.read().path)
            }
        }
    }

    @Test fun hotspotTcpExhaustionDeclinesOnlyBufferedAudio() {
        val tcp = freeTcpPorts(1) // event consumes the only configured TCP media port
        val udp = freeUdpPorts(4)
        val engine = CarPlayMediaEngine(object : MediaSink {
            override fun supportsAudio(format: AudioFormat) = true
        })
        withSession(tcp, udp, config(mainBufferedAudio = true), media = engine) { _, phone, secrets, failures ->
            val command = Wire(phone, secrets.control)
            command.send("SETUP", mapOf("features" to listOf("mainBuffered")))
            command.readPlist()
            command.send("SETUP", mapOf("streams" to listOf(mapOf(
                "type" to 103,
                "audioFormat" to 0x800000L,
                "ct" to 4,
                "spf" to 1024,
                "shk" to ByteArray(32) { 5 },
                "streamConnectionID" to 103L,
            ))))
            assertTrue((command.readPlist()["streams"] as List<*>).isEmpty())
            command.send("SETUP", mapOf("streams" to listOf(
                mapOf("type" to 102, "audioType" to "media", "audioFormat" to 0x800000L, "streamConnectionID" to 102L),
            )))
            val row = (command.readPlist()["streams"] as List<*>).single() as Map<*, *>
            assertEquals(102, (row["type"] as Number).toInt())
            assertNull(failures.poll())
        }
    }

    private fun sealBufferedFrame(key: ByteArray, seq: Int, timestamp: Int, payload: ByteArray): ByteArray {
        val header = byteArrayOf(
            0x80.toByte(), 96,
            ((seq ushr 8) and 0xff).toByte(), (seq and 0xff).toByte(),
            ((timestamp ushr 24) and 0xff).toByte(), ((timestamp ushr 16) and 0xff).toByte(),
            ((timestamp ushr 8) and 0xff).toByte(), (timestamp and 0xff).toByte(),
            0, 0, 0, 1,
        )
        val nonce8 = ByteArray(8) { (it + seq).toByte() }
        val nonce12 = ByteArray(12).also { nonce8.copyInto(it, 4) }
        val sealed = AirPlayCrypto.chachaSeal(key, nonce12, payload, header.copyOfRange(4, 12))
        return header + sealed + nonce8
    }

    private fun freeTcpPorts(count: Int): List<Int> = List(count) { ServerSocket(0, 2, local) }.let { sockets ->
        try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
    }

    private fun freeUdpPorts(count: Int): List<Int> = List(count) { DatagramSocket(InetSocketAddress(local, 0)) }.let { sockets ->
        try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
    }

    private fun config(mainBufferedAudio: Boolean) = AirPlayConfig(
        "test", "test", "test", "950.7.1", AirPlayDisplayConfig(800, 480),
        microphone = false, mainBufferedAudio = mainBufferedAudio,
    )

    private data class Secrets(val control: ControlCipher, val event: ControlCipher)
    private fun withSession(
        tcp: List<Int>,
        udp: List<Int>,
        config: AirPlayConfig,
        media: AirPlayMediaHandler,
        block: (AirPlaySession, Socket, Secrets, ArrayBlockingQueue<ReceiverPortBindException>) -> Unit,
    ) {
        ServerSocket(0, 2, local).use { listener ->
            Socket().use { phone ->
                phone.soTimeout = 3_000
                phone.bind(InetSocketAddress(peer, 0))
                phone.connect(InetSocketAddress(local, listener.localPort), 2_000)
                listener.soTimeout = 2_000
                listener.accept().use { control ->
                    val store = PairingStore()
                    val failures = ArrayBlockingQueue<ReceiverPortBindException>(2)
                    val plan = sharedTestPorts(local, listOf(listener.localPort) + tcp, udp)
                    val session = AirPlaySession(
                        control, config, AirPlayIdentity.generate(), store, null,
                        object : AirPlaySessionListener {
                            override fun onHotspotPortBindFailed(session: AirPlaySession, failure: ReceiverPortBindException) {
                                failures.offer(failure)
                            }
                        },
                        media,
                        socketBinding = CarPlaySocketBinding(local, peer, plan),
                        microphoneCapability = MicrophoneCapability.NONE,
                        availableAudioFormats = setOf(0x8000L, 0x800000L),
                    )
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
        val identity = "buffered-audio-fixture"
        val id = identity.toByteArray()
        store.save(identity, controller.publicKey)
        val eph = AirPlayCrypto.x25519Generate()
        fun tlv(vararg pairs: Pair<Int, ByteArray>) = Tlv8Codec.encode(pairs.map { Tlv8Item(it.first, it.second) })
        val response = Tlv8Codec.decode(session.pairVerify.handle(tlv(6 to byteArrayOf(1), 3 to eph.publicKey)))
        val remote = response.getValue(3)
        val secret = AirPlayCrypto.x25519Shared(eph.privateKey, remote)
        fun derive(salt: String, info: String, length: Int = 32) =
            AirPlayCrypto.hkdfSha512(secret, salt.toByteArray(), info.toByteArray(), length)
        val key = derive("Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info")
        val signature = AirPlayCrypto.ed25519Sign(controller.privateKey, eph.publicKey + id + remote)
        session.pairVerify.handle(tlv(6 to byteArrayOf(3), 5 to AirPlayCrypto.chachaSeal(
            key, AirPlayCrypto.nonceLabel("PV-Msg03"), tlv(1 to id, 10 to signature),
        )))
        assertTrue(session.finishControlAuthentication())
        val control = checkNotNull(session.pairVerify.controlKeys)
        return Secrets(
            ControlCipher(control.writeKey, control.readKey),
            ControlCipher(
                derive("Events-Salt", "Events-Write-Encryption-Key"),
                derive("Events-Salt", "Events-Read-Encryption-Key"),
            ),
        )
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
