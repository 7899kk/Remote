package dev.signal.remote.protocol.androidtv

import android.net.Network
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import dev.signal.remote.protocol.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.UUID
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

class AndroidTvRemoteClient(private val device: TvDevice, private val network: Network) : TvRemoteController {
    private val socketLock = Any()
    private var socket: Socket? = null
    private var transport: Socket? = null
    private var closed = false
    private val commands = Channel<ByteArray>(64)
    @Volatile private var ready = false
    @Volatile private var features = 0
    private val ime = AndroidTvInput()
    @Volatile private var audio: AndroidTvAudio? = null
    private val reportedVolume = MutableStateFlow<TvVolume?>(null)
    override val volume: Flow<TvVolume> = reportedVolume.filterNotNull()

    override suspend fun pair(
        onPrompt: suspend (PairingPrompt) -> Unit,
        requestCode: suspend () -> String
    ): Credentials = withContext(Dispatchers.IO) {
        val alias = "signal-tv-${UUID.randomUUID()}"
        var paired = false
        try {
            val identity = Identity.create(alias)
            val trust = TvTrust("")
            val connection = open(6467, trust, identity)
            try {
                val input = connection.inputStream.buffered()
                val output = connection.outputStream.buffered()
                fun send(tag: Int, payload: Proto.() -> Unit) =
                    output.writeFrame(proto { number(1, 2); number(2, 200); message(tag, payload) })
                fun expect(tag: Int) {
                    val reply = input.readFrame()
                    if (reply.number(2) == 402) throw IncorrectCode()
                    if (reply.number(2) != 200 || !reply.has(tag)) throw IOException("TV rejected the pairing handshake")
                }
                val encoding: Proto.() -> Unit = { number(1, 3); number(2, 6) }
                send(10) { string(1, "atvremote"); string(2, REMOTE_APP_NAME) }
                expect(11)
                send(20) { message(1, encoding); number(3, 1) }
                expect(20)
                send(30) { message(1, encoding); number(2, 1) }
                expect(31)
                val server = connection.session.peerCertificates.first() as X509Certificate
                onPrompt(PairingPrompt.HexCode)
                val secret = try {
                    withTimeout(60_000) {
                        var digest: ByteArray? = null
                        while (digest == null) {
                            try {
                                digest = pairingSecret(identity.certificate, server, requestCode())
                            } catch (_: IncorrectCode) {
                                onPrompt(PairingPrompt.HexCode)
                            }
                        }
                        digest
                    }
                } catch (_: TimeoutCancellationException) {
                    throw CodeExpired()
                }
                send(40) { bytes(1, secret) }
                try {
                    expect(41)
                } catch (_: EOFException) {
                    throw CodeExpired()
                } catch (_: SocketTimeoutException) {
                    throw CodeExpired()
                }
                paired = true
                Credentials(alias, trust.peerKey)
            } finally {
                release(connection)
            }
        } catch (error: CancellationException) {
            throw error
        } finally {
            if (!paired) runCatching { Identity.delete(alias) }
        }
    }

    override suspend fun connect(credentials: Credentials, onReady: suspend (Credentials) -> Unit): Unit =
        withContext(Dispatchers.IO) {
            val trust = TvTrust(credentials.fingerprint)
            val connection = try {
                open(6466, trust, Identity(credentials.identity))
            } catch (error: SSLException) {
                if (error.causedByTrustChange()) throw TrustChanged()
                if (error.isAuthorizationAlert()) throw PairingRejected()
                throw error
            }
            try {
                coroutineScope {
                    val input = connection.inputStream.buffered()
                    val output = connection.outputStream.buffered()
                    val writer = launch {
                        try {
                            for (command in commands) output.writeFrame(command)
                        } finally {
                            release(connection)
                        }
                    }
                    suspend fun activated() {
                        if (!ready && features and 2 != 0) {
                            connection.soTimeout = 48_000
                            ready = true
                            onReady(credentials)
                        }
                    }
                    try {
                        while (true) {
                            val frame = input.readFrame()
                            when {
                                frame.has(1) -> {
                                    features = (frame.message(1)?.number(1) ?: 0) and 103
                                    commands.send(proto {
                                        message(1) {
                                            number(1, features)
                                            message(2) {
                                                number(3, 1)
                                                string(4, "1")
                                                string(5, "atvremote")
                                                string(6, "1.0.0")
                                            }
                                        }
                                    })
                                }
                                frame.has(2) -> {
                                    commands.send(proto { message(2) { number(1, features) } })
                                    activated()
                                }
                                frame.has(8) -> {
                                    val identifier = frame.message(8)?.number(1) ?: 0
                                    commands.send(proto { message(9) { number(1, identifier) } })
                                }
                                frame.has(20) || frame.has(22) || frame.has(23) || frame.has(24) ->
                                    synchronized(ime) { ime.update(frame) }
                                frame.has(50) -> {
                                    val level = frame.message(50)
                                    audio = level?.let { AndroidTvAudio(it.number(1), it.number(4)) }
                                    // RemoteSetVolumeLevel: max = 6, level = 7, muted = 8.
                                    if (level != null && level.number(6) > 0) {
                                        reportedVolume.value = TvVolume(
                                            level.number(7), level.number(6), level.number(8) != 0
                                        )
                                    }
                                }
                                frame.has(40) -> activated()
                            }
                        }
                    } finally {
                        ready = false
                        writer.cancel()
                        release(connection)
                    }
                }
            } catch (error: SSLException) {
                if (error.isAuthorizationAlert()) throw PairingRejected()
                throw error
            }
        }

