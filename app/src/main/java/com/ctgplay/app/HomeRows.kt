package com.ctgplay.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** A Netflix-style category row: TMDB list matched against what is on your servers. */
class Cat(
    val title: String,
    val tv: Boolean,
    val path: String,
    val params: Map<String, String> = emptyMap(),
    val byDate: Boolean = true,
    val pages: Int = 4,
)

object HomeRows {
    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun movieGenre(name: String, id: Int) =
        Cat(name, false, "3/discover/movie", mapOf("with_genres" to "$id", "sort_by" to "popularity.desc", "vote_count.gte" to "150"))

    private fun tvGenre(name: String, id: Int) =
        Cat(name, true, "3/discover/tv", mapOf("with_genres" to "$id", "sort_by" to "popularity.desc", "vote_count.gte" to "80"))

    fun categories(): List<Cat> {
        val t = today()
        return listOf(
            Cat("Trending movies", false, "3/trending/movie/week", byDate = false, pages = 3),
            Cat("Trending series", true, "3/trending/tv/week", byDate = false, pages = 3),
            Cat("New releases", false, "3/discover/movie", mapOf("sort_by" to "primary_release_date.desc", "primary_release_date.lte" to t, "vote_count.gte" to "40"), pages = 6),
            Cat("New series", true, "3/discover/tv", mapOf("sort_by" to "first_air_date.desc", "first_air_date.lte" to t, "vote_count.gte" to "30"), pages = 6),
            movieGenre("Action", 28),
            movieGenre("Comedy", 35),
            movieGenre("Drama", 18),
            movieGenre("Thriller", 53),
            movieGenre("Horror", 27),
            movieGenre("Sci-Fi", 878),
            movieGenre("Animation", 16),
            movieGenre("Romance", 10749),
            movieGenre("Crime", 80),
            movieGenre("Family", 10751),
            movieGenre("Documentary", 99),
            Cat("Top rated movies", false, "3/movie/top_rated", byDate = false, pages = 5),
            tvGenre("Crime series", 80),
            tvGenre("Drama series", 18),
            tvGenre("Comedy series", 35),
            tvGenre("Sci-Fi & Fantasy series", 10765),
            tvGenre("Animated series", 16),
            Cat("Top rated series", true, "3/tv/top_rated", byDate = false, pages = 5),
        )
    }

    private val cache = ConcurrentHashMap<String, List<Tmdb.Cand>>()
    private val gate = Semaphore(2) // at most two TMDB list downloads at once, so a TV is not flooded on launch
    private const val FRESH_MS = 12L * 60 * 60 * 1000

    private fun cacheFile(ck: String) = File(File(Store.appContext.filesDir, "rows").apply { mkdirs() }, ck.hashCode().toUInt().toString(16) + ".json")

    /** TMDB lists are saved on disk, so reopening the app shows every row at once instead of re-downloading ~80 pages. */
    private fun readDisk(ck: String, maxAge: Long): List<Tmdb.Cand>? = try {
        val f = cacheFile(ck)
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > maxAge) null
        else {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Tmdb.Cand(o.getString("t"), o.optString("y").ifEmpty { null }, o.optString("d").ifEmpty { null })
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun writeDisk(ck: String, list: List<Tmdb.Cand>) {
        try {
            val a = JSONArray()
            for (c in list) a.put(JSONObject().put("t", c.title).put("y", c.year ?: "").put("d", c.date ?: ""))
            cacheFile(ck).writeText(a.toString())
        } catch (e: Exception) {
            // not important: the list is just downloaded again next time
        }
    }

    /** Library titles for one category (empty when TMDB is unreachable or nothing matches). */
    suspend fun load(c: Cat): List<Movie> = withContext(Dispatchers.IO) {
        val key = Store.tmdbKey
        if (key.isBlank()) return@withContext emptyList()
        val ck = "${c.tv}|${c.title}" // not the request text: that contains today's date and would never hit the cache
        var cands = cache[ck] ?: readDisk(ck, FRESH_MS)?.also { cache[ck] = it }
        if (cands == null) {
            cands = gate.withPermit { Tmdb.list(key, c.path, c.tv, c.params, c.pages) }
            if (cands.isNotEmpty()) {
                cache[ck] = cands
                writeDisk(ck, cands)
            } else {
                cands = readDisk(ck, Long.MAX_VALUE) ?: emptyList() // an old list beats an empty row
            }
        }
        Indexer.matchRelease(cands, c.tv, c.byDate).take(40)
    }
}

@Composable
fun CategoryRow(c: Cat, hc: HomeCtx) {
    // keeps what it already shows while the list is refreshed, so rows do not blank out and pop back in
    var movies by remember(c) { mutableStateOf<List<Movie>>(emptyList()) }
    LaunchedEffect(c, Indexer.revision) {
        val next = HomeRows.load(c)
        if (next.isNotEmpty() || movies.isEmpty()) movies = next
    }
    if (movies.size >= 3) MovieRow(c.title, movies, "row:cat:" + c.title, false, hc)
}
