package com.ctgplay.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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

    /** Library titles for one category (empty when TMDB is unreachable or nothing matches). */
    suspend fun load(c: Cat): List<Movie> = withContext(Dispatchers.IO) {
        val key = Store.tmdbKey
        if (key.isBlank()) return@withContext emptyList()
        val ck = c.path + c.params.toString() + c.pages
        val cands = cache[ck] ?: Tmdb.list(key, c.path, c.tv, c.params, c.pages).also { if (it.isNotEmpty()) cache[ck] = it }
        Indexer.matchRelease(cands, c.tv, c.byDate).take(40)
    }
}

@Composable
fun CategoryRow(c: Cat, hc: HomeCtx) {
    val movies by produceState<List<Movie>>(emptyList(), c, Indexer.revision) { value = HomeRows.load(c) }
    if (movies.size >= 3) MovieRow(c.title, movies, "row:cat:" + c.title, false, hc)
}
