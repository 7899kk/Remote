package dev.signal.remote.protocol.samsung

import dev.signal.remote.protocol.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class SamsungPinClient(private val address: String, private val http: OkHttpClient) : TvRemoteController {
    private val lock = Any()
    private var closed = false
    @Volatile private var socket: WebSocket? = null
    @Volatile private var token: LegacyToken? = null

    override suspend fun pair(onPrompt: suspend (PairingPrompt) -> Unit, requestCode: suspend () -> String): Credentials {
        val pinPage = url(8080, "ws/apps/CloudPINPage")
        val status = request(pinPage)
        val state = Regex("<(?:[\\w-]+:)?state>\\s*([\\w-]+)\\s*</", RegexOption.IGNORE_CASE)
            .find(status)?.groupValues?.get(1) ?: throw TvUnreachable()
        if (state.equals("stopped", ignoreCase = true)) request(pinPage, "POST", "pin4")
        onPrompt(PairingPrompt.SamsungPin)
        val proof = try {
            withTimeout(60_000) {
                var verified: SamsungPinExchange.Proof? = null
                while (verified == null) {
                    val pin = requestCode().trim()
                    if (pin.matches(Regex("[0-9]{4}"))) {
                        val challenge = SamsungPinExchange.Challenge(pin)
                        request(pairingUrl(0).newBuilder().addQueryParameter("type", "1").build())
                        val result = exchange(1, JSONObject().put("GeneratorServerHello", challenge.hello()))
                        val hello = result.optString("GeneratorClientHello")
                        verified = if (hello.matches(Regex("[A-Fa-f0-9]{336,848}"))) {
                            try {
                                challenge.verify(hello)
                            } catch (_: IncorrectCode) {
                                null
                            }
                        } else null
                    }
                    if (verified == null) onPrompt(PairingPrompt.SamsungPin)
                }
                verified
            }
        } catch (_: TimeoutCancellationException) {
            throw CodeExpired()
        }
        val ack = exchange(2, JSONObject().put("request_id", "0").put("ServerAckMsg", proof.serverAck()))
        val session = ack.optInt("session_id", -1)
        if (session < 0 || !proof.verifyClientAck(ack.optString("ClientAckMsg"))) throw CodeExpired()
        try {
            request(url(8080, "ws/apps/CloudPINPage/run"), "DELETE")
        } catch (_: IOException) {
            // Closing the TV's PIN page is optional after the proof succeeds.
        }
        return Credentials(token = "$PREFIX${proof.token()}:$session")
    }

    override suspend fun connect(credentials: Credentials, onReady: suspend (Credentials) -> Unit) {
        val parts = credentials.token.removePrefix(PREFIX).split(':', limit = 2)
        val sessionId = parts.getOrNull(1)?.toIntOrNull() ?: throw PairingRejected()
        val key = parts[0].takeIf { it.matches(Regex("[0-9a-fA-F]{32}")) }?.let(::decodeHex) ?: throw PairingRejected()
        val handshake = request(url(8000, "socket.io/1/").newBuilder()
            .addQueryParameter("t", System.currentTimeMillis().toString()).build())
        val socketId = handshake.substringBefore(':').trim()
        if (!socketId.matches(Regex("[a-zA-Z0-9_-]{1,100}"))) throw IOException("TV returned an invalid connection ID")
        val opened = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        fun fail(error: Throwable) {
            opened.completeExceptionally(error)
            finished.completeExceptionally(error)
        }
        synchronized(lock) {
            if (closed) throw TvUnreachable()
            socket = http.newWebSocket(
                Request.Builder().url(url(8000, "socket.io/1/websocket/$socketId")).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (!webSocket.send("1::$NAMESPACE")) fail(TvUnreachable())
                        else opened.complete(Unit)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        when {
                            text.startsWith("2::") -> webSocket.send("2::")
                            text.startsWith("7::") && text.contains("unauthorized", ignoreCase = true) ->
                                fail(PairingRejected())
                            text.startsWith("0::") -> fail(IOException("TV closed the connection"))
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        fail(IOException("TV closed the connection"))
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        fail(IOException("TV closed the connection"))
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        fail(if (response?.code in listOf(401, 403)) PairingRejected() else t)
                    }
                }
            )
        }
        try {
            withTimeout(8_000) { opened.await() }
        } catch (_: TimeoutCancellationException) {
            throw TvUnreachable()
        }
        token = LegacyToken(key, sessionId)
        onReady(credentials)
        finished.await()
    }

    override fun sendKey(key: RemoteKey): Boolean {
        val credential = token ?: return false
        val body = JSONObject().put("plugin", "RemoteControl").put("param1", "uuid:12345")
            .put("param2", "Click").put("param3", key.samsung).put("param4", false)
            .put("api", "SendRemoteKey").put("version", "1.000")
        val payload = JSONObject().put("method", "POST").put("body", body).toString().encodeToByteArray()
        val encrypted = SamsungPinExchange.command(credential.key, payload)
        val bytes = encrypted.joinToString(",", "[", "]") { (it.toInt() and 255).toString() }
        val args = JSONArray().put(JSONObject().put("Session_Id", credential.session).put("body", bytes))
        val message = JSONObject().put("name", "callCommon").put("args", args)
        return socket?.send("5::$NAMESPACE:$message") == true
    }

    // The SPC companion namespace supports key clicks. SendInputString belongs to Tizen's modern channel.
    override val supportsText = false
    override fun sendText(text: String): Boolean = false

    override fun close() = synchronized(lock) {
        closed = true
        socket?.cancel()
        socket = null
        token = null
    }

    private fun url(port: Int, path: String) =
        HttpUrl.Builder().scheme("http").host(address).port(port).addPathSegments(path).build()

    private fun pairingUrl(step: Int) = url(8080, "ws/pairing").newBuilder()
        .addQueryParameter("step", step.toString()).addQueryParameter("app_id", "12345")
        .addQueryParameter("device_id", "7e509404-9d7c-46b4-8f6a-e2a9668ad184").build()

    private suspend fun exchange(step: Int, data: JSONObject): JSONObject {
        data.put("auth_type", "SPC")
        val payload = JSONObject().put("auth_Data", data).toString()
        val response = request(pairingUrl(step), "POST", payload)
        val wrapper = runCatching { JSONObject(response) }.getOrElse { return JSONObject() }
        return when (val auth = wrapper.opt("auth_data")) {
            is JSONObject -> auth
            is String -> runCatching { JSONObject(auth) }.getOrElse { JSONObject() }
            else -> wrapper
        }
    }

    private suspend fun request(url: HttpUrl, method: String = "GET", body: String? = null): String =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).method(method, body?.toRequestBody()).build()
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.code == 401 || it.code == 403) throw PairingRejected()
                            if (!it.isSuccessful) throw TvUnreachable()
                            val source = it.body?.source() ?: return@use ""
                            val buffer = Buffer()
                            while (buffer.size <= 65_536) {
                                if (source.read(buffer, 8192) < 0) return@use buffer.readUtf8()
                            }
                            throw IOException("TV sent an oversized response")
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    private data class LegacyToken(val key: ByteArray, val session: Int)

    companion object {
        const val PREFIX = "spc:"
        private const val NAMESPACE = "/com.samsung.companion"
    }
}
