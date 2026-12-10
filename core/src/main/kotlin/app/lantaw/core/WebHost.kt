package app.lantaw.core

import org.java_websocket.WebSocket
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.exceptions.WebsocketNotConnectedException
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** How a browser shows the screen, best first. */
enum class ViewMode(val wire: String) {
    /** WebRTC. */
    SMOOTH("smooth"),

    /** H.264 in fragmented MP4 over the WebSocket, played with Media Source Extensions. */
    COMPATIBLE("compatible"),

    /** A stream of JPEG pictures. Works without JavaScript. */
    BASIC("basic");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value }
    }
}

/**
 * The web server on the phone that turns a TV or laptop browser into a receiver.
 * It serves the receiver page over HTTP and talks to it over a WebSocket.
 *
 * A browser must enter the code shown on the phone, and then gets a session token.
 * Only one browser can watch at a time. Listener calls arrive on network threads,
 * in order.
 */
class WebHost(
    private val assets: (String) -> ByteArray,
    private val pairing: PairingManager,
    private val listener: Listener,
    private val requestedHttpPort: Int = HTTP_PORT,
    private val requestedWsPort: Int = HTTP_PORT + 1,
) {
    interface Listener {
        /** A browser is ready to receive in [mode]. Replaces any earlier viewer. */
        fun onViewer(mode: ViewMode)
        fun onViewerGone()

        /** WebRTC answer and candidates from the browser. */
        fun onMessage(message: Message)
    }

    private sealed class Viewer {
        abstract fun close()

        class Socket(val connection: WebSocket) : Viewer() {
            override fun close() = connection.close()
        }

        class Pictures : Viewer() {
            private var latest: ByteArray? = null
            private var version = 0
            var closed = false
                private set

            @Synchronized
            fun offer(jpeg: ByteArray) {
                latest = jpeg
                version++
                (this as Object).notifyAll()
            }

            /** Waits briefly for a picture newer than [seen]; otherwise repeats the last one. */
            @Synchronized
            fun next(seen: Int): Pair<Int, ByteArray?> {
                if (version == seen && !closed) (this as Object).wait(1_000)
                return version to latest
            }

            @Synchronized
            override fun close() {
                closed = true
                (this as Object).notifyAll()
            }
        }
    }

    private var viewer: Viewer? = null
    private var sessionToken: String? = null

    private var http: ServerSocket? = null
    private val workers = Executors.newCachedThreadPool()
    private val slots = Semaphore(MAX_REQUESTS)
    private val wsStarted = CountDownLatch(1)
    @Volatile private var wsError: Exception? = null

    var httpPort = 0
        private set
    var wsPort = 0
        private set

    private val sockets = object : WebSocketServer(
        InetSocketAddress(requestedWsPort), 1, listOf(Draft_6455(emptyList(), MAX_FRAME_BYTES)),
    ) {
        override fun onStart() {
            wsStarted.countDown()
        }

        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) = Unit

        override fun onMessage(conn: WebSocket, text: String) = handle(conn, text)

        override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {
            release { it is Viewer.Socket && it.connection === conn }
        }

        override fun onError(conn: WebSocket?, ex: Exception) {
            if (conn == null && wsStarted.count > 0) {
                wsError = ex
                wsStarted.countDown()
            }
        }
    }.apply {
        isReuseAddr = true
        connectionLostTimeout = 10
    }

    /** @throws IOException if the ports cannot be opened. */
    fun start() {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(requestedHttpPort))
        http = server
        httpPort = server.localPort

        sockets.start()
        if (!wsStarted.await(5, TimeUnit.SECONDS) || wsError != null) {
            stop()
            throw IOException("Could not open the WebSocket port", wsError)
        }
        wsPort = sockets.port

        workers.execute { accept(server) }
    }

    fun stop() {
        synchronized(this) {
            sessionToken = null
            (viewer as? Viewer.Socket)?.connection?.let { if (it.isOpen) it.send(Message.Bye.encode()) }
            viewer?.close()
            viewer = null
        }
        http?.close()
        http = null
        sockets.stop(500)
        workers.shutdownNow()
    }

    /** Sends a signaling message to a [ViewMode.SMOOTH] viewer. */
    fun send(message: Message) = withSocket { it.send(message.encode()) }

    /** Tells a [ViewMode.COMPATIBLE] viewer that a new video starts, with this codec. */
    fun startVideo(codec: String) = withSocket {
        it.send(JSONObject().put("type", "video").put("codec", codec).toString())
    }

    fun sendVideo(data: ByteArray) = withSocket { it.send(data) }

    /** True while the network is behind, so the caller should skip video. */
    fun videoIsBacklogged(): Boolean =
        synchronized(this) { (viewer as? Viewer.Socket)?.connection?.hasBufferedData() == true }

    fun sendPicture(jpeg: ByteArray) {
        synchronized(this) { viewer as? Viewer.Pictures }?.offer(jpeg)
    }

    private fun withSocket(block: (WebSocket) -> Unit) {
        val connection = synchronized(this) { (viewer as? Viewer.Socket)?.connection } ?: return
        try {
            if (connection.isOpen) block(connection)
        } catch (e: WebsocketNotConnectedException) {
            // It closed just now; onClose reports that.
        }
    }

    // ---- Pairing ----

    private sealed class Admission {
        data class Ok(val token: String) : Admission()
        data class No(val reason: RejectReason) : Admission()
    }

    @Synchronized
    private fun admit(code: String?, token: String?): Admission {
        if (!token.isNullOrEmpty()) {
            val current = sessionToken
            return if (current != null && same(current, token)) {
                Admission.Ok(current)
            } else {
                Admission.No(RejectReason.NOT_REMEMBERED)
            }
        }
        // Check "busy" first so a refused browser does not use up the code.
        if (viewer != null) return Admission.No(RejectReason.BUSY)
        val hello = Message.Hello("browser", "Browser", AuthMethod.PIN, code.orEmpty())
        return when (val result = pairing.authenticate(hello, "")) {
            is AuthResult.Accepted -> {
                val fresh = result.newSecret!!
                sessionToken = fresh
                Admission.Ok(fresh)
            }
            is AuthResult.Denied -> Admission.No(result.reason)
        }
    }

    @Synchronized
    private fun watch(next: Viewer, mode: ViewMode) {
        val previous = viewer
        viewer = next
        previous?.close()
        listener.onViewer(mode)
    }

    @Synchronized
    private fun release(matches: (Viewer) -> Boolean) {
        val current = viewer ?: return
        if (!matches(current)) return
        viewer = null
        current.close()
        listener.onViewerGone()
    }

    // ---- WebSocket ----

    private fun handle(conn: WebSocket, text: String) {
        val paired = conn.getAttachment<Boolean>() == true
        if (paired) {
            if (synchronized(this) { (viewer as? Viewer.Socket)?.connection } !== conn) return
            when (val message = Message.decode(text)) {
                is Message.Answer, is Message.Ice -> listener.onMessage(message)
                Message.Bye -> release { it is Viewer.Socket && it.connection === conn }
                else -> Unit
            }
            return
        }

        val hello = try {
            JSONObject(text).takeIf { it.getString("type") == "hello" }
        } catch (e: JSONException) {
            null
        }
        val mode = hello?.let { ViewMode.fromWire(it.optString("mode")) }
        if (hello == null || mode == null || mode == ViewMode.BASIC) {
            conn.close()
            return
        }
        synchronized(this) {
            when (val admission = admit(hello.optString("code"), hello.optString("token"))) {
                is Admission.Ok -> {
                    conn.setAttachment(true)
                    conn.send(JSONObject().put("type", "welcome").put("token", admission.token).toString())
                    watch(Viewer.Socket(conn), mode)
                }
                is Admission.No -> {
                    conn.send(Message.Rejected(admission.reason).encode())
                    conn.close()
                }
            }
        }
    }

    // ---- HTTP ----

    private fun accept(server: ServerSocket) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                break
            }
            if (!slots.tryAcquire()) {
                socket.close()
                continue
            }
            workers.execute {
                try {
                    socket.use { serve(it) }
                } catch (e: IOException) {
                    // The browser went away.
                } catch (e: InterruptedException) {
                    // Shutting down.
                } finally {
                    slots.release()
                }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 5_000
        val requestLine = readRequestHead(socket.getInputStream()) ?: return
        val parts = requestLine.split(' ')
        val out = socket.getOutputStream()
        if (parts.size < 2 || parts[0] != "GET") {
            respond(out, "405 Method Not Allowed", "text/plain", ByteArray(0))
            return
        }
        val path = parts[1].substringBefore('?')
        val query = parseQuery(parts[1].substringAfter('?', ""))

        when (path) {
            "/" -> respond(out, "200 OK", HTML, page("index.html", "{{WS_PORT}}" to wsPort.toString()))
            "/app.js" -> respond(out, "200 OK", "application/javascript", assets("app.js"))
            "/board.js" -> respond(out, "200 OK", "application/javascript", assets("board.js"))
            "/basic" -> basicPage(out, query["code"], query["s"])
            "/stream.mjpg" -> pictureStream(socket, out, query["s"])
            else -> respond(out, "404 Not Found", "text/plain", ByteArray(0))
        }
    }

    private fun basicPage(out: OutputStream, code: String?, token: String?) {
        when (val admission = admit(code, token)) {
            is Admission.Ok ->
                respond(out, "200 OK", HTML, page("basic.html", "{{TOKEN}}" to admission.token))
            is Admission.No -> {
                val message = when (admission.reason) {
                    RejectReason.LOCKED -> "Too many tries. Wait half a minute, then use the new code."
                    RejectReason.BUSY -> "Another screen is already connected."
                    RejectReason.NOT_REMEMBERED -> "Please enter the code shown on the phone."
                    else -> "That code did not match. Check your phone and try again."
                }
                respond(out, "200 OK", HTML, page("retry.html", "{{MESSAGE}}" to message))
            }
        }
    }

    private fun pictureStream(socket: Socket, out: OutputStream, token: String?) {
        val pictures = Viewer.Pictures()
        synchronized(this) {
            val current = sessionToken
            if (current == null || token == null || !same(current, token)) {
                respond(out, "403 Forbidden", "text/plain", ByteArray(0))
                return
            }
            watch(pictures, ViewMode.BASIC)
        }
        try {
            socket.soTimeout = 0
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            var seen = 0
            while (!pictures.closed) {
                val (version, jpeg) = pictures.next(seen)
                seen = version
                if (jpeg == null || pictures.closed) continue
                out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray())
                out.write(jpeg)
                out.write("\r\n".toByteArray())
                out.flush()
            }
        } finally {
            release { it === pictures }
        }
    }

    private fun page(name: String, replacement: Pair<String, String>) =
        String(assets(name), Charsets.UTF_8).replace(replacement.first, replacement.second).toByteArray()

    private fun respond(out: OutputStream, status: String, type: String, body: ByteArray) {
        out.write(
            ("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray(),
        )
        out.write(body)
        out.flush()
    }

    /** Reads the request line and discards the headers. Null if too long or cut off. */
    private fun readRequestHead(input: InputStream): String? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0 || head.length >= MAX_HEAD_BYTES) return null
            head.append(byte.toChar())
        }
        return head.substring(0, head.indexOf("\r\n"))
    }

    private fun parseQuery(query: String): Map<String, String> = query.split('&')
        .filter { it.contains('=') }
        .associate {
            val value = try {
                URLDecoder.decode(it.substringAfter('='), "UTF-8")
            } catch (e: IllegalArgumentException) {
                ""
            }
            it.substringBefore('=') to value
        }

    private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        const val HTTP_PORT = 8080
        private const val HTML = "text/html; charset=utf-8"
        private const val MAX_FRAME_BYTES = 128 * 1024
        private const val MAX_HEAD_BYTES = 8 * 1024
        private const val MAX_REQUESTS = 16
    }
}
