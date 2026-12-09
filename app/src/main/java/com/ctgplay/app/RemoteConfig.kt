package com.ctgplay.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Settings that can change without a new APK, read from a small JSON file (see config.json in the repository):
 *
 *   { "version": 1, "refresh_hours": 6,
 *     "servers": [ { "name": "...", "url": "https://.../" } ],
 *     "tmdb_api_key": "",
 *     "features": { "next_episode_card": true, "skip_intro": true, "library_filters": true, "auto_soft_fallback": true } }
 *
 * Every field is optional. A missing, unreachable or broken file never stops the app: the last good copy is kept on the
 * device, and without one the app uses its built-in defaults. Precedence: whatever the user set in Settings (their own
 * server list, their own TMDB key) always wins; the config only fills in what the user has not set.
 */
object RemoteConfig {
    const val DEFAULT_URL = "https://raw.githubusercontent.com/shohanurshihab/CTG-Play/main/config.json"
    private const val MAX_BYTES = 64 * 1024

    class Config(
        val version: Int,
        val refreshHours: Int,
        val servers: List<Source>?,
        val tmdbKey: String?,
        val features: Map<String, Boolean>,
    )

    @Volatile
    private var cfg: Config? = null

    /** Bumped whenever a new config is applied, so screens that show servers can refresh. */
    var revision by mutableStateOf(0)
        private set

    var status by mutableStateOf("")
        private set

    fun url(): String = Store.configUrl.ifBlank { DEFAULT_URL }

    /** Reads the last saved copy (fast, no network). Call once at startup. */
    fun load() {
        cfg = parse(Store.configJson)
    }

    fun servers(): List<Source>? = cfg?.servers?.takeIf { it.isNotEmpty() }

    fun tmdbKey(): String? = cfg?.tmdbKey?.takeIf { it.isNotBlank() }

    /** A feature switch from the config; anything not mentioned is on. */
    fun flag(name: String, default: Boolean = true): Boolean = cfg?.features?.get(name) ?: default

    fun describe(): String {
        val c = cfg ?: return "No config loaded yet (using built-in defaults)."
        val ago = if (Store.configAt > 0) ((System.currentTimeMillis() - Store.configAt) / 60_000).coerceAtLeast(0) else -1
        return "Config v${c.version}, " + (if (ago >= 0) "checked $ago min ago" else "saved copy")
    }

    /** Downloads the file when the saved copy is older than refresh_hours (or when forced). True if a new copy was applied. */
    suspend fun refresh(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val current = cfg
        if (!force && current != null) {
            val age = System.currentTimeMillis() - Store.configAt
            if (age in 0 until current.refreshHours * 3_600_000L) return@withContext false
        }
        try {
            val client = Net.client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
            val req = Request.Builder().url(url()).header("User-Agent", Net.UA).header("Cache-Control", "no-cache").build()
            val text = client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    status = "Config not available (${r.code}); using the saved copy"
                    return@withContext false
                }
                val body = r.body ?: return@withContext false
                val bytes = body.source().let { src -> src.request((MAX_BYTES + 1).toLong()); src.buffer.snapshot().utf8() }
                if (bytes.length > MAX_BYTES) {
                    status = "Config file is too large; ignored"
                    return@withContext false
                }
                bytes
            }
            val parsed = parse(text)
            if (parsed == null) {
                status = "Config file is not valid; keeping the previous one"
                return@withContext false
            }
            Store.configJson = text
            Store.configAt = System.currentTimeMillis()
            cfg = parsed
            MetaRepo.authFailed = false // a new TMDB key deserves a fresh try
            status = "Config updated"
            revision++
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "Could not reach the config (${e.message ?: "network error"}); using the saved copy"
            false
        }
    }

    /** Null when the text is empty or not a JSON object; unknown or wrong-typed fields are skipped, never fatal. */
    private fun parse(text: String): Config? {
        if (text.isBlank()) return null
        return try {
            val o = JSONObject(text)
            val servers = o.optJSONArray("servers")?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val s = a.optJSONObject(i) ?: return@mapNotNull null
                    val name = s.optString("name").trim()
                    var url = s.optString("url").trim()
                    if (name.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) return@mapNotNull null
                    if (!url.endsWith("/")) url += "/"
                    Source(name, url)
                }
            }
            val feats = HashMap<String, Boolean>()
            o.optJSONObject("features")?.let { f ->
                for (k in f.keys()) if (f.opt(k) is Boolean) feats[k] = f.getBoolean(k)
            }
            Config(
                version = o.optInt("version", 1),
                refreshHours = o.optInt("refresh_hours", 6).coerceIn(1, 168),
                servers = servers,
                tmdbKey = o.optString("tmdb_api_key").trim().ifEmpty { null },
                features = feats,
            )
        } catch (e: Exception) {
            null
        }
    }
}
