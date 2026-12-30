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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Reproduces the 5-UDP-port GM hotspot ceiling: music (102) + concurrent navigation (101). */
class CarPlayHotspotAudioPortSharingTest {
    private val local = InetAddress.getByName("127.0.0.1")
    private val peer = InetAddress.getByName("127.0.0.2")

    @Test fun musicAndNavigationRunConcurrentlyInsideFiveHotspotUdpPorts() {
        val tcp = freeTcpPorts(3)
        val udp = freeUdpPorts(5)
        val rtpByType = mapOf(101 to LinkedBlockingQueue<ByteArray>(), 102 to LinkedBlockingQueue<ByteArray>())
        val engine = CarPlayMediaEngine(object : MediaSink {
            override fun supportsAudio(format: AudioFormat) = format.codec in setOf(AudioCodecKind.LPCM, AudioCodecKind.AAC_LC)
            override fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {
                rtpByType[id.type]?.add(rtp)
            }
        })
        withSession(tcp, udp, media = engine) { session, phone, secrets, failures ->
            val command = Wire(phone, secrets.control)
            command.send("SETUP", mapOf("keepAliveLowPower" to true))
            val initial = command.readPlist()
            val timingPort = (initial["timingPort"] as Number).toInt()
            val keepAlivePort = (initial["keepAlivePort"] as Number).toInt()
            assertEquals(udp[0], timingPort)
            assertEquals(udp[1], keepAlivePort)

            // Music (type=102) opens first.
            command.send("SETUP", mapOf("streams" to listOf(
                mapOf("type" to 102, "audioType" to "media", "audioFormat" to 0x800000L, "streamConnectionID" to 102L),
            )))
            val musicRow = (command.readPlist()["streams"] as List<*>).single() as Map<*, *>
            val musicData = (musicRow["dataPort"] as Number).toInt()
            val musicControl = (musicRow["controlPort"] as Number).toInt()
            assertNotEquals(musicData, musicControl)

            // Navigation prompt (type=101) arrives while music (type=102) is STILL open.
            command.send("SETUP", mapOf("streams" to listOf(
                mapOf("type" to 101, "audioType" to "default", "audioFormat" to 0x8000L, "streamConnectionID" to 101L),
            )))
            val navReply = command.readPlist()
            assertNull("5-port hotspot must not exhaust UDP ports on concurrent nav", failures.poll())
            val navRow = (navReply["streams"] as List<*>).single() as Map<*, *>
            val navData = (navRow["dataPort"] as Number).toInt()
            val navControl = (navRow["controlPort"] as Number).toInt()

            assertEquals("music and nav share one session AUDIO_CONTROL drain port", musicControl, navControl)
            assertEquals(udp.toSet(), setOf(timingPort, keepAlivePort, musicData, musicControl, navData))

            // Both streams independently decrypt and deliver real authenticated RTP packets.
            val shared = checkNotNull(session.sharedSecret)
            fun streamKey(connId: Long) = AirPlayCrypto.hkdfSha512(
                shared, "DataStream-Salt$connId".toByteArray(), "DataStream-Output-Encryption-Key".toByteArray(), 32,
            )
            DatagramSocket(InetSocketAddress(peer, 0)).use { sender ->
                val musicHeader = byteArrayOf(0x80.toByte(), 96, 0, 1, 0, 0, 0, 10, 0, 0, 0, 1)
                val musicPayload = byteArrayOf(11, 22, 33, 44)
                val musicWire = musicHeader + AirPlayCrypto.chachaSeal(
                    streamKey(102L), ByteArray(12), musicPayload, musicHeader.copyOfRange(4, 12),
                ) + ByteArray(8)
                sender.send(DatagramPacket(musicWire, musicWire.size, local, musicData))

                val navHeader = byteArrayOf(0x80.toByte(), 96, 0, 2, 0, 0, 0, 20, 0, 0, 0, 2)
                val navPayload = byteArrayOf(55, 66, 77, 88)
                val navWire = navHeader + AirPlayCrypto.chachaSeal(
                    streamKey(101L), ByteArray(12), navPayload, navHeader.copyOfRange(4, 12),
                ) + ByteArray(8)
                sender.send(DatagramPacket(navWire, navWire.size, local, navData))
            }
            assertArrayEquals(
                byteArrayOf(0x80.toByte(), 96, 0, 1, 0, 0, 0, 10, 0, 0, 0, 1, 11, 22, 33, 44),
                rtpByType.getValue(102).poll(3, TimeUnit.SECONDS),
            )
            assertArrayEquals(
                byteArrayOf(0x80.toByte(), 96, 0, 2, 0, 0, 0, 20, 0, 0, 0, 2, 55, 66, 77, 88),
                rtpByType.getValue(101).poll(3, TimeUnit.SECONDS),
            )

            // Tearing down music frees its data port while preserving nav and the shared control port.
            command.send("TEARDOWN", mapOf("streams" to listOf(mapOf("type" to 102))))
            assertEquals("200", command.read().path)
            assertThrows(BindException::class.java) { DatagramSocket(InetSocketAddress(local, musicControl)).close() }
            assertThrows(BindException::class.java) { DatagramSocket(InetSocketAddress(local, navData)).close() }
            // Freed music data port is immediately reusable by a replacement stream (e.g. Siri type=100).
            command.send("SETUP", mapOf("streams" to listOf(
                mapOf("type" to 100, "audioType" to "default", "audioFormat" to 0x8000L, "streamConnectionID" to 100L),
            )))
            val siriRow = (command.readPlist()["streams"] as List<*>).single() as Map<*, *>
            assertEquals(musicData, (siriRow["dataPort"] as Number).toInt())
            assertEquals(musicControl, (siriRow["controlPort"] as Number).toInt())
        }
        // Closing the session releases all 5 UDP ports including the shared AUDIO_CONTROL socket.
        udp.forEach { port -> DatagramSocket(InetSocketAddress(local, port)).use { assertEquals(port, it.localPort) } }
    }