    override fun sendKey(key: RemoteKey): Boolean {
        if (!ready || features and 2 == 0) return false
        val command = if (key.isAudio && features and 64 != 0) audio?.adjustment(key) else null
        return commands.trySend(command ?: keyFrame(key)).isSuccess
    }

    override val supportsText: Boolean get() = features and 4 != 0

    override val supportsApps: Boolean get() = true

    override fun launchApp(app: TvApp): Boolean {
        if (!ready) return false
        // RemoteAppLinkLaunchRequest; deep links reach the app through the TV's intent resolver.
        val link = when (app) {
            TvApp.Netflix -> "https://www.netflix.com/title"
            TvApp.PrimeVideo -> "https://app.primevideo.com"
            TvApp.YouTube -> "https://www.youtube.com"
            TvApp.Hotstar -> "https://www.hotstar.com"
        }
        return commands.trySend(proto { message(90) { string(1, link) } }).isSuccess
    }

    override fun sendText(text: String): Boolean = editText(0, text)

    override fun editText(deleteCount: Int, insert: String): Boolean {
        if (!ready || !supportsText || deleteCount !in 0..2048 || insert.length > 2048) return false
        return synchronized(ime) {
            ime.edit(deleteCount, insert) { commands.trySend(it).isSuccess }
        }
    }

    private fun open(port: Int, trust: TvTrust, identity: Identity): SSLSocket {
        val transport = Socket()
        synchronized(socketLock) {
            adopt(transport)
            this.transport = transport
        }
        try {
            network.bindSocket(transport)
            transport.keepAlive = true
            transport.tcpNoDelay = true
            transport.soTimeout = 12_000
            transport.connect(InetSocketAddress(device.address, port), 5_000)
            if (Build.VERSION.SDK_INT >= 29) {
                // Linux TCP_KEEPIDLE, TCP_KEEPINTVL and TCP_KEEPCNT socket options.
                runCatching {
                    ParcelFileDescriptor.fromSocket(transport).use { descriptor ->
                        Os.setsockoptInt(descriptor.fileDescriptor, OsConstants.IPPROTO_TCP, 4, 12)
                        Os.setsockoptInt(descriptor.fileDescriptor, OsConstants.IPPROTO_TCP, 5, 12)
                        Os.setsockoptInt(descriptor.fileDescriptor, OsConstants.IPPROTO_TCP, 6, 3)
                    }
                }
            }
            val tls = trust.context(identity).socketFactory
                .createSocket(transport, device.address, port, true) as SSLSocket
            adopt(tls)
            tls.soTimeout = 12_000
            tls.startHandshake()
            return tls
        } catch (error: Exception) {
            synchronized(socketLock) { socket?.let(::release) }
            if (error is SocketTimeoutException) throw TvUnreachable()
            throw error
        }
    }

    private fun adopt(connection: Socket) = synchronized(socketLock) {
        if (closed) {
            connection.close()
            throw CancellationException()
        }
        socket = connection
    }

    private fun release(connection: Socket) = synchronized(socketLock) {
        if (socket === connection) {
            socket = null
            val raw = transport
            transport = null
            if (raw !== connection) runCatching { raw?.close() }
        }
        runCatching { connection.close() }
    }

    override fun close() {
        ready = false
        commands.close()
        synchronized(socketLock) {
            closed = true
            socket?.let(::release)
        }
    }
}

private fun SSLException.isAuthorizationAlert() = generateSequence<Throwable>(this) { it.cause }
    .any {
        val message = it.message.orEmpty().replace(' ', '_').lowercase()
        "certificate_required" in message || "certificate_revoked" in message ||
            "bad_certificate" in message || "access_denied" in message
    }

internal fun pairingSecret(client: X509Certificate, server: X509Certificate, rawCode: String): ByteArray {
    val code = rawCode.trim()
    if (!code.matches(Regex("[0-9a-fA-F]{6}"))) throw IncorrectCode()
    val hash = MessageDigest.getInstance("SHA-256")
    for (certificate in listOf(client, server)) {
        val key = certificate.publicKey as? RSAPublicKey ?: throw IOException("Unsupported TV pairing certificate")
        hash.update(key.modulus.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
        hash.update(key.publicExponent.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
    }
    hash.update(byteArrayOf(code.substring(2, 4).toInt(16).toByte(), code.substring(4, 6).toInt(16).toByte()))
    val secret = hash.digest()
    if (secret[0] != code.substring(0, 2).toInt(16).toByte()) throw IncorrectCode()
    return secret
}
