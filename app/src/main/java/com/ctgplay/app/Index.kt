package com.ctgplay.app

import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Crawls every source once, remembers all movie / show folders in a file and answers search queries from it.
 * The directory servers have no search of their own, so this index is what makes Search and "More like this" work.
 */
object Indexer {
    // folders that are never movies or series
    private val EXCLUDE = setOf(
        "games", "softwares", "software", "apps", "android", "ebooks", "books",
        "music", "songs", "pictures", "wallpapers",
    )
    private const val MAX_DEPTH = 6
    private const val MAX_ITEMS = 40000

    @Volatile
    var items: List<Movie> = emptyList()

    /** Lookup tables built once per index, so Search and the details page never scan 40k titles on the UI thread. */
    private class Snap(
        val items: List<Movie>,
        val lower: Array<String>,
        val byKey: HashMap<String, Movie>,
        val byNorm: HashMap<String, List<Movie>>,
    )

    @Volatile
    private var snap: Snap? = null

    private const val DAY = 24L * 60 * 60 * 1000

    private fun key(m: Movie) = "${Names.norm(m.title)}|${m.year ?: ""}|${m.tv}"

    private fun snapshot(): Snap {
        val list = items
        snap?.let { if (it.items === list) return it }
        val byKey = HashMap<String, Movie>(list.size * 2)
        for (x in list) byKey.merge(key(x), x) { a, b -> a.copy(serverUrls = (a.serverUrls + b.serverUrls).distinct()) }
        val s = Snap(list, Array(list.size) { list[it].title.lowercase() }, byKey, HashMap(list.groupBy { Names.norm(it.title) }))
        snap = s
        return s
    }

    var count by mutableStateOf(0)
    var running by mutableStateOf(false)
    var status by mutableStateOf("")
    var revision by mutableStateOf(0)
        private set

    /** 0..1 while indexing. Total folders are unknown up front, so this is finished/discovered and never goes backwards. */
    var progress by mutableStateOf(0f)
        private set

    private val claim = java.util.concurrent.atomic.AtomicBoolean(false)
    private fun take(): Boolean = claim.compareAndSet(false, true)

