package app.lantaw.update

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import app.lantaw.core.Update
import app.lantaw.core.Updates
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Offers a new version when there is one, downloads it, and hands it to Android
 * to install. Android always asks the user to confirm, and refuses any file not
 * signed with the same key as this app.
 *
 * @param file the name of this app's file in each release.
 */
class Updater(private val activity: Activity, private val file: String, private val texts: Texts) {
    /** String resources: [message] takes the version, [downloading] a percentage. */
    class Texts(
        val title: Int,
        val message: Int,
        val update: Int,
        val later: Int,
        val downloading: Int,
        val failed: Int,
        val allow: Int,
    )

    private val main = Handler(Looper.getMainLooper())

    /** Looks in the background. [canAsk] says whether now is a good time to interrupt. */
    fun check(canAsk: () -> Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (lastCheck != 0L && now - lastCheck < CHECK_EVERY_MS) return
        lastCheck = now
        val context = activity.applicationContext
        thread {
            val update = try {
                val current = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                Updates.check(current, file)
            } catch (e: IOException) {
                // No internet: try again next time the app is opened.
                lastCheck = 0
                null
            } ?: return@thread
            main.post { if (alive() && canAsk()) ask(update) }
        }
    }

    private fun alive() = !activity.isFinishing && !activity.isDestroyed

    private fun ask(update: Update) {
        AlertDialog.Builder(activity)
            .setTitle(texts.title)
            .setMessage(activity.getString(texts.message, update.version))
            .setPositiveButton(texts.update) { _, _ ->
                if (mayInstall()) download(update) else askToAllow(update)
            }
            .setNegativeButton(texts.later, null)
            .show()
    }

    private fun mayInstall() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        activity.packageManager.canRequestPackageInstalls()

    /** Android needs this switched on once. We offer the update again on return. */
    @SuppressLint("InlinedApi") // Only reached on Android 8 or newer.
    private fun askToAllow(update: Update) {
        AlertDialog.Builder(activity)
            .setTitle(texts.title)
            .setMessage(texts.allow)
            .setPositiveButton(texts.update) { _, _ ->
                lastCheck = 0
                val settings = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName),
                )
                try {
                    activity.startActivity(settings)
                } catch (e: ActivityNotFoundException) {
                    // Some TVs have no such screen; Android will ask in its own way.
                    download(update)
                }
            }
            .setNegativeButton(texts.later, null)
            .show()
    }

    private fun download(update: Update) {
        val progress = AlertDialog.Builder(activity)
            .setMessage(activity.getString(texts.downloading, 0))
            .setCancelable(false)
            .show()
        val context = activity.applicationContext
        thread {
            val apk = File(context.cacheDir, "update.apk")
            try {
                Updates.download(update, apk) { percent ->
                    main.post { progress.setMessage(activity.getString(texts.downloading, percent)) }
                }
                install(context, apk)
            } catch (e: IOException) {
                failed(context, e)
            } catch (e: SecurityException) {
                failed(context, e)
            } finally {
                apk.delete()
                main.post { if (alive()) progress.dismiss() }
            }
        }
    }

    private fun failed(context: Context, error: Exception) {
        Log.w(TAG, "Update failed", error)
        main.post { Toast.makeText(context, texts.failed, Toast.LENGTH_LONG).show() }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag") // Older Android has no such flag.
    private fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)

        val action = context.packageName + ".UPDATE_STATUS"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(received: Context, intent: Intent) {
                when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION")
                        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        return
                    }
                    PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
                    else -> failed(context, IOException("Install failed: $status"))
                }
                context.unregisterReceiver(this)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, IntentFilter(action))
        }

        installer.openSession(id).use { session ->
            session.openWrite("update", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // Android fills in the result, so this must be changeable.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val result = PendingIntent.getBroadcast(context, id, Intent(action).setPackage(context.packageName), flags)
            session.commit(result.intentSender)
        }
    }

    private companion object {
        const val TAG = "Lantaw"
        const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L
        @Volatile var lastCheck = 0L
    }
}
