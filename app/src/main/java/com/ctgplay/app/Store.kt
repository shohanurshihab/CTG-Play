package com.ctgplay.app

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

object Store {
    lateinit var appContext: Context
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        if (!::sp.isInitialized) {
            appContext = ctx.applicationContext
            sp = appContext.getSharedPreferences("ctgplay", Context.MODE_PRIVATE)
        }
    }

    // ---- TMDB key ----
    var tmdbKeyOverride: String
        get() = sp.getString("tmdb", "") ?: ""
        set(v) {
            sp.edit().putString("tmdb", v.trim()).apply()
        }

    // ---- remote config (see RemoteConfig) ----
    var configUrl: String
        get() = sp.getString("config_url", "") ?: ""
        set(v) { sp.edit().putString("config_url", v.trim()).apply() }
    var configJson: String
        get() = sp.getString("config_json", "") ?: ""
        set(v) { sp.edit().putString("config_json", v).apply() }
    var configAt: Long
        get() = sp.getLong("config_at", 0L)
        set(v) { sp.edit().putLong("config_at", v).apply() }

    /** Key typed in Settings, then the one from the config file, then the one built into the APK. */
    val tmdbKey: String
        get() = tmdbKeyOverride.ifBlank { RemoteConfig.tmdbKey() ?: BuildConfig.TMDB_API_KEY.ifBlank { defaultKey() } }

    // Built-in fallback key, lightly obfuscated (XOR + Base64) so it isn't plain text in the APK.
    private fun defaultKey(): String = try {
        val x = "ctgplay!".toByteArray()
        val d = android.util.Base64.decode("B0FfRg1UHENVEVZEXFNBQlBDVUMPWUlEWhBTQg0DHxQ=", android.util.Base64.DEFAULT)
        String(ByteArray(d.size) { (d[it].toInt() xor x[it % x.size].toInt()).toByte() })
    } catch (e: Exception) { "" }

    // ---- Player options ----
    var subsDefault: Boolean
        get() = sp.getBoolean("subs", false)
        set(v) {
            sp.edit().putBoolean("subs", v).apply()
        }

    /** How far the "Skip intro" button jumps, in seconds (files carry no intro markers, so this is a fixed jump). */
    var introSeconds: Int
        get() = sp.getInt("intro", 85)
        set(v) {
            sp.edit().putInt("intro", v).apply()
        }

    var autoNext: Boolean
        get() = sp.getBoolean("autonext", true)
        set(v) {
            sp.edit().putBoolean("autonext", v).apply()
        }

    /**
     * Software (FFmpeg) decoders: 0 = automatic (only for a track the hardware can't play), 1 = always for audio,
     * 2 = always for audio and video. The old on/off setting ("softdec") defaulted to ON, which forced software video
     * on everyone and made weak devices stutter, so it is deliberately not read any more.
     */
    var softMode: Int
        get() = sp.getInt("softmode", 0)
        set(v) {
            sp.edit().putInt("softmode", v).apply()
        }

    /** Update version the user chose to skip. */
    var skippedUpdate: String
        get() = sp.getString("skipupd", "") ?: ""
        set(v) {
            sp.edit().putString("skipupd", v).apply()
        }

    /** Set just before an update install is committed; cleared once MainActivity has shown the "Updated" toast.
     *  Lets the app notice, next time it opens, that it was closed by its own self-update rather than by the user. */
    var pendingUpdateVersion: String
        get() = sp.getString("pendingupd", "") ?: ""
        set(v) {
            sp.edit().putString("pendingupd", v).apply()
        }

    // ---- Recent searches ----
    fun searches(): List<String> {
        val s = sp.getString("searches", null) ?: return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map { a.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun pushSearch(q: String) {
        val t = q.trim()
        if (t.length < 2) return
        val list = (listOf(t) + searches().filter { !it.equals(t, ignoreCase = true) }).take(10)
        sp.edit().putString("searches", JSONArray(list).toString()).apply()
    }

    fun clearSearches() {
        sp.edit().remove("searches").apply()
    }

    // ---- Sources (servers) ----
    private fun defaultSources() = listOf(
        Source("CTG Hall", "https://ctghall.com/Data/"),
        Source("CTG Fun", "https://media.ctgfun.com/"),
    )

    /** The user's own server list, or null if they never changed it. */
    private fun userSources(): List<Source>? {
        val s = sp.getString("sources", null) ?: return null
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Source(o.getString("name"), o.getString("url"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** The user's own list if they made one (it replaces the others), else the config file's list, else the built-in one. */
    fun sources(): List<Source> = userSources() ?: RemoteConfig.servers() ?: defaultSources()

    /** True while the servers shown come from the config file (the user has not made their own list). */
    fun sourcesFromConfig(): Boolean = userSources() == null && RemoteConfig.servers() != null

    private fun saveSources(list: List<Source>) {
        val a = JSONArray(list.map { JSONObject().put("name", it.name).put("url", it.url) })
        sp.edit().putString("sources", a.toString()).apply()
    }

    fun addSource(s: Source) {
        // the first server the user adds starts their own list, which replaces the config / built-in one
        val cur = userSources() ?: emptyList()
        if (cur.none { it.url == s.url }) saveSources(cur + s)
    }

    fun removeSource(url: String) = saveSources(sources().filter { it.url != url })

    fun resetSources() {
        sp.edit().remove("sources").apply()
    }

    // ---- Home rows ----
    private fun defaultRoots() = listOf(
        Root("Latest English Movies", "https://ctghall.com/Data/Movies/English/2026/"),
        Root("Anime & Animated Series", "https://ctghall.com/Data/TV-Series/Japanese-Anime-Animated/"),
        Root("English Movies 2022", "https://media.ctgfun.com/disk1/Recent%20English%20Movies/2022/"),
    )

    fun roots(): List<Root> {
        val s = sp.getString("roots", null) ?: return defaultRoots()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Root(o.getString("name"), o.getString("url"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveRoots(list: List<Root>) {
        val a = JSONArray(list.map { JSONObject().put("name", it.name).put("url", it.url) })
        sp.edit().putString("roots", a.toString()).apply()
    }

    fun addRoot(r: Root) {
        val cur = roots()
        if (cur.none { it.url == r.url }) saveRoots(cur + r)
    }

    fun removeRoot(url: String) = saveRoots(roots().filter { it.url != url })

    fun resetRoots() {
        sp.edit().remove("roots").apply()
    }

    // ---- My List ----
    fun myList(): List<Movie> {
        val s = sp.getString("mylist", null) ?: return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map { Movie.fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun inList(url: String): Boolean = myList().any { it.url == url }

    /** Adds or removes [m]; returns true when it is in the list afterwards. */
    fun toggleList(m: Movie): Boolean {
        val cur = myList()
        val now = if (cur.any { it.url == m.url }) cur.filter { it.url != m.url } else listOf(m) + cur
        sp.edit().putString("mylist", JSONArray(now.map { it.toJson() }).toString()).apply()
        return now.any { it.url == m.url }
    }

    // ---- Poster / description cache ----
    // One small file per title. The old way (one settings entry per title) rewrote the whole settings file
    // on every save, which made weak TVs stall once a few thousand posters had been cached.
    private fun metaDir(): File = File(appContext.cacheDir, "meta").also { it.mkdirs() }

    private fun metaFile(key: String): File {
        val d = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return File(metaDir(), d.joinToString("") { "%02x".format(it) })
    }

    fun getMeta(key: String): Meta? {
        try {
            val f = metaFile(key)
            if (f.exists()) return Meta.fromJson(JSONObject(f.readText()))
        } catch (e: Exception) {
            // fall through to the old location
        }
        val s = sp.getString("m:$key", null) ?: return null
        return try {
            Meta.fromJson(JSONObject(s))
        } catch (e: Exception) {
            null
        }
    }

    fun putMeta(key: String, m: Meta) {
        try {
            metaFile(key).writeText(m.toJson().toString())
        } catch (e: Exception) {
            // a full disk only means the poster is looked up again next time
        }
    }

    fun clearMeta() {
        metaDir().listFiles()?.forEach { it.delete() }
        val ed = sp.edit()
        sp.all.keys.filter { it.startsWith("m:") }.forEach { ed.remove(it) }
        ed.apply()
    }

    /** Moves poster info saved by older versions out of the settings file. Run off the UI thread. */
    fun migrateMeta() {
        val old = sp.all.filterKeys { it.startsWith("m:") }
        if (old.isEmpty()) return
        for ((k, v) in old) {
            try {
                if (v is String) metaFile(k.removePrefix("m:")).writeText(v)
            } catch (e: Exception) {
                // keep the old entry if it could not be copied
                return
            }
        }
        val ed = sp.edit()
        old.keys.forEach { ed.remove(it) }
        ed.apply()
    }

    // ---- Watch progress ----
    fun getPos(url: String): Long = sp.getLong("p:$url", 0L)

    fun setPos(url: String, pos: Long) {
        val ed = sp.edit()
        if (pos <= 0) {
            ed.remove("p:$url")
        } else {
            ed.putLong("p:$url", pos)
            ed.remove("w:$url")
        }
        ed.apply()
    }

    fun isDone(url: String): Boolean = sp.getBoolean("w:$url", false)

    fun setDone(url: String, done: Boolean) {
        val ed = sp.edit()
        if (done) {
            ed.putBoolean("w:$url", true)
            ed.remove("p:$url")
        } else {
            ed.remove("w:$url")
        }
        ed.apply()
    }

    /** 0..1 progress of the last played file of a movie / show (used for the bar on poster cards). */
    fun getFrac(key: String): Float = sp.getFloat("f:$key", 0f)

    fun setFrac(key: String, f: Float) {
        val ed = sp.edit()
        if (f <= 0.01f || f >= 0.97f) ed.remove("f:$key") else ed.putFloat("f:$key", f)
        ed.apply()
    }

    fun clearHistory() {
        val ed = sp.edit()
        sp.all.keys
            .filter { it.startsWith("p:") || it.startsWith("f:") || it.startsWith("w:") }
            .forEach { ed.remove(it) }
        ed.remove("recents")
        ed.apply()
    }

    // ---- Continue watching ----
    fun recents(): List<Movie> {
        val s = sp.getString("recents", null) ?: return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map { Movie.fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun pushRecent(m: Movie) {
        val list = (listOf(m) + recents().filter { it.url != m.url }).take(20)
        sp.edit().putString("recents", JSONArray(list.map { it.toJson() }).toString()).apply()
    }
}
