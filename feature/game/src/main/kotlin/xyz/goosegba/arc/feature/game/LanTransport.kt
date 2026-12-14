// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Date
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** Explicit, two-seat local play. No discovery, DNS, external storage or relay. */
internal class LanTransport private constructor(
    private val manager: ConnectivityManager,
    private val game: String?,
    private val code: String?,
    private val onFrame: ((IntArray, Int, Int) -> Unit)?,
) : AutoCloseable {
    enum class State { STARTING, WAITING, APPROVAL, CONNECTED, FAILED, CLOSED }
    class Request internal constructor(val ip: String) {
        internal val answer = AtomicReference<Boolean?>()
    }
    data class Input(val buttons: Int = 0, val pen: Int = -1)
    @Volatile var state = State.STARTING
        private set
    @Volatile var invitation: String? = null
        private set
    @Volatile var pending: Request? = null
        private set
    @Volatile var platform: String? = game
        private set

    private val local = LanKeys()
    private val remote = LanKeys()
    private val frame = AtomicReference<Picture?>()
    private var nextFrame = 0L
    @Volatile private var stopped = false
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var current: Socket? = null
    @Volatile private var deadline = Long.MAX_VALUE

    companion object {
        fun host(context: Context, platform: String) =
            LanTransport(manager(context), platform, null, null).start()

        fun guest(context: Context, invitation: String, onFrame: (IntArray, Int, Int) -> Unit) =
            LanTransport(manager(context), null, invitation, onFrame).start()

        private fun manager(context: Context) =
            checkNotNull(context.applicationContext.getSystemService(ConnectivityManager::class.java))
    }

    fun approve(request: Request, allow: Boolean) {
        if (pending === request) request.answer.compareAndSet(null, allow)
    }

    /** Copies only the visible 2P rectangle. Drop frames under backpressure. */
    fun offerFrame(pixels: IntArray, width: Int, height: Int) {
        val now = System.nanoTime()
        if (game == null || state != State.CONNECTED || frame.get() != null || now < nextFrame) return
        if (!LanWire.dimensions(game, width, height) || pixels.size < width * height) return
        nextFrame = now + 66_666_667L
        frame.compareAndSet(null, Picture(pixels.copyOf(width * height), width, height))
    }

    fun sendInput(buttons: Int, pen: Int) {
        if (game == null && state == State.CONNECTED && LanWire.validInput(platform, buttons, pen)) {
            local.update(Input(buttons, pen))
        }
    }

    fun readInput(): Input = if (game != null && state == State.CONNECTED) remote.read() else Input()

    @Synchronized private fun transition(next: State) {
        if (!stopped) state = next
    }

    @Synchronized private fun finish(next: State) {
        if (stopped) return
        stopped = true
        state = next
        pending = null
        invitation = null
        remote.clear()
        local.clear()
        frame.set(null)
        runCatching { listener?.close() }
        runCatching { current?.close() }
    }

    override fun close() = finish(State.CLOSED)

    private fun start() = apply {
        Thread({
            var watch: Thread? = null
            try {
                if (stopped) return@Thread
                val route = LocalRoute(manager)
                watch = Thread({ monitor(route) }, "link-watch").apply { start() }
                if (game != null) serve(route, game) else join(route)
            } catch (_: Exception) {
                // Do not log invitations, endpoints, payloads or provider exceptions.
            } finally {
                finish(State.FAILED)
                watch?.interrupt()
            }
        }, "link-lan").start()
    }

    // Bounds aggregate time even when a peer trickles bytes or stops reading.
    private fun monitor(route: LocalRoute) {
        try {
            while (!stopped) {
                Thread.sleep(250)
                val socket = current
                route.verify(socket?.inetAddress as? Inet4Address)
                if (socket != null && System.nanoTime() >= deadline && current === socket) socket.close()
            }
        } catch (_: Exception) {
            finish(State.FAILED)
        }
    }

    private fun serve(route: LocalRoute, name: String) {
        LanWire.id(name)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val alias = roomAliases.acquire({ store.aliases().toList() }, store::deleteEntry)
        try {
            if (stopped) return
            val identity = serverIdentity(alias, store)
            val tls = SSLContext.getInstance("TLS").apply { init(arrayOf(identity), null, null) }
            ServerSocket().use { server ->
                listener = server
                if (stopped) return
                server.bind(InetSocketAddress(route.address, 0), 1)
                server.soTimeout = 1000
                invitation = LanTicket(route.address, server.localPort, identity.pin, secret).encode()
                transition(State.WAITING)
                while (!stopped) {
                    val raw = try { server.accept() } catch (_: SocketTimeoutException) { continue }
                    try {
                        raw.use {
                            val peer = it.inetAddress as Inet4Address
                            route.verify(peer)
                            check(it.localAddress == route.address)
                            exchange(it, tls, secret)
                        }
                    } catch (_: Exception) {
                        // Drop malformed, unauthenticated or disconnected clients.
                    } finally {
                        current = null
                        pending = null
                        transition(State.WAITING)
                        remote.clear()
                        frame.set(null)
                    }
                    if (!stopped) Thread.sleep(500)
                }
            }
        } finally {
            secret.fill(0)
            invitation = null
            roomAliases.release(alias, store::deleteEntry)
        }
    }

    private fun join(route: LocalRoute) {
        val ticket = LanTicket.parse(checkNotNull(code))
        try {
            route.verify(ticket.address)
            val tls = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(LanPin(ticket.pin)), null)
            }
            Socket().use {
                route.network.bindSocket(it)
                it.bind(InetSocketAddress(route.address, 0))
                deadline = System.nanoTime() + 5_000_000_000L
                current = it
                check(!stopped)
                it.connect(InetSocketAddress(ticket.address, ticket.port), 5000)
                exchange(it, tls, ticket.secret)
            }
        } finally {
            ticket.secret.fill(0)
        }
    }

    private fun exchange(raw: Socket, tls: SSLContext, secret: ByteArray) {
        deadline = System.nanoTime() + 5_000_000_000L
        current = raw
        check(!stopped)
        raw.tcpNoDelay = true
        val ip = checkNotNull(raw.inetAddress.hostAddress)
        val socket = tls.socketFactory.createSocket(raw, ip, raw.port, true) as SSLSocket
        socket.use {
            it.useClientMode = game == null
            LanWire.configure(it)
            it.soTimeout = 5000
            it.startHandshake()
            val input = DataInputStream(it.inputStream)
            val output = DataOutputStream(it.outputStream)
            if (game != null) {
                LanWire.authenticate(input, secret)
                deadline = System.nanoTime() + 120_000_000_000L
                val request = Request(ip)
                pending = request
                transition(State.APPROVAL)
                while (!stopped && !raw.isClosed && request.answer.get() == null) Thread.sleep(50)
                pending = null
                check(!stopped && !raw.isClosed && request.answer.get() == true)
                LanWire.welcome(output, game)
            } else {
                LanWire.hello(output, secret)
                transition(State.APPROVAL)
                deadline = System.nanoTime() + 125_000_000_000L
                it.soTimeout = 125000
                platform = LanWire.receiveWelcome(input)
            }
            it.soTimeout = 3000
            transition(State.CONNECTED)
            stream(input, output, checkNotNull(platform))
        }
    }

    private fun stream(input: DataInputStream, output: DataOutputStream, name: String) {
        val buffer = ByteArray(2 * 256 * 384)
        var sequence = 0
        while (!stopped) {
            val start = System.nanoTime()
            deadline = start + 3_000_000_000L
            if (game != null) {
                LanWire.sendFrame(output, sequence, frame.getAndSet(null), buffer)
                remote.update(LanWire.receiveInput(input, sequence, name))
            } else {
                LanWire.receiveFrame(input, sequence, name, buffer)?.let {
                    checkNotNull(onFrame).invoke(it.pixels, it.width, it.height)
                }
                LanWire.sendInput(output, sequence, local.read())
            }
            check(sequence++ < Int.MAX_VALUE)
            val delay = (16_666_667L - (System.nanoTime() - start)) / 1_000_000L
            if (delay > 0) Thread.sleep(delay)
        }
    }
}

