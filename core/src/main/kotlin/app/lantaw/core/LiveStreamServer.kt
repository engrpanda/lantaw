package app.lantaw.core

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Serves the live screen video to one TV's built-in player.
 *
 * Only the chosen TV's address is answered, and only with the random path in
 * [path]. The video itself is not encrypted.
 */
class LiveStreamServer(
    private val tvAddress: InetAddress,
    private val requestedPort: Int = 0,
) {
    private class Client {
        val queue = LinkedBlockingQueue<ByteArray>(QUEUE_FRAMES)

        /** Video can only start, or restart after falling behind, at a keyframe. */
        var waitingForKeyframe = true
    }

    private val token = ByteArray(12).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
    val path = "/live/$token.ts"

    private val clients = CopyOnWriteArrayList<Client>()
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val workers = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null
    private var muxer: MpegTs? = null

    var port = 0
        private set

    /** How many connections are receiving video right now. */
    val viewers: Int get() = clients.size

    /** @throws IOException if no port can be opened. */
    fun start() {
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(requestedPort))
        server = socket
        port = socket.localPort
        workers.execute { accept(socket) }
    }

    fun stop() {
        server?.close()
        server = null
        sockets.forEach { it.close() }
        workers.shutdownNow()
    }

    /** The encoder's settings, needed before any frame. */
    @Synchronized
    fun configure(sps: ByteArray, pps: ByteArray) {
        muxer = MpegTs(sps, pps)
    }

    @Synchronized
    fun send(frame: ByteArray, timeUs: Long, keyframe: Boolean) {
        val data = muxer?.frame(frame, timeUs, keyframe) ?: return
        for (client in clients) {
            if (client.waitingForKeyframe && !keyframe) continue
            client.waitingForKeyframe = !client.queue.offer(data)
            // Too far behind to be "live": throw the backlog away.
            if (client.waitingForKeyframe) client.queue.clear()
        }
    }

    private fun accept(server: ServerSocket) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                break
            }
            if (socket.inetAddress != tvAddress || sockets.size >= MAX_CONNECTIONS) {
                socket.close()
                continue
            }
            sockets.add(socket)
            workers.execute {
                try {
                    socket.use { serve(it) }
                } catch (e: IOException) {
                    // The TV closed the connection.
                } catch (e: InterruptedException) {
                    // Shutting down.
                } finally {
                    sockets.remove(socket)
                }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 10_000
        val requestLine = readRequestHead(socket.getInputStream()) ?: return
        val parts = requestLine.split(' ')
        val out = socket.getOutputStream()
        val method = parts[0]
        if (parts.size < 2 || parts[1] != path || (method != "GET" && method != "HEAD")) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
                "Content-Type: $CONTENT_TYPE\r\n" +
                "transferMode.dlna.org: Streaming\r\n" +
                "contentFeatures.dlna.org: ${Dlna.FEATURES}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(),
        )
        out.flush()
        if (method == "HEAD") return

        val client = Client()
        clients.add(client)
        try {
            while (server != null) {
                val data = client.queue.poll(1, TimeUnit.SECONDS) ?: continue
                out.write(data)
                out.flush()
            }
        } finally {
            clients.remove(client)
        }
    }

    /** Reads the request line and discards the headers. Null if too long or cut off. */
    private fun readRequestHead(input: InputStream): String? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0 || head.length >= 8 * 1024) return null
            head.append(byte.toChar())
        }
        return head.substring(0, head.indexOf("\r\n"))
    }

    companion object {
        const val CONTENT_TYPE = "video/mpeg"
        private const val QUEUE_FRAMES = 60
        private const val MAX_CONNECTIONS = 4
    }
}
