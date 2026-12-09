package com.ctgplay.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class TmdbAuthException : IOException("Invalid TMDB API key")

object Tmdb {
    private val GENRES = mapOf(
        28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime",
        99 to "Documentary", 18 to "Drama", 10751 to "Family", 14 to "Fantasy", 36 to "History",
        27 to "Horror", 10402 to "Music", 9648 to "Mystery", 10749 to "Romance",
        878 to "Sci-Fi", 10770 to "TV Movie", 53 to "Thriller", 10752 to "War", 37 to "Western",
        10759 to "Action & Adventure", 10762 to "Kids", 10763 to "News", 10764 to "Reality",
        10765 to "Sci-Fi & Fantasy", 10766 to "Soap", 10767 to "Talk", 10768 to "War & Politics",
    )

    suspend fun trailerUrl(key: String, kind: String, id: Long): String? = withContext(Dispatchers.IO) {
        if (key.isBlank()) return@withContext null
        try {
            val url = HttpUrl.Builder()
                .scheme("https")
                .host("api.themoviedb.org")
                .addPathSegments("3/$kind/$id/videos")
                .addQueryParameter("api_key", key)
                .build()
            Net.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val results = JSONObject(resp.body?.string() ?: "{}").optJSONArray("results") ?: return@withContext null
                for (i in 0 until results.length()) {
                    val v = results.getJSONObject(i)
                    if (v.optString("site") == "YouTube" &&
                        v.optString("type") == "Trailer" &&
                        v.optBoolean("official", false)
                    ) return@withContext "https://www.youtube.com/watch?v=" + v.optString("key")
                }
                for (i in 0 until results.length()) {
                    val v = results.getJSONObject(i)
                    if (v.optString("site") == "YouTube" && v.optString("type") == "Trailer") {
                        return@withContext "https://www.youtube.com/watch?v=" + v.optString("key")
                    }
                }
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Returns null when TMDB has no match. Throws on network / key errors. */
    suspend fun lookup(key: String, m: Movie): Meta? = withContext(Dispatchers.IO) {
        val kind = if (m.tv) "tv" else "movie"
        val other = if (m.tv) "movie" else "tv"

        val id = m.tmdbId
        if (id != null) {
            val direct = byId(key, kind, id)
            if (direct != null) return@withContext direct
        }
        search(key, kind, m.title, m.year)
            ?: (if (m.year != null) search(key, kind, m.title, null) else null)
            ?: search(key, other, m.title, null)
    }

    /** One entry of a TMDB list (trending / discover). */
    data class Cand(val title: String, val year: String?, val date: String?)

    /** Reads [pages] pages of a TMDB list endpoint. Empty on any problem. */
    suspend fun list(key: String, path: String, tv: Boolean, params: Map<String, String>, pages: Int): List<Cand> =
        withContext(Dispatchers.IO) {
            val out = ArrayList<Cand>()
            try {
                for (page in 1..pages) {
                    val b = HttpUrl.Builder().scheme("https").host("api.themoviedb.org")
                        .addPathSegments(path).addQueryParameter("api_key", key)
                        .addQueryParameter("page", page.toString()).addQueryParameter("include_adult", "false")
                    params.forEach { (k, v) -> b.addQueryParameter(k, v) }
                    Net.client.newCall(Request.Builder().url(b.build()).build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@withContext out
                        val a = JSONObject(resp.body?.string() ?: "{}").optJSONArray("results") ?: return@withContext out
                        for (i in 0 until a.length()) {
                            val o = a.getJSONObject(i)
                            val t = o.optString(if (tv) "name" else "title")
                            val d = o.optString(if (tv) "first_air_date" else "release_date").takeIf { it.isNotBlank() }
                            if (t.isNotBlank()) out.add(Cand(t, d?.take(4), d))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // return what we have
            }
            out
        }

    /** Top cast names for the details screen. Empty on any problem. */
    suspend fun cast(key: String, kind: String, id: Long): List<String> = withContext(Dispatchers.IO) {
        try {
            names(key, "3/$kind/$id/credits", "cast", "name", 8)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Titles TMDB recommends next to this one ("More like this"). Empty on any problem. */
    suspend fun recommendations(key: String, kind: String, id: Long): List<String> = withContext(Dispatchers.IO) {
        try {
            names(key, "3/$kind/$id/recommendations", "results", if (kind == "tv") "name" else "title", 20)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun names(key: String, path: String, arr: String, field: String, max: Int): List<String> {
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("api.themoviedb.org")
            .addPathSegments(path)
            .addQueryParameter("api_key", key)
            .build()
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val a = JSONObject(resp.body?.string() ?: "{}").optJSONArray(arr) ?: return emptyList()
            val out = ArrayList<String>()
            for (i in 0 until minOf(a.length(), max)) {
                val s = a.getJSONObject(i).optString(field)
                if (s.isNotBlank()) out.add(s)
            }
            return out
        }
    }

    private fun byId(key: String, kind: String, id: Long): Meta? {
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("api.themoviedb.org")
            .addPathSegments("3/$kind/$id")
            .addQueryParameter("api_key", key)
            .build()
        Net.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (resp.code == 401) throw TmdbAuthException()
            if (resp.code == 404) return null
            if (!resp.isSuccessful) throw IOException("TMDB HTTP ${resp.code}")
            return toMeta(JSONObject(resp.body?.string() ?: "{}"), kind == "tv")
        }
    }

    private fun search(key: String, kind: String, title: String, year: String?): Meta? {
        val builder = HttpUrl.Builder()
            .scheme("https")
            .host("api.themoviedb.org")
            .addPathSegments("3/search/$kind")
            .addQueryParameter("api_key", key)
            .addQueryParameter("query", title)
            .addQueryParameter("include_adult", "false")
        if (year != null) {
            builder.addQueryParameter(if (kind == "tv") "first_air_date_year" else "year", year)
        }

        Net.client.newCall(Request.Builder().url(builder.build()).build()).execute().use { resp ->
            if (resp.code == 401) throw TmdbAuthException()
            if (!resp.isSuccessful) throw IOException("TMDB HTTP ${resp.code}")
            val results = JSONObject(resp.body?.string() ?: "{}").optJSONArray("results") ?: return null
            if (results.length() == 0) return null
            return toMeta(results.getJSONObject(0), kind == "tv")
        }
    }

    private fun toMeta(o: JSONObject, tv: Boolean): Meta {
        fun s(k: String): String? = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }

        val names = ArrayList<String>()
        o.optJSONArray("genres")?.let { a ->
            for (i in 0 until a.length()) names.add(a.getJSONObject(i).optString("name"))
        }
        if (names.isEmpty()) {
            o.optJSONArray("genre_ids")?.let { a ->
                for (i in 0 until a.length()) GENRES[a.getInt(i)]?.let { names.add(it) }
            }
        }
        val genres = names.filter { it.isNotBlank() }.take(3).joinToString(" • ").ifEmpty { null }

        return Meta(
            found = true,
            title = s(if (tv) "name" else "title"),
            overview = s("overview"),
            rating = if (o.isNull("vote_average")) null else o.getDouble("vote_average"),
            poster = s("poster_path")?.let { "https://image.tmdb.org/t/p/w342$it" },
            backdrop = s("backdrop_path")?.let { "https://image.tmdb.org/t/p/w780$it" },
            genres = genres,
            tmdbId = if (o.isNull("id")) null else o.getLong("id"),
            date = s(if (tv) "first_air_date" else "release_date"),
        )
    }
}

/** Memory + disk cache in front of TMDB, with a small concurrency limit. */
object MetaRepo {
    private val mem = ConcurrentHashMap<String, Meta>()
    private val gate = Semaphore(4)

    @Volatile
    var authFailed = false

    fun clearMem() = mem.clear()

    private fun stableCacheKey(m: Movie): String {
        val kind = if (m.tv) "tv" else "movie"
        return m.tmdbId?.let { "tmdb:$kind:$it" }
            ?: "title:$kind:${Names.norm(m.title)}:${m.year.orEmpty()}"
    }

    /** Release date (yyyy-mm-dd) from cached TMDB data, else the year from the title, else empty. Never goes online. */
    /** Cached info for a title if it is already in memory (never goes to disk or the network). */
    fun peek(m: Movie): Meta? = mem[stableCacheKey(m)]?.takeIf { it.found }

    fun releaseKey(m: Movie, disk: Boolean = true): String {
        val key = stableCacheKey(m)
        val meta = mem[key] ?: (if (disk) Store.getMeta(key) else null)
        return meta?.date ?: (m.year?.let { "$it-00-00" } ?: "")
    }

    suspend fun get(m: Movie): Meta? {
        val stableKey = stableCacheKey(m)
        mem[stableKey]?.let { return if (it.found) it else null }
        val disk = withContext(Dispatchers.IO) {
            Store.getMeta(stableKey) ?: Store.getMeta(m.url)?.also { Store.putMeta(stableKey, it) }
        }
        if (disk != null) {
            mem[stableKey] = disk
            return if (disk.found) disk else null
        }
        val key = Store.tmdbKey
        if (key.isBlank() || authFailed) return null

        return gate.withPermit {
            mem[stableKey]?.let { return@withPermit if (it.found) it else null }
            try {
                val found = Tmdb.lookup(key, m)
                val meta = found ?: Meta.NONE
                mem[stableKey] = meta
                withContext(Dispatchers.IO) { Store.putMeta(stableKey, meta) }
                found
            } catch (e: CancellationException) {
                throw e
            } catch (e: TmdbAuthException) {
                authFailed = true
                null
            } catch (e: Exception) {
                null // network hiccup: don't cache, try again next time
            }
        }
    }
}