/** A brief tap survives at least one poll. Stale input cannot stay held. */
internal class LanKeys {
    private var held = 0
    private val pen = LinkPen()
    private var taps = 0
    private var until = Long.MIN_VALUE

    @Synchronized fun update(input: LanTransport.Input, now: Long = System.nanoTime()) {
        if (now >= until) clear()
        taps = taps or (input.buttons and held.inv())
        held = input.buttons
        pen.update(input.pen)
        until = now + 350_000_000L
    }

    @Synchronized fun read(now: Long = System.nanoTime()): LanTransport.Input {
        if (now >= until) clear()
        return LanTransport.Input(held or taps, pen.read()).also { taps = 0 }
    }

    @Synchronized fun clear() {
        held = 0
        pen.clear()
        taps = 0
        until = Long.MIN_VALUE
    }
}

private class LocalRoute(private val cm: ConnectivityManager) {
    val network: Network = checkNotNull(cm.activeNetwork)
    private fun properties() = checkNotNull(cm.getLinkProperties(network))
    private val local = properties().linkAddresses.first {
        it.address is Inet4Address && it.address.isSiteLocalAddress
    }
    val address = local.address as Inet4Address

    init { verify(null) }

    fun verify(peer: Inet4Address?) {
        check(cm.activeNetwork == network)
        val caps = checkNotNull(cm.getNetworkCapabilities(network))
        check(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        check(!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        check(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        val link = properties()
        check(local in link.linkAddresses && local.prefixLength in 1..30)
        if (peer == null) return
        check(LanTicket.direct(address, local.prefixLength, peer))
        val matches = link.routes.filter { it.matches(peer) }
        val prefix = matches.maxOf { it.destination.prefixLength }
        check(prefix >= local.prefixLength)
        check(matches.filter { it.destination.prefixLength == prefix }.all {
            it.gateway?.isAnyLocalAddress != false && it.getInterface() == link.interfaceName
        })
    }
}

/** Binary IPv4 plus port, full SHA-256 SPKI pin and 128-bit bearer ticket.
 * Enter out-of-band. The bearer goes on the wire only inside pinned TLS. */
internal class LanTicket(
    val address: Inet4Address, val port: Int, val pin: ByteArray, val secret: ByteArray
) {
    init {
        require(address.isSiteLocalAddress && port in 1024..65535)
        require(pin.size == 32 && secret.size == 16)
    }
    fun encode(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteBuffer.allocate(54).put(address.address).putShort(port.toShort()).put(pin).put(secret).array()
    )

    companion object {
        fun parse(code: String): LanTicket {
            require(code.length in 72..100)
            val compact = code.replace(" ", "")
            require(compact.length == 72 && '=' !in compact)
            val bytes = ByteBuffer.wrap(Base64.getUrlDecoder().decode(compact))
            val ip = ByteArray(4).also { bytes.get(it) }
            return LanTicket(
                InetAddress.getByAddress(ip) as Inet4Address, bytes.short.toInt() and 65535,
                ByteArray(32).also { bytes.get(it) }, ByteArray(16).also { bytes.get(it) },
            )
        }

        fun direct(local: Inet4Address, prefix: Int, peer: Inet4Address): Boolean {
            if (prefix !in 1..30 || !local.isSiteLocalAddress || !peer.isSiteLocalAddress || local == peer) return false
            val mask = -1 shl (32 - prefix)
            val self = ByteBuffer.wrap(local.address).int
            val other = ByteBuffer.wrap(peer.address).int
            val host = other and mask.inv()
            return (self and mask) == (other and mask) && host != 0 && host != mask.inv()
        }
    }
}

// App-private AndroidKeyStore namespace. The game service and all hosts run in the same process.
// A force-stop skips finally. Reclaim only previous room UUIDs on the next host, never a live room.
private val roomAliases = LanRoomAliases()

internal class LanRoomAliases {
    private val active = mutableSetOf<String>()
    private val room = Regex("ga-local-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    @Synchronized fun acquire(list: () -> List<String>, delete: (String) -> Unit): String {
        val existing = list()
        existing.filter { it !in active && room.matches(it) }.forEach(delete)
        val alias = "ga-local-" + UUID.randomUUID()
        check(alias !in existing && active.add(alias))
        return alias
    }

    @Synchronized fun release(alias: String, delete: (String) -> Unit) {
        if (active.remove(alias)) delete(alias)
    }
}

private fun serverIdentity(alias: String, store: KeyStore): LanIdentity {
    val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
    val now = System.currentTimeMillis()
    generator.initialize(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setCertificateNotBefore(Date(now - 86_400_000L))
            .setCertificateNotAfter(Date(now + 86_400_000L))
            // Conscrypt signs an already hashed TLS transcript. Authorize that operation only on
            // this ephemeral EC identity. Certificate pinning and negotiated TLS hashes are unchanged.
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            .build()
    )
    val pair = generator.generateKeyPair()
    return LanIdentity(pair.private, store.getCertificate(alias) as X509Certificate)
}

internal class LanIdentity(private val key: PrivateKey, private val cert: X509Certificate) : X509ExtendedKeyManager() {
    val pin: ByteArray = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
    override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = null
    override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = null
    override fun getServerAliases(type: String?, issuers: Array<out Principal>?) =
        if (type == "EC") arrayOf("seat") else null
    override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
        getServerAliases(type, issuers)?.firstOrNull()
    override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) =
        chooseServerAlias(type, issuers, null)
    override fun getCertificateChain(alias: String?) = if (alias == "seat") arrayOf(cert) else null
    override fun getPrivateKey(alias: String?) = if (alias == "seat") key else null
}

internal class LanPin(private val expected: ByteArray) : X509TrustManager {
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("No client certificates")
    }
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.singleOrNull() ?: throw CertificateException("Expected one room certificate")
        val actual = MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded)
        if (!MessageDigest.isEqual(actual, expected)) throw CertificateException("Room identity mismatch")
        leaf.checkValidity()
        try {
            leaf.verify(leaf.publicKey)
        } catch (e: java.security.GeneralSecurityException) {
            throw CertificateException("Invalid room certificate", e)
        }
    }
}