    /** True when the saved index is missing or older than a day. */
    fun isStale(): Boolean {
        val f = file()
        return items.isEmpty() || !f.exists() || System.currentTimeMillis() - f.lastModified() > DAY
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun file() = File(Store.appContext.filesDir, "index.jsonl")

    /** Reads the saved index from disk (once). */
    fun load() {
        if (items.isNotEmpty()) return
        val saved = AtomicFile(file())
        val list = ArrayList<Movie>()
        try {
            saved.openRead().bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { line ->
                    if (line.isNotBlank()) {
                        try {
                            list.add(Movie.fromJson(JSONObject(line)))
                        } catch (e: Exception) {
                            // skip a damaged line
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // unreadable file: treat as empty
        }
        items = list // saved already deduped and sorted, so no second pass over 40k titles at launch
        snap = null
        snapshot()
        count = items.size
        revision++
    }

    /** Called once at start. Everything heavy runs off the UI thread, and servers are only re-crawled when the saved index is a day old. */
    fun startIfNeeded() {
        scope.launch {
            Store.migrateMeta()
            load()
            if (isStale() && !running) {
                if (Device.tv && items.isNotEmpty()) delay(10_000) // let the screen settle before the crawl starts
                rebuild()
            }
        }
    }

    fun rebuild() {
        if (!take()) return
        running = true
        progress = 0f
        status = "Starting..."
        scope.launch { crawl(if (Device.tv) 2 else 6) }
    }

    /** For the background worker: runs a crawl to the end. Returns false if another crawl was already running or it failed. */
    suspend fun rebuildAndWait(parallel: Int): Boolean {
        if (!take()) return false
        running = true
        progress = 0f
        status = "Starting..."
        return crawl(parallel)
    }

    private suspend fun crawl(parallel: Int): Boolean {
        val found = ConcurrentHashMap<String, Movie>()
        val pages = AtomicInteger(0)
        val queued = AtomicInteger(0)
        val gate = Semaphore(parallel)
        var ok = false
        try {
            coroutineScope {
                fun visit(url: String, depth: Int, self: DirEntry?) {
                    queued.incrementAndGet()
                    launch {
                        if (found.size >= MAX_ITEMS) return@launch
                        val entries = try {
                            gate.withPermit { Net.listDir(url, force = true, store = false) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            pages.incrementAndGet()
                            return@launch
                        }
                        val n = pages.incrementAndGet()
                        val p = minOf(0.97f, n.toFloat() / maxOf(1, queued.get()))
                        if (p > progress) progress = p
                        if (n % 5 == 0) status = "Indexing... $n folders, ${found.size} titles"

                        // a folder that holds video files directly is a movie / show folder itself
                        val hasVideo = entries.any { !it.isDir && Names.isVideo(it.name) }
                        if (hasVideo && self != null) {
                            val m = self.toMovie()
                            mergeTitle(found, m)
                            return@launch
                        }
                        for (d in entries) {
                            if (Names.isHidden(d.name) || Names.isSubDir(d.name)) continue
                            if (!d.isDir) {
                                if (Names.isVideo(d.name)) mergeTitle(found, d.toMovie())
                            } else if (d.name.lowercase() in EXCLUDE) {
                                continue
                            } else if (Names.looksLikeTitle(d.name)) {
                                mergeTitle(found, d.toMovie())
                            } else if (depth < MAX_DEPTH) {
                                visit(d.url, depth + 1, d)
                            }
                        }
                    }
                }
                for (s in Store.sources()) visit(s.url, 0, null)
            }

            val list = dedupe(found.values.toList()).sortedByDescending { it.modified }
            if (list.isEmpty() && items.isNotEmpty()) {
                status = "Indexing found nothing; kept the previous index"
                return false
            }
            save(list)
            items = list
            snap = null
            snapshot()
            count = list.size
            revision++
            status = "Indexed ${list.size} titles"
            progress = 1f
            ok = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "Indexing failed: " + (e.message ?: "unknown error")
        } finally {
            running = false
            claim.set(false)
        }
        return ok
    }

    private fun save(list: List<Movie>) {
        val saved = AtomicFile(file())
        val stream = saved.startWrite()
        try {
            val writer = stream.bufferedWriter(Charsets.UTF_8)
            for (m in list) {
                writer.write(m.toJson().toString())
                writer.newLine()
            }
            writer.flush()
            saved.finishWrite(stream)
        } catch (e: Exception) {
            saved.failWrite(stream)
            throw e
        }
    }

    fun search(q: String, limit: Int = 150): List<Movie> {
        val t = q.trim().lowercase()
        if (t.length < 2) return emptyList()
        val words = t.split(' ').filter { it.isNotEmpty() }
        val s = snapshot()
        val first = ArrayList<Movie>()
        val rest = ArrayList<Movie>()
        for (i in s.lower.indices) {
            val l = s.lower[i]
            if (words.all { l.contains(it) }) {
                if (l.startsWith(t)) first.add(s.items[i]) else rest.add(s.items[i])
                if (first.size >= limit) break
            }
        }
        return (first + rest).take(limit)
    }

    @Volatile
    private var latestCache: Pair<List<Movie>, List<Movie>>? = null

    /**
     * Newest titles by release date, from memory only. The old code asked the disk for every title's
     * cached TMDB file on every comparison of the sort (over a million file reads for 40k titles), which
     * is what made the app crawl every time it opened. Keys are now computed once per index and never hit the disk.
     */
    fun latest(n: Int): List<Movie> {
        val list = items
        latestCache?.let { if (it.first === list && it.second.size >= n) return it.second.take(n) }
        val keyed = list.map { it to MetaRepo.releaseKey(it, disk = false) }
        val top = keyed.sortedByDescending { it.second }.take(maxOf(n, 60)).map { it.first }
        latestCache = list to top
        return top.take(n)
    }

    private fun mergeTitle(found: ConcurrentHashMap<String, Movie>, movie: Movie) {
        val key = "${Names.norm(movie.title)}|${movie.year ?: ""}|${movie.tv}"
        found.merge(key, movie) { a, b ->
            val urls = (a.serverUrls + b.serverUrls).distinct()
            val chosen = if (b.modified > a.modified) b else a
            chosen.copy(serverUrls = urls, url = urls.first())
        }
    }

    private fun dedupe(list: List<Movie>): List<Movie> =
        list.groupBy { "${Names.norm(it.title)}|${it.year ?: ""}|${it.tv}" }
            .map { (_, variants) ->
                val chosen = variants.maxByOrNull { it.modified } ?: variants.first()
                chosen.copy(serverUrls = variants.flatMap { it.serverUrls }.distinct(), url = chosen.url)
            }

    /** Library entries matching TMDB list entries (same title, same kind, year within 1), newest release first when [byDate]. */
    fun matchRelease(cands: List<Tmdb.Cand>, tv: Boolean, byDate: Boolean): List<Movie> {
        val map = snapshot().byNorm
        val seen = HashSet<String>()
        val out = ArrayList<Pair<String, Movie>>()
        for (c in cands) {
            val list = map[Names.norm(c.title)] ?: continue
            val hit = list.firstOrNull { m ->
                m.tv == tv && (c.year == null || m.year == null || kotlin.math.abs((m.year.toIntOrNull() ?: 0) - (c.year.toIntOrNull() ?: 0)) <= 1)
            } ?: continue
            if (seen.add(hit.url)) out.add((c.date ?: "") to hit)
        }
        return (if (byDate) out.sortedByDescending { it.first } else out).map { it.second }
    }

    /** Library entries whose title equals one of [titles] (used for "More like this"). */
    fun matchTitles(titles: List<String>): List<Movie> {
        val map = snapshot().byNorm
        return titles.mapNotNull { map[Names.norm(it)]?.firstOrNull() }.distinctBy { it.url }
    }

    fun matchServers(movie: Movie): List<String> {
        val hit = snapshot().byKey[key(movie)]
        return (movie.serverUrls + (hit?.serverUrls ?: emptyList())).distinct()
    }
}
