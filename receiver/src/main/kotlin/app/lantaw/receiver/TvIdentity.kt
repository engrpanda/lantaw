package app.lantaw.receiver

import android.content.Context
import android.os.Build
import android.provider.Settings
import app.lantaw.core.SecretStore
import app.lantaw.core.Secrets
import java.net.Inet4Address
import java.net.NetworkInterface

class TvIdentity(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences("lantaw", Context.MODE_PRIVATE)

    val id: String = prefs.getString("tvId", null)
        ?: Secrets.randomHex(8).also { prefs.edit().putString("tvId", it).apply() }

    /** The name the user gave the TV, or its model name. */
    val name: String = Settings.Global.getString(context.contentResolver, "device_name")
        ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    override fun get(deviceId: String): String? = prefs.getString("secret.$deviceId", null)

    override fun put(deviceId: String, secret: String) {
        prefs.edit().putString("secret.$deviceId", secret).apply()
    }
}

/** This device's address on the home network, preferring Wi-Fi and Ethernet. */
fun localIpAddress(): String? {
    val interfaces = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    } catch (e: java.net.SocketException) {
        return null
    }
    return interfaces
        .filter { it.isUp && !it.isLoopback }
        .sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("eth") }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress
}
