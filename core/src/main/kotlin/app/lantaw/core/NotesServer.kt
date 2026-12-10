package app.lantaw.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/**
 * Hands the lesson notes to students over the local network: a small page with a
 * download button, and the PDF. Only someone who has the link (from the QR code
 * on the TV) can fetch them, because the address contains a random word.
 */
class NotesServer(private val pdf: ByteArray, private val requestedPort: Int = PORT) {
    private val token = Secrets.randomHex(4)
    private val workers = Executors.newCachedThreadPool()
    /** A whole class may download at once. */
    private val slots = Semaphore(MAX_AT_ONCE)
    private var server: ServerSocket? = null

    var port = 0
        private set

    /** The part of the link after the address. */
    val path get() = "/$token"

    /** @throws IOException if no port can be opened. */
    fun start() {
        val socket = try {
            bind(requestedPort)
        } catch (e: IOException) {
            bind(0) // Something else has our usual port: take any free one.
        }
        server = socket
        port = socket.localPort
        workers.execute { accept(socket) }
    }

    fun stop() {
        server?.close()
        server = null
        workers.shutdownNow()
    }

    private fun bind(port: Int): ServerSocket {
        val socket = ServerSocket()
        socket.reuseAddress = true
        try {
            socket.bind(InetSocketAddress(port), MAX_AT_ONCE)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return socket
    }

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
                    // The student's phone went away.
                } finally {
                    slots.release()
                }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 10_000
        val parts = readRequestLine(socket.getInputStream())?.split(' ') ?: return
        val out = socket.getOutputStream()
        val asked = if (parts.size >= 2 && parts[0] == "GET") parts[1].substringBefore('?') else ""
        when (asked) {
            path -> respond(out, "200 OK", "text/html; charset=utf-8", page().toByteArray())
            "$path/$FILE_NAME" -> respond(
                out, "200 OK", "application/pdf", pdf,
                "Content-Disposition: attachment; filename=\"$FILE_NAME\"\r\n",
            )
            else -> respond(out, "404 Not Found", "text/plain", ByteArray(0))
        }
    }

    private fun page() = """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Lesson notes</title>
<style>body{margin:0;padding:48px 20px;background:#0D2B45;color:#fff;font-family:Arial,sans-serif;text-align:center}
a{display:inline-block;margin-top:24px;padding:18px 36px;background:#FFB300;color:#0D2B45;font-size:22px;font-weight:bold;border-radius:8px;text-decoration:none}</style>
</head><body><h1>Lesson notes</h1><p>From your teacher, with Lantaw.</p>
<a href="$path/$FILE_NAME">Download notes</a></body></html>"""

    private fun respond(out: OutputStream, status: String, type: String, body: ByteArray, extra: String = "") {
        out.write(
            ("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n$extra" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(),
        )
        out.write(body)
        out.flush()
    }

    /** Reads the request line and discards the headers. Null if too long or cut off. */
    private fun readRequestLine(input: InputStream): String? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0 || head.length >= MAX_HEAD_BYTES) return null
            head.append(byte.toChar())
        }
        return head.substring(0, head.indexOf("\r\n"))
    }

    companion object {
        const val PORT = 8082
        const val FILE_NAME = "lesson-notes.pdf"
        private const val MAX_AT_ONCE = 64
        private const val MAX_HEAD_BYTES = 8 * 1024
    }
}
