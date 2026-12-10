package app.lantaw.core

import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Runs the real web server with the real receiver pages over localhost. */
class WebHostTest {
    private val events = LinkedBlockingQueue<String>()
    private val pairing = PairingManager(MemoryStore())
    private val browsers = mutableListOf<WebSocketClient>()
    private val host = WebHost(
        assets = { File("../sender/src/main/assets/web/$it").readBytes() },
        pairing = pairing,
        listener = object : WebHost.Listener {
            override fun onViewer(mode: ViewMode) {
                events.put("viewer $mode")
            }

            override fun onViewerGone() {
                events.put("gone")
            }

            override fun onMessage(message: Message) {
                events.put("message $message")
            }
        },
        requestedHttpPort = 0,
        requestedWsPort = 0,
    )

    @BeforeTest
    fun start() = host.start()

    @AfterTest
    fun stop() {
        browsers.forEach { it.close() }
        host.stop()
    }

    private fun open(path: String) =
        URI("http://127.0.0.1:${host.httpPort}$path").toURL().openConnection() as HttpURLConnection

    private fun get(path: String) = open(path).inputStream.bufferedReader().readText()

    private fun event() = events.poll(5, TimeUnit.SECONDS) ?: fail("no event")

    private fun wrongPin() = if (pairing.pin == "0000") "1111" else "0000"

    private class Browser(port: Int) : WebSocketClient(URI("ws://127.0.0.1:$port")) {
        val texts = LinkedBlockingQueue<String>()
        val binaries = LinkedBlockingQueue<ByteArray>()

        override fun onOpen(handshake: ServerHandshake) = Unit
        override fun onMessage(message: String) {
            texts.put(message)
        }

        override fun onMessage(bytes: ByteBuffer) {
            binaries.put(ByteArray(bytes.remaining()).also { bytes.get(it) })
        }

        override fun onClose(code: Int, reason: String?, remote: Boolean) = Unit
        override fun onError(ex: Exception) = Unit

        fun next() = JSONObject(texts.poll(5, TimeUnit.SECONDS) ?: fail("browser got nothing"))
    }

    private fun browser(vararg fields: Pair<String, String>): Browser {
        val browser = Browser(host.wsPort)
        browsers += browser
        assertTrue(browser.connectBlocking(5, TimeUnit.SECONDS))
        val hello = JSONObject().put("type", "hello")
        fields.forEach { hello.put(it.first, it.second) }
        browser.send(hello.toString())
        return browser
    }

    @Test
    fun servesTheReceiverPage() {
        val page = get("/")
        assertTrue(page.contains("LANTAW"))
        assertTrue(page.contains(host.wsPort.toString()))
        assertTrue(get("/app.js").contains("WebSocket"))
        assertEquals(404, open("/../secret").responseCode)
    }

    @Test
    fun browserPairsWithTheCodeAndReceivesVideo() {
        val browser = browser("code" to pairing.pin, "mode" to "compatible")
        val welcome = browser.next()
        assertEquals("welcome", welcome.getString("type"))
        assertEquals("viewer COMPATIBLE", event())

        host.startVideo("avc1.42c01f")
        assertEquals("avc1.42c01f", browser.next().getString("codec"))
        host.sendVideo(byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3), browser.binaries.poll(5, TimeUnit.SECONDS))

        browser.send(Message.Answer("sdp").encode())
        assertEquals("message ${Message.Answer("sdp")}", event())

        browser.closeBlocking()
        assertEquals("gone", event())

        // The token lets the same browser come back without a new code.
        val again = browser("token" to welcome.getString("token"), "mode" to "smooth")
        assertEquals("welcome", again.next().getString("type"))
        assertEquals("viewer SMOOTH", event())
    }

    @Test
    fun wrongCodeAndMadeUpTokenAreRefused() {
        assertEquals("wrong_code", browser("code" to wrongPin(), "mode" to "smooth").next().getString("reason"))
        assertEquals("not_remembered", browser("token" to "abc", "mode" to "smooth").next().getString("reason"))
        assertEquals(403, open("/stream.mjpg?s=abc").responseCode)
        assertEquals(403, open("/stream.mjpg").responseCode)
        assertTrue(get("/basic?code=${wrongPin()}").contains("did not match"))
    }

    @Test
    fun secondBrowserCannotTakeOver() {
        browser("code" to pairing.pin, "mode" to "smooth").next()
        val pin = pairing.pin
        assertEquals("busy", browser("code" to pin, "mode" to "smooth").next().getString("reason"))
        assertEquals(pin, pairing.pin)
    }

    @Test
    fun picturesWorkWithPlainHttpOnly() {
        val page = get("/basic?code=${pairing.pin}")
        val source = Regex("""/stream\.mjpg\?s=([0-9a-f]+)""").find(page) ?: fail("no picture in page")

        val stream = open(source.value)
        assertTrue(stream.contentType.startsWith("multipart/x-mixed-replace"))
        assertEquals("viewer BASIC", event())
        val jpeg = "pretend-jpeg".toByteArray()
        host.sendPicture(jpeg)

        val input = stream.inputStream
        val received = StringBuilder()
        while (!received.contains("pretend-jpeg")) {
            val byte = input.read()
            if (byte < 0 || received.length > 1000) fail("picture not in stream: $received")
            received.append(byte.toChar())
        }
        input.close()
    }

    @Test
    fun fragmentedMp4IsWellFormed() {
        val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0xc0.toByte(), 0x1f, 0x11)
        val pps = byteArrayOf(0, 0, 0, 1, 0x68, 0x22)
        val mp4 = Fmp4(1280, 720, sps, pps)
        assertEquals("avc1.42c01f", mp4.codec)
        assertEquals(listOf("ftyp", "moov"), boxes(mp4.header()))

        val frame = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3, 0, 0, 1, 0x41, 9)
        val fragment = mp4.fragment(frame, 3000, keyframe = true)
        assertEquals(listOf("moof", "mdat"), boxes(fragment))
        // Both NAL units, each with a 4-byte length in place of the start code.
        val expected = byteArrayOf(0, 0, 0, 4, 0x65, 1, 2, 3, 0, 0, 0, 2, 0x41, 9)
        assertContentEquals(expected, fragment.copyOfRange(fragment.size - expected.size, fragment.size))
    }

    /** Top-level box names; fails if any size is wrong. */
    private fun boxes(data: ByteArray): List<String> {
        val buffer = ByteBuffer.wrap(data)
        val names = mutableListOf<String>()
        while (buffer.hasRemaining()) {
            val start = buffer.position()
            val size = buffer.getInt()
            val name = ByteArray(4).also { buffer.get(it) }
            names += String(name)
            assertTrue(size >= 8 && start + size <= data.size)
            buffer.position(start + size)
        }
        return names
    }
}