internal class Picture(val pixels: IntArray, val width: Int, val height: Int)

/** Lockstep request/reply at most once per tick. Lengths, direction and
 * sequence are checked before reading payloads. No remote allocation sizes. */
internal object LanWire {
    private const val MAGIC = 0x47414c31
    private const val HELLO = 1
    private const val WELCOME = 2
    private const val FRAME = 3
    private const val PING = 4
    private const val INPUT = 5
    private val systems = listOf("GB", "GBA", "NDS")
    private val suites = setOf(
        "TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256",
        "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256", "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384",
    )

    fun configure(socket: SSLSocket) {
        val protocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
        val approved = socket.supportedCipherSuites.filter { it in suites }
        require(protocols.isNotEmpty() && approved.isNotEmpty())
        socket.enabledProtocols = protocols.toTypedArray()
        socket.enabledCipherSuites = approved.toTypedArray()
    }

    fun id(platform: String) = systems.indexOf(platform).also { require(it >= 0) }

    fun dimensions(platform: String, w: Int, h: Int) = when (platform) {
        "GB" -> w == 160 && h == 144
        "GBA" -> w == 240 && h == 160
        "NDS" -> w == 256 && h == 384
        else -> false
    }

    fun validInput(platform: String?, buttons: Int, pen: Int): Boolean = when (platform) {
        "GB" -> buttons in 0..255 && pen == -1
        "GBA" -> buttons in 0..1023 && pen == -1
        "NDS" -> buttons in 0..4095 && pen in -1 until 256 * 192
        else -> false
    }

