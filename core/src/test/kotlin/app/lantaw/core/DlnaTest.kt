package app.lantaw.core

import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DlnaTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    private fun description(control: String) = """
        <?xml version="1.0"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0">
          <device>
            <friendlyName>Bedroom TV</friendlyName>
            <UDN>uuid:1234</UDN>
            <serviceList>
              <service>
                <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                <controlURL>/volume</controlURL>
              </service>
              <service>
                <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                <controlURL>$control</controlURL>
              </service>
            </serviceList>
          </device>
        </root>
    """.trimIndent()

    @Test
    fun readsNameAndControlAddress() {
        val tv = Dlna.parseDescription(description("/play/control"), URL("http://192.168.1.9:7676/desc.xml"))
        assertEquals(DlnaTv("uuid:1234", "Bedroom TV", "http://192.168.1.9:7676/play/control"), tv)
    }

    @Test
    fun ignoresDevicesThatCannotPlayAndUnsafeXml() {
        val location = URL("http://192.168.1.9/desc.xml")
        assertNull(Dlna.parseDescription("<root><device><friendlyName>Router</friendlyName></device></root>", location))
        assertNull(Dlna.parseDescription("<!DOCTYPE x [<!ENTITY a \"b\">]><root/>", location))
        assertNull(Dlna.parseDescription("not xml", location))
    }

    @Test
    fun findsATvAndTellsItToPlay() {
        FakeTv().use { fake ->
            val tvs = Dlna.search(waitMs = 800, target = InetSocketAddress(loopback, fake.searchPort))
            assertEquals(listOf("Bedroom TV"), tvs.map { it.name })

            Dlna.play(tvs.single(), "http://192.168.1.2:5000/live/abc.ts?a=1&b=2")

            val calls = List(3) { assertNotNull(fake.calls.poll(2, TimeUnit.SECONDS)) }
            assertEquals(listOf("Stop", "SetAVTransportURI", "Play"), calls.map { it.first })
            assertContains(calls[1].second, "<CurrentURI>http://192.168.1.2:5000/live/abc.ts?a=1&amp;b=2</CurrentURI>")
        }
    }

    @Test
    fun streamsOnlyToTheChosenTvStartingAtAKeyframe() {
        val server = LiveStreamServer(loopback)
        server.start()
        try {
            server.configure(byteArrayOf(0, 0, 0, 1, 0x67, 1, 2, 3), byteArrayOf(0, 0, 0, 1, 0x68, 1))
            request(server.port, "/live/wrong.ts").use {
                assertContains(it.getInputStream().readBytes().decodeToString(), "404")
            }
            request(server.port, server.path).use { socket ->
                socket.soTimeout = 3_000
                val input = DataInputStream(socket.getInputStream())
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                assertContains(head.toString(), "200 OK")
                assertContains(head.toString(), "transferMode.dlna.org: Streaming")
                while (server.viewers == 0) Thread.sleep(10)

                server.send(ByteArray(50) { 1 }, 0, keyframe = false) // cannot start here
                server.send(ByteArray(500) { 2 }, 33_000, keyframe = true)

                val first = ByteArray(MpegTs.PACKET).also { input.readFully(it) }
                assertEquals(0x47, first[0].toInt())
                assertEquals(MpegTs.PAT_PID, pid(first))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun anotherDeviceCannotWatch() {
        val server = LiveStreamServer(InetAddress.getByName("192.0.2.1"))
        server.start()
        try {
            request(server.port, server.path).use {
                it.soTimeout = 3_000
                val received = try {
                    it.getInputStream().read()
                } catch (e: java.net.SocketException) {
                    -1
                }
                assertEquals(-1, received)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun transportStreamPacketsAreWellFormed() {
        val ts = MpegTs(byteArrayOf(0, 0, 0, 1, 0x67, 1), byteArrayOf(0, 0, 0, 1, 0x68, 1))
        // Sizes around the packet boundary exercise every kind of padding.
        var counter = 0
        for (size in 1..600) {
            val out = ts.frame(ByteArray(size), size * 33_000L, keyframe = false)
            assertEquals(0, out.size % MpegTs.PACKET, "size $size")
            for (offset in out.indices step MpegTs.PACKET) {
                val packet = out.copyOfRange(offset, offset + MpegTs.PACKET)
                assertEquals(0x47, packet[0].toInt())
                assertEquals(MpegTs.VIDEO_PID, pid(packet))
                assertEquals(counter, packet[3].toInt() and 0x0F)
                counter = (counter + 1) and 0x0F
            }
        }
    }

    @Test
    fun keyframesCarryValidTables() {
        val ts = MpegTs(byteArrayOf(0, 0, 0, 1, 0x67, 1), byteArrayOf(0, 0, 0, 1, 0x68, 1))
        val out = ts.frame(ByteArray(10), 0, keyframe = true)
        for (index in 0..1) {
            val table = out.copyOfRange(index * MpegTs.PACKET + 5, (index + 1) * MpegTs.PACKET)
            val length = ((table[1].toInt() and 0x0F) shl 8) or (table[2].toInt() and 0xFF)
            assertEquals(0, MpegTs.crc32(table.copyOfRange(0, 3 + length)))
        }
        assertTrue(out.size >= 3 * MpegTs.PACKET)
    }

    private fun pid(packet: ByteArray) = ((packet[1].toInt() and 0x1F) shl 8) or (packet[2].toInt() and 0xFF)

    private fun request(port: Int, path: String) = Socket(loopback, port).apply {
        getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
    }

    /** Answers a search and records the commands it is given. */
    private inner class FakeTv : AutoCloseable {
        private val udp = DatagramSocket(0, loopback)
        private val http = ServerSocket(0, 10, loopback)
        val searchPort = udp.localPort
        val calls = LinkedBlockingQueue<Pair<String, String>>()

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val packet = DatagramPacket(ByteArray(1024), 1024)
                        udp.receive(packet)
                        val reply = "HTTP/1.1 200 OK\r\nLOCATION: http://127.0.0.1:${http.localPort}/desc.xml\r\n\r\n"
                            .toByteArray()
                        udp.send(DatagramPacket(reply, reply.size, packet.socketAddress))
                    }
                }
            }
            thread(isDaemon = true) {
                runCatching {
                    while (true) http.accept().use { answer(it) }
                }
            }
        }

        private fun answer(socket: Socket) {
            val input = socket.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
            val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            val body = ByteArray(length).also { DataInputStream(input).readFully(it) }.decodeToString()
            Regex("#(\\w+)\"").find(head)?.let { calls.add(it.groupValues[1] to body) }
            val reply = if (head.startsWith("GET")) description("/control") else ""
            socket.getOutputStream().write(
                "HTTP/1.1 200 OK\r\nContent-Length: ${reply.length}\r\nConnection: close\r\n\r\n$reply".toByteArray(),
            )
        }

        override fun close() {
            udp.close()
            http.close()
        }
    }
}
