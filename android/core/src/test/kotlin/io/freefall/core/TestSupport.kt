package io.freefall.core

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** A scripted transport: [incoming] is what the "brain" says, [sentText] what the client sent. */
class MemTransport : Transport {
    val incoming = LinkedBlockingQueue<Incoming>()
    val sentText = ArrayList<String>()
    val sentBinary = ArrayList<ByteArray>()
    var reason: String? = null
    override fun sendText(text: String) { sentText.add(text) }
    override fun sendBinary(bytes: ByteArray) { sentBinary.add(bytes) }
    override fun recv(timeoutMs: Long): Incoming? = incoming.poll(timeoutMs, TimeUnit.MILLISECONDS)
    override fun closeReason(): String? = reason
    fun brainSays(type: String, data: Any?, session: String? = "s1") {
        incoming.add(Incoming.Text(Protocol.encode(type, session, 0.0, 1, data)))
    }
    fun sentTypes(): List<String> = sentText.map { Json.parse(it).obj()!!.str("type")!! }
    fun sent(type: String): List<JObj> = sentText.map { Json.parse(it).obj()!! }.filter { it.str("type") == type }.map { it["data"].obj()!! }
}

fun jpeg(w: Int, h: Int): ByteArray {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, (x * 255 / w shl 16) or (y * 255 / h shl 8) or 0x40)
    return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
}

class FakeCapture(val w: Int = 540, val h: Int = 1170) : CaptureBackend {
    private val bytes = jpeg(w, h)
    override fun displays() = listOf(DisplayInfo(1, w.toDouble(), h.toDouble(), 1.0))
    override fun region() = doubleArrayOf(0.0, 0.0, w.toDouble(), h.toDouble())
    override fun grab() = Frame(w, h, bytes)
}

class FakeAx(var nodes: List<AxNode> = defaultNodes()) : AxBackend {
    val acted = ArrayList<Pair<AxElement, AxAction>>()
    var focused: AxFocus? = null
    override fun focus(): AxFocus? = focused
    override fun tree(frameW: Int, frameH: Int, region: DoubleArray) = nodes
    override fun act(el: AxElement, action: AxAction): String { acted.add(el to action); return "ax-action" }

    companion object {
        fun defaultNodes() = listOf(
            AxNode("button", title = "Send", x = 400, y = 1000, w = 100, h = 80),
            AxNode("field", placeholder = "Message", x = 20, y = 1000, w = 360, h = 80),
            AxNode("field", label = "Password", secure = true, x = 20, y = 500, w = 300, h = 60),
            AxNode("text", title = "Hello", x = 20, y = 100, w = 200, h = 40),
        )
    }
}

class FakeInput : InputBackend {
    override val name = "fake-touch"
    val posted = ArrayList<List<Act>>()
    var fail: String? = null
    var heldNow = ArrayList<String>()
    override fun post(acts: List<Act>, mode: Mode): String {
        fail?.let { throw InputException(it) }
        posted.add(acts)
        return "fake-gesture"
    }
    override fun held() = heldNow
    override fun releaseAll(): List<String> { val h = ArrayList(heldNow); heldNow.clear(); return h }
    override fun letGo(): List<String> = releaseAll()
}

class FakeDevice : DeviceBackend {
    val opened = ArrayList<String>()
    override fun openApp(name: String): String { opened.add(name); return "launch-intent" }
}

class Fakes {
    val capture = FakeCapture(); val ax = FakeAx(); val input = FakeInput(); val device = FakeDevice()
    val backends get() = Backends(capture, ax, input, device)
}

/** java.net.http WebSocket as a [Transport] (JVM only; the phone uses OkHttp). */
class JdkWsTransport(url: String, timeoutMs: Long = 5000) : Transport {
    private val inbox = LinkedBlockingQueue<Incoming>()
    private val ws: WebSocket
    @Volatile private var reason: String? = null

    init {
        val text = StringBuilder()
        val bin = ByteArrayOutputStream()
        ws = HttpClient.newHttpClient().newWebSocketBuilder()
            .connectTimeout(java.time.Duration.ofMillis(timeoutMs))
            .buildAsync(URI.create(url), object : WebSocket.Listener {
                override fun onText(w: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    text.append(data)
                    if (last) { inbox.add(Incoming.Text(text.toString())); text.setLength(0) }
                    w.request(1); return null
                }
                override fun onBinary(w: WebSocket, data: java.nio.ByteBuffer, last: Boolean): CompletionStage<*>? {
                    val b = ByteArray(data.remaining()); data.get(b); bin.write(b)
                    if (last) { inbox.add(Incoming.Binary(bin.toByteArray())); bin.reset() }
                    w.request(1); return null
                }
                override fun onClose(w: WebSocket, code: Int, r: String): CompletionStage<*>? {
                    reason = r.ifEmpty { null }; inbox.add(Incoming.Closed); return null
                }
                override fun onError(w: WebSocket, error: Throwable) { reason = error.message; inbox.add(Incoming.Closed) }
            }).get(timeoutMs, TimeUnit.MILLISECONDS)
        ws.request(1)
    }

    override fun sendText(text: String) { ws.sendText(text, true).get(5, TimeUnit.SECONDS) }
    override fun sendBinary(bytes: ByteArray) { ws.sendBinary(java.nio.ByteBuffer.wrap(bytes), true).get(5, TimeUnit.SECONDS) }
    override fun recv(timeoutMs: Long): Incoming? = inbox.poll(timeoutMs, TimeUnit.MILLISECONDS)
    override fun closeReason(): String? = reason
    fun close() { try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye") } catch (_: Exception) {} }
}