    private fun header(out: DataOutputStream, type: Int, size: Int, seq: Int) {
        out.writeInt(MAGIC)
        out.writeShort(1)
        out.writeShort(type)
        out.writeInt(size)
        out.writeInt(seq)
    }

    private fun checkHeader(input: DataInputStream, type: Int, size: Int, seq: Int) {
        require(input.readInt() == MAGIC && input.readUnsignedShort() == 1)
        require(input.readUnsignedShort() == type && input.readInt() == size && input.readInt() == seq)
    }

    fun hello(out: DataOutputStream, secret: ByteArray) {
        require(secret.size == 16)
        header(out, HELLO, 16, 0)
        out.write(secret)
        out.flush()
    }

    fun authenticate(input: DataInputStream, secret: ByteArray) {
        checkHeader(input, HELLO, 16, 0)
        val received = ByteArray(16)
        try {
            input.readFully(received)
            require(MessageDigest.isEqual(secret, received))
        } finally {
            received.fill(0)
        }
    }

    fun welcome(out: DataOutputStream, platform: String) {
        header(out, WELCOME, 1, 0)
        out.writeByte(id(platform))
        out.flush()
    }

    fun receiveWelcome(input: DataInputStream): String {
        checkHeader(input, WELCOME, 1, 0)
        return requireNotNull(systems.getOrNull(input.readUnsignedByte()))
    }

