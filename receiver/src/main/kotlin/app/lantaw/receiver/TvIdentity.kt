package app.lantaw.receiver

import android.content.Context
import android.os.Build
import android.provider.Settings
import app.lantaw.core.SecretStore
import app.lantaw.core.Secrets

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
