// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import org.junit.Assert.*
import org.junit.Test

class LanTransportTest {
    @Test fun discardLeavesOnlyAfterTeardownAndOnlyConsumesTheSaveWarning() {
        val save = R.string.link_save_failed
        val fatal = R.string.link_failed
        for (discard in listOf(false, true)) {
            for (problem in listOf(0, save, fatal)) {
                assertFalse(linkShouldReturnToLobby(false, problem, discard))
            }
            assertTrue(linkShouldReturnToLobby(true, 0, discard))
            assertFalse(linkShouldReturnToLobby(true, fatal, discard))
        }
        assertFalse(linkShouldReturnToLobby(true, save, false))
        assertTrue(linkShouldReturnToLobby(true, save, true))
    }

    @Test fun abandonedRoomRecoveredWithoutTouchingLiveOrUnrelatedKeys() {
        val keys = mutableSetOf("ga-local-test", "other", "ga-local-00000000-0000-0000-0000-000000000000")
        val other = keys.toSet()
        val delete: (String) -> Unit = { check(keys.remove(it)) }
        val rooms = LanRoomAliases()
        val a = rooms.acquire({ keys.toList() }, delete)
        keys.add(a)
        val b = rooms.acquire({ keys.toList() }, delete)
        keys.add(b)
        assertEquals(other + a + b, keys)
        rooms.release(a, delete)
        rooms.release(a, delete)
        assertEquals(other + b, keys)
        // New process has no live rooms. Keystore still contains the interrupted room.
        val afterRestart = LanRoomAliases()
        val c = afterRestart.acquire({ keys.toList() }, delete)
        assertNotEquals(b, c)
        assertEquals(other, keys)
    }

    @Test fun providerFailureDoesNotLeaveAnUncollectableRoom() {
        val keys = mutableSetOf<String>()
        val rooms = LanRoomAliases()
        val a = rooms.acquire({ keys.toList() }) { fail() }
        keys.add(a)
        assertTrue(runCatching { rooms.release(a) { error("provider busy") } }.isFailure)
        rooms.acquire({ keys.toList() }) { check(keys.remove(it)) }
        assertTrue(keys.isEmpty())
    }

    private val random = SecureRandom()
    private fun bytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
    private fun ip(vararg part: Int) =
        InetAddress.getByAddress(part.map { it.toByte() }.toByteArray()) as Inet4Address
    private fun packet(write: (DataOutputStream) -> Unit): ByteArray {
        val target = ByteArrayOutputStream()
        DataOutputStream(target).use(write)
        return target.toByteArray()
    }
    private fun input(packet: ByteArray) = DataInputStream(ByteArrayInputStream(packet))
    private fun reject(block: () -> Unit) {
        try {
            block()
            fail("malformed message accepted")
        } catch (_: IllegalArgumentException) {
        } catch (_: EOFException) {
        }
    }

    @Test fun ipv4MustBeLocalAndDirect() {
        val local = ip(192,168,5,8)
        assertTrue(LanTicket.direct(local, 24, ip(192,168,5,9)))
        assertTrue(LanTicket.direct(ip(10,0,3,4), 16, ip(10,0,5,6)))
        assertTrue(LanTicket.direct(ip(172,31,3,4), 24, ip(172,31,3,5)))
        for (peer in listOf(local, ip(192,168,6,9), ip(192,168,5,0), ip(192,168,5,255),
            ip(127,0,0,1), ip(169,254,1,1), ip(224,0,0,1), ip(172,32,1,1), ip(8,8,8,8))) {
            assertFalse(LanTicket.direct(local, 24, peer))
        }
        for (prefix in listOf(-1, 0, 31, 32, 99)) {
            assertFalse(LanTicket.direct(local, prefix, ip(192,168,5,9)))
        }
    }

