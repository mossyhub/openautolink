package com.openautolink.app.transport.aasdk

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdmittedWppPeerTest {
    private val a = "02:00:00:00:00:0A"
    private val b = "02:00:00:00:00:0B"
    private fun pipe() = AasdkTransportPipe(ByteArrayInputStream(byteArrayOf(1)), ByteArrayOutputStream())

    @Test fun `offer is not a native receipt and different Bluetooth claims cannot replace the live owner`() {
        val ownership = AasdkTransportOwnership()
        val aStream = AasdkTransportOwnership.Stream(pipe(), a, 7L)
        assertNull(ownership.current()?.wppPeer)
        assertTrue(ownership.admit(aStream))
        val aReceipt = checkNotNull(ownership.current()?.wppPeer)
        assertEquals(a, aReceipt.address)
        assertEquals(7L, aReceipt.nativeGeneration)

        // Model ACL clearing A and another validated offer for B before A's native stream stops.
        assertFalse(ownership.admit(AasdkTransportOwnership.Stream(pipe(), b, 8L)))
        assertSame(aReceipt, ownership.current()?.wppPeer)
        assertTrue(ownership.retire(aStream))
        assertNull(ownership.current())
        assertTrue(ownership.admit(AasdkTransportOwnership.Stream(pipe(), b, 8L)))
        assertEquals(b, ownership.current()?.wppPeer?.address)
    }

    @Test fun `stale stop cannot clear successor even on the same Bluetooth address`() {
        val ownership = AasdkTransportOwnership()
        val first = AasdkTransportOwnership.Stream(pipe(), a, 7L)
        val next = AasdkTransportOwnership.Stream(pipe(), a, 8L)
        assertTrue(ownership.admit(first))
        assertTrue(ownership.retire(first))
        assertTrue(ownership.admit(next))
        assertFalse(ownership.retire(first))
        assertNotSame(first.wppPeer, ownership.current()?.wppPeer)
        assertSame(next.wppPeer, ownership.current()?.wppPeer)
        assertEquals(8L, ownership.current()?.wppPeer?.nativeGeneration)
    }

    @Test fun `unattributed transport makes no WPP claim`() {
        val ownership = AasdkTransportOwnership()
        assertTrue(ownership.admit(AasdkTransportOwnership.Stream(pipe(), null, 7L)))
        assertNull(ownership.current()?.wppPeer)
    }

    @Test fun `failed stream close does not acknowledge ownership retirement`() {
        val ownership = AasdkTransportOwnership()
        val broken = AasdkTransportPipe(object : ByteArrayInputStream(byteArrayOf()) {
            override fun close() { throw IOException("unretired") }
        }, ByteArrayOutputStream())
        val stream = AasdkTransportOwnership.Stream(broken, a, 7L)
        assertTrue(ownership.admit(stream))
        assertThrows(IOException::class.java) { ownership.retire(stream) }
        assertSame(stream.wppPeer, ownership.current()?.wppPeer)
    }

    @Test fun `direct offer and Companion dial bind only their immutable Bluetooth address`() {
        val session = source("aasdk/AasdkSession.kt")
        val control = source("bluetooth/AaWirelessBtControl.kt")
        val direct = session.substringAfter("private val directWpp =")
            .substringBefore("// -- (A) Video frame-flow")
        assertTrue(direct.contains("endpoint == socket.localSocketAddress"))
        assertTrue(direct.contains("handleConnection(socket, offer.address, current)"))
        assertTrue(direct.contains("DirectPeerOffer(it.endpoint, phoneBtAddress)"))
        assertTrue(control.contains("onCompanionSelected?.invoke(host, attempt.phoneBtAddress)"))
        assertTrue(control.contains("action(address, btAddress)"))
        val tcpConnector = session.substringAfter("private fun startTcp(").substringBefore("private fun startUsb(")
        assertTrue(tcpConnector.contains("handleConnection(tcpSocket, wppPeerAddress)"))
        assertFalse(tcpConnector.contains("activePhoneBt"))
    }

    private fun source(path: String): String =
        generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "app/src/main/java/com/openautolink/app/transport/$path") }
            .first(File::isFile).readText()
}