    fun sendInput(out: DataOutputStream, seq: Int, keys: LanTransport.Input) {
        header(out, INPUT, 8, seq)
        out.writeInt(keys.buttons)
        out.writeInt(keys.pen)
        out.flush()
    }

    fun receiveInput(input: DataInputStream, seq: Int, platform: String): LanTransport.Input {
        checkHeader(input, INPUT, 8, seq)
        val buttons = input.readInt()
        val pen = input.readInt()
        require(validInput(platform, buttons, pen))
        return LanTransport.Input(buttons, pen)
    }

    fun sendFrame(out: DataOutputStream, seq: Int, frame: Picture?, buffer: ByteArray) {
        if (frame == null) {
            header(out, PING, 0, seq)
        } else {
            val size = frame.width * frame.height
            require(size == frame.pixels.size && size in 1..(256 * 384))
            header(out, FRAME, 4 + size * 2, seq)
            out.writeShort(frame.width)
            out.writeShort(frame.height)
            for (i in 0 until size) {
                val rgb = frame.pixels[i]
                val v = ((rgb ushr 8) and 0xf800) or ((rgb ushr 5) and 0x7e0) or ((rgb ushr 3) and 31)
                buffer[2*i] = (v ushr 8).toByte()
                buffer[2*i+1] = v.toByte()
            }
            out.write(buffer, 0, size * 2)
        }
        out.flush()
    }

    fun receiveFrame(input: DataInputStream, seq: Int, platform: String, buffer: ByteArray): Picture? {
        require(input.readInt() == MAGIC && input.readUnsignedShort() == 1)
        val type = input.readUnsignedShort()
        val length = input.readInt()
        require(input.readInt() == seq)
        if (type == PING && length == 0) return null
        require(type == FRAME && length in 4..(4 + 2 * 256 * 384))
        val w = input.readUnsignedShort()
        val h = input.readUnsignedShort()
        require(dimensions(platform, w, h) && length == 4 + 2 * w * h)
        input.readFully(buffer, 0, length - 4)
        val pixels = IntArray(w * h) { i ->
            val v = ((buffer[2*i].toInt() and 255) shl 8) or (buffer[2*i+1].toInt() and 255)
            val r = v ushr 11
            val g = (v ushr 5) and 63
            val b = v and 31
            -0x1000000 or ((r * 255 / 31) shl 16) or ((g * 255 / 63) shl 8) or (b * 255 / 31)
        }
        return Picture(pixels, w, h)
    }
}
