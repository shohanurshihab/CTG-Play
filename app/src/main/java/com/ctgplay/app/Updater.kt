package com.ctgplay.app

import android.content.Context
import android.content.Intent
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

/** Looks for a newer build in the GitHub Releases of the repo, downloads it and hands it to the system installer. */
object Updater {
    private const val REPO = "shohanurshihab/ctg-play"

    var status by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    /** Set when a newer version exists. */
    var available by mutableStateOf<String?>(null)
        private set
    private var apkUrl: String? = null

    private fun get(url: String) = Net.client.newCall(Request.Builder().url(url).header("User-Agent", Net.UA).build()).execute()

    suspend fun check(): Boolean = withContext(Dispatchers.IO) {
        status = "Checking..."
        try {
            get("https://api.github.com/repos/$REPO/releases/latest").use { r ->
                if (!r.isSuccessful) { status = "No update information found (${r.code})"; return@withContext false }
                val j = JSONObject(r.body!!.string())
                val tag = j.optString("tag_name")
                val n = tag.substringAfterLast('.').toIntOrNull() ?: 0
                val assets = j.optJSONArray("assets")
                var url: String? = null
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
                }
                if (n > BuildConfig.VERSION_CODE && url != null) {
                    apkUrl = url
                    available = tag.removePrefix("v")
                    status = "Version ${available} is available"
                    true
                } else {
                    available = null
                    status = "You have the latest version (${BuildConfig.VERSION_NAME})"
                    false
                }
            }
        } catch (e: Exception) {
            status = "Could not check: " + (e.message ?: "network error")
            false
        }
    }

    /** Downloads the APK and opens the system installer. Returns false if Android still needs the "install unknown apps" permission. */
    suspend fun install(c: Context) {
        val url = apkUrl ?: return
        busy = true
        try {
            val f = withContext(Dispatchers.IO) {
                val dir = File(c.cacheDir, "update").apply { mkdirs() }
                val out = File(dir, "CtgPlay.apk")
                get(url).use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("Download failed (${r.code})")
                    val total = r.body!!.contentLength()
                    var done = 0L
                    r.body!!.byteStream().use { input ->
                        out.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                o.write(buf, 0, n)
                                done += n
                                if (total > 0) status = "Downloading... ${done * 100 / total}%"
                            }
                        }
                    }
                }
                out
            }
            if (Build.VERSION.SDK_INT >= 26 && !c.packageManager.canRequestPackageInstalls()) {
                status = "Allow \"Install unknown apps\" for CtgPlay, then press Update again"
                c.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
            val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", f)
            c.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            status = "Installer opened"
        } catch (e: Exception) {
            status = "Update failed: " + (e.message ?: "unknown error")
        } finally {
            busy = false
        }
    }
}
