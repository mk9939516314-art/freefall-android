package io.freefall.app

import io.freefall.core.Incoming
import io.freefall.core.Transport
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The WebSocket to the on-device brain (ws://127.0.0.1:8765/v1/session), blocking for one worker thread. */
class OkHttpTransport(url: String) : Transport {
    private val inbox = LinkedBlockingQueue<Incoming>()
    @Volatile private var reason: String? = null
    @Volatile private var open = false
    private val http = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    private val ws: WebSocket = http.newWebSocket(
        Request.Builder().url(url).build(),
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { open = true }
            override fun onMessage(webSocket: WebSocket, text: String) { inbox.add(Incoming.Text(text)) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { inbox.add(Incoming.Binary(bytes.toByteArray())) }
            override fun onClosing(webSocket: WebSocket, code: Int, r: String) { reason = r.ifEmpty { null }; webSocket.close(code, r) }
            override fun onClosed(webSocket: WebSocket, code: Int, r: String) { reason = reason ?: r.ifEmpty { null }; inbox.add(Incoming.Closed) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { reason = t.message; inbox.add(Incoming.Closed) }
        },
    )

    override fun sendText(text: String) { if (!ws.send(text)) throw IllegalStateException("brain connection closed") }
    override fun sendBinary(bytes: ByteArray) { if (!ws.send(bytes.toByteString())) throw IllegalStateException("brain connection closed") }
    override fun recv(timeoutMs: Long): Incoming? = inbox.poll(timeoutMs, TimeUnit.MILLISECONDS)
    override fun closeReason(): String? = reason

    fun close() { ws.close(1000, "bye"); http.dispatcher.executorService.shutdown() }
}
