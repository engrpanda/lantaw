package app.lantaw.core

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

/** Wi-Fi, Ethernet and phone-hotspot interfaces. */
private val LOCAL_INTERFACES = listOf("wlan", "eth", "ap", "swlan")

/** This device's address on the local network, or null if it is not on one. */
fun localIpAddress(): String? {
    val interfaces = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    } catch (e: SocketException) {
        return null
    }
    return interfaces
        // "rmnet" is mobile data: its addresses look private but no TV can reach them.
        .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") }
        .sortedByDescending { nic -> LOCAL_INTERFACES.any { nic.name.startsWith(it) } }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress
}