    @Test fun firstAudioStreamFailureToBindSharedControlReleasesItsDataPort() {
        val tcp = freeTcpPorts(2)
        val udp = freeUdpPorts(3) // 1 timing, 1 keepalive, 1 left -> data succeeds, shared control fails
        val engine = CarPlayMediaEngine(object : MediaSink {
            override fun supportsAudio(format: AudioFormat) = true
        })
        withSession(tcp, udp, media = engine) { _, phone, secrets, failures ->
            val command = Wire(phone, secrets.control)
            command.send("SETUP", mapOf("keepAliveLowPower" to true))
            command.readPlist()
            command.send("SETUP", mapOf("streams" to listOf(
                mapOf("type" to 102, "audioType" to "media", "audioFormat" to 0x800000L, "streamConnectionID" to 102L),
            )))
            val failure = checkNotNull(failures.poll(2, TimeUnit.SECONDS))
            assertEquals(ReceiverPortRole.AUDIO_CONTROL, failure.role)
            assertEquals(-1, phone.getInputStream().read())
        }
        udp.forEach { port -> DatagramSocket(InetSocketAddress(local, port)).use { assertEquals(port, it.localPort) } }
    }

    private fun freeTcpPorts(count: Int): List<Int> = List(count) { ServerSocket(0, 2, local) }.let { sockets ->
        try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
    }

    private fun freeUdpPorts(count: Int): List<Int> = List(count) { DatagramSocket(InetSocketAddress(local, 0)) }.let { sockets ->
        try { sockets.map { it.localPort } } finally { sockets.forEach { it.close() } }
    }

    private fun config() = AirPlayConfig("test", "test", "test", "950.7.1", AirPlayDisplayConfig(800, 480), microphone = false)

    private data class Secrets(val control: ControlCipher, val event: ControlCipher)
    private fun withSession(
        tcp: List<Int>,
        udp: List<Int>,
        config: AirPlayConfig = config(),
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
        val identity = "hotspot-audio-sharing"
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
