// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.airplay

import com.openautolink.carplaylab.network.CarPlaySocketBinding
import com.openautolink.carplaylab.network.ReceiverPortBindException
import com.openautolink.carplaylab.network.ReceiverPortRole
import com.openautolink.carplaylab.network.ReceiverPorts
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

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

    private data class Secrets(val control: ControlCipher, val event: ControlCipher)
    private fun withSession(tcp: List<Int>, udp: List<Int>, block: (AirPlaySession, Socket, Secrets,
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
                    val plan = ReceiverPorts(local, listener.localPort, tcp, udp)
                    val config = AirPlayConfig("test", "test", "test", "950.7.1", AirPlayDisplayConfig(800, 480))
                    val session = AirPlaySession(control, config, AirPlayIdentity.generate(), store, null,
                        object : AirPlaySessionListener {
                            override fun onHotspotPortBindFailed(session: AirPlaySession, failure: ReceiverPortBindException) {
                                failures.offer(failure)
                            }
                        }, object : AirPlayMediaHandler {}, socketBinding = CarPlaySocketBinding(local, peer, plan),
                        availableAudioFormats = emptySet())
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
        fun send(method: String, body: Map<String, Any?> = emptyMap()) {
            val payload = BplistCodec.encode(body)
            val head = "$method / RTSP/1.0\r\nCSeq: 1\r\nContent-Length: ${payload.size}\r\n\r\n"
            socket.getOutputStream().write(cipher.encrypt(head.toByteArray(Charsets.US_ASCII) + payload))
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
