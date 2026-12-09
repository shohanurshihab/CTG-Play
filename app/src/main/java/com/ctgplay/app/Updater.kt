package com.ctgplay.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/** Looks for a newer build in the GitHub Releases of the repo, downloads it once, and installs it. */
object Updater {
    private const val REPO = "shohanurshihab/ctg-play"
    private const val ACTION = "com.ctgplay.app.INSTALL_RESULT"

    var status by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    /** Set when a newer version exists. */
    var available by mutableStateOf<String?>(null)
        private set
    private var apkUrl: String? = null
    private var apkSize = 0L
    private var apkNumber = 0

    internal fun report(s: String) {
        status = s
        busy = false
    }

    private fun get(url: String) = Net.client.newCall(Request.Builder().url(url).header("User-Agent", Net.UA).build()).execute()

    private fun dir(c: Context) = File(c.filesDir, "update").apply { mkdirs() }

    /** Deletes downloaded APKs that are the installed version or older (they are of no use any more). */
    fun cleanup(c: Context) {
        try {
            dir(c).listFiles()?.forEach { f ->
                val n = f.name.removePrefix("Fliz-").removePrefix("CtgPlay-").substringBefore('.').toIntOrNull()
                if (n == null || n <= BuildConfig.VERSION_CODE || f.name.endsWith(".part")) f.delete()
            }
            File(c.cacheDir, "update").deleteRecursively()
        } catch (e: Exception) {
            // not important
        }
    }

    private class Release(val tag: String, val url: String?, val size: Long)

