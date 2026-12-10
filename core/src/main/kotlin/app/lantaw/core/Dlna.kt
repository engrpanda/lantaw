package app.lantaw.core

import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory

/** A TV (or other screen) whose built-in player can be told what to play. */
data class DlnaTv(val id: String, val name: String, val controlUrl: String) {
    val host: String get() = URL(controlUrl).host
}

/** Finding and controlling TVs with DLNA / UPnP. All calls block; use a background thread. */
object Dlna {
    /** "A live stream you cannot seek in", as DLNA spells it. */
    const val FEATURES = "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

    private const val SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val MAX_BYTES = 256 * 1024
    val MULTICAST = InetSocketAddress("239.255.255.250", 1900)

    /** Asks the local network for TVs and collects answers for [waitMs]. */
    fun search(waitMs: Int = 3_000, target: InetSocketAddress = MULTICAST, localAddress: String? = null): List<DlnaTv> {
        val answers = LinkedHashMap<String, InetAddress>() // description address -> who sent it
        MulticastSocket(0).use { socket ->
            // On a phone hotspot the default route is mobile data, so choose Wi-Fi explicitly.
            localAddress
                ?.let { NetworkInterface.getByInetAddress(InetAddress.getByName(it)) }
                ?.let { socket.networkInterface = it }
            val request = (
                "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $SERVICE\r\n\r\n"
                ).toByteArray()
            // Sent twice because Wi-Fi drops multicast packets easily.
            repeat(2) { socket.send(DatagramPacket(request, request.size, target)) }

            val end = System.nanoTime() + waitMs * 1_000_000L
            val buffer = ByteArray(2048)
            while (true) {
                val left = (end - System.nanoTime()) / 1_000_000L
                if (left <= 0) break
                socket.soTimeout = left.toInt().coerceAtLeast(1)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    break
                }
                val location = header(String(packet.data, 0, packet.length), "location") ?: continue
                answers[location] = packet.address
            }
        }
        return answers.mapNotNull { (location, sender) -> describe(location, sender) }.distinctBy { it.id }
    }

    /** Reads a TV's description. Null if it is not something we can play on. */
    private fun describe(location: String, sender: InetAddress): DlnaTv? = try {
        val url = URL(location)
        // A device may only describe itself, so nobody can point the phone somewhere else.
        if (url.protocol != "http" || InetAddress.getByName(url.host) != sender) {
            null
        } else {
            parseDescription(fetch(url), url)?.takeIf { InetAddress.getByName(it.host) == sender }
        }
    } catch (e: IOException) {
        null
    }

    fun parseDescription(xml: String, location: URL): DlnaTv? {
        // Device descriptions never need a DOCTYPE, and refusing one avoids XML attacks.
        if (xml.contains("<!DOCTYPE", ignoreCase = true)) return null
        val document = try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        } catch (e: Exception) {
            return null
        }
        val services = document.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val service = services.item(i) as Element
            if (service.child("serviceType")?.startsWith("urn:schemas-upnp-org:service:AVTransport:") != true) continue
            val control = service.child("controlURL") ?: continue
            val device = document.getElementsByTagName("device").item(0) as? Element ?: return null
            val base = (document.getElementsByTagName("URLBase").item(0) as? Element)?.textContent?.trim()
            return try {
                DlnaTv(
                    id = device.child("UDN") ?: location.toString(),
                    name = device.child("friendlyName")?.take(60) ?: "TV",
                    controlUrl = URL(if (base.isNullOrEmpty()) location else URL(base), control).toString(),
                )
            } catch (e: IOException) {
                null
            }
        }
        return null
    }

    /**
     * Tells the TV to play the video at [url].
     * @throws IOException if the TV cannot be reached or refuses.
     */
    fun play(tv: DlnaTv, url: String) {
        // Some TVs are still "playing" the last thing and refuse a new one.
        try {
            stop(tv)
        } catch (e: IOException) {
            // Nothing was playing.
        }
        val item = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>Lantaw</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:${LiveStreamServer.CONTENT_TYPE}:$FEATURES\">${escape(url)}</res>" +
            "</item></DIDL-Lite>"
        call(
            tv, "SetAVTransportURI",
            "<CurrentURI>${escape(url)}</CurrentURI><CurrentURIMetaData>${escape(item)}</CurrentURIMetaData>",
        )
        call(tv, "Play", "<Speed>1</Speed>")
    }

    /** @throws IOException if the TV cannot be reached or refuses. */
    fun stop(tv: DlnaTv) = call(tv, "Stop", "")

    private fun call(tv: DlnaTv, action: String, arguments: String) {
        val body = (
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
                "<u:$action xmlns:u=\"$SERVICE\"><InstanceID>0</InstanceID>$arguments</u:$action>" +
                "</s:Body></s:Envelope>"
            ).toByteArray()
        val connection = open(URL(tv.controlUrl))
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            connection.setRequestProperty("SOAPACTION", "\"$SERVICE#$action\"")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("TV refused $action ($status)")
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: URL) = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 4_000
        readTimeout = 8_000
        instanceFollowRedirects = false
    }

    private fun fetch(url: URL): String {
        val connection = open(url)
        try {
            if (connection.responseCode != 200) throw IOException("No description")
            return connection.inputStream.use { readLimited(it) }
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            out.write(buffer, 0, count)
            if (out.size() > MAX_BYTES) throw IOException("Description too large")
        }
        return out.toString("UTF-8")
    }

    private fun header(message: String, name: String): String? = message.lineSequence()
        .firstOrNull { it.substringBefore(':').trim().equals(name, ignoreCase = true) }
        ?.substringAfter(':')?.trim()

    private fun Element.child(tag: String): String? =
        getElementsByTagName(tag).item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun escape(text: String) =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
