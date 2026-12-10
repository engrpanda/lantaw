package app.lantaw.sender

import android.content.Context
import android.os.Build
import android.provider.Settings
import app.lantaw.core.Secrets
import app.lantaw.core.TvAddress

data class SavedTv(val id: String, val name: String, val address: TvAddress, val secret: String)

/** This phone's identity and the TV it remembers. */
class Storage(private val context: Context) {
    private val prefs = context.getSharedPreferences("lantaw", Context.MODE_PRIVATE)

    val deviceId: String
        get() = prefs.getString("deviceId", null)
            ?: Secrets.randomHex(8).also { prefs.edit().putString("deviceId", it).apply() }

    val deviceName: String
        get() = Settings.Global.getString(context.contentResolver, "device_name")
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    var savedTv: SavedTv?
        get() {
            val id = prefs.getString("tv.id", null) ?: return null
            val address = TvAddress.parse(prefs.getString("tv.address", "")!!) ?: return null
            return SavedTv(id, prefs.getString("tv.name", "TV")!!, address, prefs.getString("tv.secret", "")!!)
        }
        set(tv) {
            val edit = prefs.edit()
            if (tv == null) {
                listOf("tv.id", "tv.name", "tv.address", "tv.secret").forEach { edit.remove(it) }
            } else {
                edit.putString("tv.id", tv.id).putString("tv.name", tv.name)
                    .putString("tv.address", tv.address.toString()).putString("tv.secret", tv.secret)
            }
            edit.apply()
        }
}