    @Test fun ticketAuthenticatesFullIdentityWithoutDns() {
        val t = LanTicket(ip(10,0,1,2), 65535, bytes(32), bytes(16))
        val encoded = t.encode()
        assertEquals(72, encoded.length)
        val d = LanTicket.parse(encoded.chunked(8).joinToString(" "))
        assertEquals(t.address, d.address)
        assertEquals(t.port, d.port)
        assertArrayEquals(t.pin, d.pin)
        assertArrayEquals(t.secret, d.secret)
        for (bad in listOf("host.invalid", "https://host.invalid", "192.168.1.1:1234", encoded.drop(1),
            encoded + "=", encoded.take(71) + "\n", encoded.repeat(100))) reject { LanTicket.parse(bad) }
        for (bad in listOf(ip(127,0,0,1), ip(8,8,8,8), ip(224,0,0,1), ip(0,0,0,0))) {
            val forged = Base64.getUrlDecoder().decode(encoded)
            bad.address.copyInto(forged)
            reject { LanTicket.parse(Base64.getUrlEncoder().encodeToString(forged)) }
        }
        reject { LanTicket(t.address, 0, t.pin, t.secret) }
        reject { LanTicket(t.address, 5001, t.pin.copyOf(6), t.secret) }
    }

    @Test fun pinNeverAcceptsAnEmptyChainAndTlsHasNoCleartextFallback() {
        val trust = LanPin(bytes(32))
        try { trust.checkServerTrusted(emptyArray(), "EC"); fail() } catch (_: CertificateException) {}
        try { trust.checkClientTrusted(emptyArray(), "EC"); fail() } catch (_: CertificateException) {}
        (SSLContext.getDefault().socketFactory.createSocket() as SSLSocket).use {
            LanWire.configure(it)
            assertTrue(it.enabledProtocols.all { p -> p == "TLSv1.3" || p == "TLSv1.2" })
            assertTrue(it.enabledCipherSuites.all { c -> c.contains("_GCM_") || c.contains("_CHACHA20_") })
        }
    }

    @Test fun handshakeRejectsChangedSecretsAndUnsupportedPlatforms() {
        val token = bytes(16)
        val hello = packet { LanWire.hello(it, token) }
        LanWire.authenticate(input(hello), token)
        hello.indices.forEach { i ->
            val changed = hello.copyOf()
            changed[i] = (changed[i].toInt() xor 1).toByte()
            reject { LanWire.authenticate(input(changed), token) }
        }
        reject { LanWire.authenticate(input(hello.copyOf(31)), token) }
        val welcome = packet { LanWire.welcome(it, "NDS") }
        assertEquals("NDS", LanWire.receiveWelcome(input(welcome)))
        welcome[16] = 99
        reject { LanWire.receiveWelcome(input(welcome)) }
        reject { packet { LanWire.welcome(it, "OTHER") } }
    }

    @Test fun inputIsVersionedOrderedAndLimitedToTheSelectedSystem() {
        fun send(b: Int, p: Int) = packet { LanWire.sendInput(it, 7, LanTransport.Input(b,p)) }
        val valid = send(4095, 49151)
        assertEquals(LanTransport.Input(4095,49151), LanWire.receiveInput(input(valid), 7, "NDS"))
        reject { LanWire.receiveInput(input(valid), 8, "NDS") }
        reject { LanWire.receiveInput(input(valid), 7, "GBA") }
        reject { LanWire.receiveInput(input(send(256,-1)), 7, "GB") }
        reject { LanWire.receiveInput(input(send(1,0)), 7, "GBA") }
        reject { LanWire.receiveInput(input(send(4096,-1)), 7, "NDS") }
        reject { LanWire.receiveInput(input(send(1,49152)), 7, "NDS") }
        reject { LanWire.receiveInput(input(send(-1,-2)), 7, "NDS") }
        for (n in 0 until valid.size) reject { LanWire.receiveInput(input(valid.copyOf(n)), 7, "NDS") }
    }

    @Test fun sameDeviceShortTouchAndDragUseTheLatestPositionWithoutSticking() {
        val pad = LinkPad()
        assertEquals(-1, pad.pen.read())
        pad.pen.update(0)
        pad.pen.update(-1)
        assertEquals(0, pad.pen.read())
        assertEquals(-1, pad.pen.read())
        pad.pen.update(23)
        assertEquals(23, pad.pen.read())
        assertEquals(23, pad.pen.read())
        pad.pen.update(42)
        pad.pen.update(-1)
        assertEquals(42, pad.pen.read())
        assertEquals(-1, pad.pen.read())
        pad.pen.update(34)
        assertEquals(34, pad.pen.read())
        pad.pen.update(-1)
        assertEquals(-1, pad.pen.read())
    }

