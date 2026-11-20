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

    @Volatile
    private var byTitle: Map<String, List<Movie>>? = null

    var count by mutableStateOf(0)
    var running by mutableStateOf(false)
    var status by mutableStateOf("")
    var revision by mutableStateOf(0)
        private set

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
        items = list
        byTitle = null
        count = list.size
        revision++
    }

    fun startIfNeeded() {
        load()
        if (!running) rebuild()
    }

    fun rebuild() {
        if (running) return
        running = true
        status = "Starting..."
        scope.launch { crawl() }
    }

    private suspend fun crawl() {
        val found = ConcurrentHashMap<String, Movie>()
        val pages = AtomicInteger(0)
        val gate = Semaphore(6)
        try {
            coroutineScope {
                fun visit(url: String, depth: Int, self: DirEntry?) {
                    launch {
                        if (found.size >= MAX_ITEMS) return@launch
                        val entries = try {
                            gate.withPermit { Net.listDir(url, force = true, store = false) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            return@launch
                        }
                        val n = pages.incrementAndGet()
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
            save(list)
            items = list
            byTitle = null
            count = list.size
            revision++
            status = "Indexed ${list.size} titles"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "Indexing failed: " + (e.message ?: "unknown error")
        } finally {
            running = false
        }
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

    fun search(q: String): List<Movie> {
        val t = q.trim().lowercase()
        if (t.length < 2) return emptyList()
        val hits = dedupe(items).filter { it.title.lowercase().contains(t) }
        return hits.sortedBy { if (it.title.lowercase().startsWith(t)) 0 else 1 }.take(150)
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

    /** Library entries whose title equals one of [titles] (used for "More like this"). */
    fun matchTitles(titles: List<String>): List<Movie> {
        val map = byTitle ?: items.groupBy { Names.norm(it.title) }.also { byTitle = it }
        return titles.mapNotNull { map[Names.norm(it)]?.firstOrNull() }.distinctBy { it.url }
    }

    fun matchServers(movie: Movie): List<String> {
        val key = "${Names.norm(movie.title)}|${movie.year ?: ""}|${movie.tv}"
        val matches = dedupe(items).filter {
            "${Names.norm(it.title)}|${it.year ?: ""}|${it.tv}" == key
        }
        return (movie.serverUrls + matches.flatMap { it.serverUrls }).distinct()
    }
}