    /** GitHub's API: gives the asset size, but allows only 60 anonymous requests an hour per internet connection. */
    private fun viaApi(): Release? {
        get("https://api.github.com/repos/$REPO/releases/latest").use { r ->
            if (!r.isSuccessful) return null // 403 / 429 = hourly limit reached
            val j = JSONObject(r.body!!.string())
            val assets = j.optJSONArray("assets")
            var url: String? = null
            var size = 0L
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) {
                    url = a.optString("browser_download_url")
                    size = a.optLong("size")
                }
            }
            return Release(j.optString("tag_name"), url, size)
        }
    }

    /** No hourly limit here: /releases/latest redirects to /releases/tag/<tag>, and the APK is always named Fliz.apk (CtgPlay.apk is published too, for older installs). */
    private fun viaWeb(): Release? {
        get("https://github.com/$REPO/releases/latest").use { r ->
            val tag = r.request.url.encodedPath.substringAfter("/releases/tag/", "")
            if (!r.isSuccessful || tag.isEmpty()) return null
            // The release carries Fliz.apk; releases made before the rename only have CtgPlay.apk.
            val fliz = "https://github.com/$REPO/releases/download/$tag/Fliz.apk"
            val exists = try {
                Net.client.newCall(Request.Builder().url(fliz).head().header("User-Agent", Net.UA).build()).execute().use { it.isSuccessful }
            } catch (e: Exception) {
                false
            }
            return Release(tag, if (exists) fliz else "https://github.com/$REPO/releases/download/$tag/CtgPlay.apk", 0L)
        }
    }

    suspend fun check(): Boolean = withContext(Dispatchers.IO) {
        status = "Checking..."
        try {
            val rel = (try {
                viaApi()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }) ?: viaWeb()
            if (rel == null) {
                status = "No update information found"
                return@withContext false
            }
            val n = rel.tag.substringAfterLast('.').toIntOrNull() ?: 0
            if (n > BuildConfig.VERSION_CODE && rel.url != null) {
                apkUrl = rel.url
                apkSize = rel.size
                apkNumber = n
                available = rel.tag.removePrefix("v")
                status = "Version ${available} is available"
                true
            } else {
                available = null
                status = "You have the latest version (${BuildConfig.VERSION_NAME})"
                false
            }
        } catch (e: Exception) {
            status = "Could not check: " + (e.message ?: "network error")
            false
        }
    }

    /** Downloads the APK (only if it isn't already saved) and hands it to the system installer. */
    suspend fun install(c: Context) {
        val url = apkUrl ?: return
        busy = true
        if (Build.VERSION.SDK_INT >= 33 && !Device.tv && c is android.app.Activity &&
            c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            // lets the app show "Updated - tap to open" after the update, since Android closes it and may not reopen it
            c.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        try {
            val target = File(dir(c), "Fliz-$apkNumber.apk")
            val have = target.exists() && (apkSize <= 0 || target.length() == apkSize)
            if (!have) {
                withContext(Dispatchers.IO) {
                    val part = File(dir(c), "Fliz-$apkNumber.apk.part")
                    get(url).use { r ->
                        if (!r.isSuccessful) throw IllegalStateException("Download failed (${r.code})")
                        val total = r.body!!.contentLength()
                        var done = 0L
                        var shown = -1L
                        r.body!!.byteStream().use { input ->
                            java.io.BufferedOutputStream(part.outputStream(), 256 * 1024).use { o ->
                                val buf = ByteArray(256 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    o.write(buf, 0, n)
                                    done += n
                                    // only touch the UI state when the number changes (it was rewritten on every chunk)
                                    val pct = if (total > 0) done * 100 / total else -1L
                                    if (pct != shown) {
                                        shown = pct
                                        status = if (pct >= 0) "Downloading... $pct%" else "Downloading... ${done / (1024 * 1024)} MB"
                                    }
                                }
                            }
                        }
                    }
                    if (apkSize > 0 && part.length() != apkSize) {
                        part.delete()
                        throw IllegalStateException("Download was incomplete, try again")
                    }
                    target.delete()
                    part.renameTo(target)
                }
            } else {
                status = "Using the file already downloaded"
            }
            if (Build.VERSION.SDK_INT >= 26 && !c.packageManager.canRequestPackageInstalls()) {
                status = "Allow \"Install unknown apps\" for this app, come back and press Update again"
                busy = false
                c.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
            status = "Installing..."
            Store.pendingUpdateVersion = available ?: ""
            try {
                withContext(Dispatchers.IO) { session(c, target) }
            } catch (e: Exception) {
                // fall back to the plain installer screen
                val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", target)
                c.startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                status = "Installer opened"
                busy = false
            }
        } catch (e: Exception) {
            status = "Update failed: " + (e.message ?: "unknown error")
            busy = false
        }
    }

    /** Installs through PackageInstaller so Android reports back what happened.
     *  We deliberately do NOT set USER_ACTION_NOT_REQUIRED: that lets Android silently kill and replace the
     *  running app the instant the session commits, with no visible step and (on many OEM builds) no automatic
     *  relaunch afterward - from the user's side the app just vanishes. Requiring the confirmation screen means
     *  the brief close is expected (it follows a tap the user just made) and the system always relaunches the
     *  app itself once the confirmed install finishes. */
    private fun session(c: Context, apk: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { input ->
                s.openWrite("app", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    s.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java).setAction(ACTION), flags)
            s.commit(pending.intentSender)
        }
    }
}

/** Receives the installer's progress: asks the user to confirm, or reports success / the error. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirm)
                    Updater.report("Confirm the install on the screen that opened")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.report("Updated")
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "code $st"
                Store.pendingUpdateVersion = "" // the old app is still the one running; nothing to welcome back to
                Updater.report("Install failed: $msg")
            }
        }
    }
}

/**
 * Runs in the freshly installed version right after an update. Android always kills the old process during an update
 * and does not reopen the app by itself, so this reopens it where the system allows that, and otherwise leaves a
 * notification ("Updated, tap to open") because Android 10+ blocks apps from opening screens out of the blue.
 */
class AppUpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        try {
            context.startActivity(open)
        } catch (e: Exception) {
            // blocked: the notification below is the fallback
        }
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel("updates", "App updates", android.app.NotificationManager.IMPORTANCE_HIGH)
                )
                android.app.Notification.Builder(context, "updates")
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(context)
            }
            val pi = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Fliz was updated")
                .setContentText("Tap to open it")
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
            nm.notify(4242, builder.build())
        } catch (e: Exception) {
            // no notification permission: nothing more can be done from here
        }
    }
}