    @Test fun shortGuestTapSurvivesBothPollBoundariesAlongsideButtons() {
        val pad = LinkPad()
        val outgoing = LanKeys()
        val incoming = LanKeys()
        val point = 256 * 192 - 1
        pad.pen.update(point)
        pad.key(1, true)
        pad.pen.update(-1)
        pad.key(1, false)
        fun collect(t: Long) = outgoing.update(LanTransport.Input(pad.buttons(), pad.pen.read()), t)
        fun relay(t: Long) {
            val bytes = packet { LanWire.sendInput(it, 3, outgoing.read(t)) }
            incoming.update(LanWire.receiveInput(input(bytes), 3, "NDS"), t)
        }
        collect(0)
        collect(1)
        relay(2)
        relay(3)
        assertEquals(LanTransport.Input(2, point), incoming.read(4))
        assertEquals(LanTransport.Input(), incoming.read(5))
    }

    @Test fun cancelledAndExpiredTouchesNeverReachTheNextPlayer() {
        val pad = LinkPad()
        pad.pen.update(234)
        pad.clear()
        assertEquals(-1, pad.pen.read())
        val keys = LanKeys()
        keys.update(LanTransport.Input(1, 200), 0)
        keys.update(LanTransport.Input(), 1)
        keys.clear()
        assertEquals(LanTransport.Input(), keys.read(2))
        keys.update(LanTransport.Input(1, 201), 3)
        keys.update(LanTransport.Input(), 4)
        assertEquals(LanTransport.Input(), keys.read(350_000_004))
    }

    @Test fun lostHeartbeatDisconnectAndReconnectReleaseKeysAndPen() {
        val keys = LanKeys()
        val held = LanTransport.Input(1, 24576)
        keys.update(held, 0)
        assertEquals(held, keys.read(1))
        assertEquals(LanTransport.Input(), keys.read(350_000_000))
        keys.update(held, 400_000_000)
        keys.clear()
        assertEquals(LanTransport.Input(), keys.read(400_000_001))
        keys.update(LanTransport.Input(2), 500_000_000)
        keys.update(LanTransport.Input(), 500_000_001)
        assertEquals(2, keys.read(500_000_002).buttons)
        assertEquals(0, keys.read(500_000_003).buttons)
    }

    @Test fun onlyRecognisedFramesCanAllocatePixels() {
        val buf = ByteArray(256 * 384 * 2)
        fun receive(data: ByteArray, name: String = "GB") = LanWire.receiveFrame(input(data), 9, name, buf)
        val ping = packet { LanWire.sendFrame(it, 9, null, buf) }
        assertNull(receive(ping))
        for ((name, w, h) in listOf(Triple("GB",160,144), Triple("GBA",240,160), Triple("NDS",256,384))) {
            val colours = intArrayOf(0xff000000.toInt(),0xffff0000.toInt(),0xff00ff00.toInt(),0xff0000ff.toInt(),-1)
            val pixels = IntArray(w*h) { colours[it % colours.size] }
            val raw = packet { LanWire.sendFrame(it, 9, Picture(pixels,w,h), buf) }
            assertArrayEquals(pixels, requireNotNull(receive(raw, name)).pixels)
            reject { receive(raw, if (name == "NDS") "GBA" else "NDS") }
            reject { receive(raw.copyOf(raw.size-1), name) }
            for (i in 0..19) {
                val corrupt = raw.copyOf(20)
                corrupt[i] = (corrupt[i].toInt() xor 4).toByte()
                reject { receive(corrupt, name) }
            }
            for (n in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE, 196613)) {
                reject { receive(ByteBuffer.wrap(raw.copyOf(20)).putInt(8,n).array(), name) }
            }
        }
        repeat(1000) { reject { receive(bytes(16)) } }
    }
}
