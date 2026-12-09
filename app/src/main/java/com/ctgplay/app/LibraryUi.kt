package com.ctgplay.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

const val SOURCES = "sources://"

/** Poster grid used by Library, Search and My List. [header] can add full-width items above the posters. */
@Composable
fun PosterGrid(
    movies: List<Movie>,
    state: LazyGridState,
    screenKey: String,
    restoreUrl: String?,
    focusFirst: Boolean,
    initialDone: Boolean,
    onDone: () -> Unit,
    onOpen: (Movie) -> Unit,
    modifier: Modifier = Modifier,
    header: LazyGridScope.() -> Unit = {},
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (Device.tv) 128.dp else 104.dp),
        state = state,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = Pad, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        header()
        gridItemsIndexed(movies, key = { _, m -> m.url }) { i, m ->
            PosterCard(
                m,
                autoFocus = !initialDone && (if (restoreUrl != null) m.url == restoreUrl else (focusFirst && i == 0)),
                onAutoFocused = onDone,
                onFocus = { mv, _ -> Memory.setFocus(screenKey, mv.url) },
            ) { onOpen(m) }
        }
    }
}

// ---------------------------------------------------------------- library root (sources)

@Composable
fun LibraryRootScreen(onEnter: (Screen) -> Unit) {
    val sources = remember(RemoteConfig.revision) { Store.sources() }
    val state = remember { Memory.grid("library-root") }
    var initialDone by remember { mutableStateOf(false) }
    val restoreUrl = remember { Memory.takeRestore() }

    Column(Modifier.fillMaxSize()) {
        Text(
            "Library",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = Pad, vertical = 8.dp),
        )
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (Device.tv) 210.dp else 150.dp),
            state = state,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Pad, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            gridItemsIndexed(sources, key = { _, s -> s.url }) { i, s ->
                FolderTile(
                    s.name,
                    autoFocus = !initialDone && (if (restoreUrl != null) s.url == restoreUrl else i == 0),
                    onAutoFocused = { initialDone = true },
                ) {
                    Memory.setFocus("lib:$SOURCES", s.url)
                    onEnter(Screen.Library(s.url, s.name))
                }
            }
            item(key = "downloads") {
                FolderTile("Downloads (on this device)") { onEnter(Screen.Downloads) }
            }
        }
    }
}

// ---------------------------------------------------------------- one folder: tiles and posters

@Composable
fun LibraryScreen(
    url: String,
    title: String,
    onEnter: (Screen) -> Unit,
    onOpen: (Movie) -> Unit,
) {
    var entries by remember(url) { mutableStateOf<List<DirEntry>?>(null) }
    var error by remember(url) { mutableStateOf<String?>(null) }
    var attempt by remember(url) { mutableStateOf(0) }
    val savedFilter = remember(url) { Memory.libraryFilter(url) }
    var sortNew by remember(url) { mutableStateOf(savedFilter.newestFirst) }
    var query by remember(url) { mutableStateOf(savedFilter.query) }
    var added by remember(url) { mutableStateOf(false) }
    var initialDone by remember(url) { mutableStateOf(false) }
    val restoreUrl = remember(url) { Memory.takeRestore() }
    val screenKey = "lib:$url"
    val gridState = remember(url) { Memory.grid(screenKey) }
    val rowName = remember(url) {
        url.trimEnd('/').split('/').takeLast(2).joinToString(" / ") { Uri.decode(it) }
    }
    val pathText = remember(url) { Uri.decode(url).substringAfter("://").trim('/') }

    LaunchedEffect(url, attempt) {
        error = null
        try {
            entries = Net.listDir(url, force = attempt > 0)
                .filter { !Names.isHidden(it.name) && (it.isDir || Names.isVideo(it.name)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not load"
        }
    }

    val list = entries
    val folders = remember(list, query, sortNew) {
        val f = list.orEmpty().filter {
            it.isDir && !Names.looksLikeTitle(it.name) &&
                (query.isBlank() || it.name.contains(query, ignoreCase = true))
        }
        if (sortNew) f.sortedByDescending { it.modified } else f.sortedBy { Names.natKey(it.name) }
    }
    val titles = remember(list, query, sortNew) {
        val t = list.orEmpty().filter {
            (!it.isDir || Names.looksLikeTitle(it.name)) &&
                (query.isBlank() || it.name.contains(query, ignoreCase = true))
        }
        val sorted = if (sortNew) t.sortedByDescending { it.modified } else t.sortedBy { Names.natKey(it.name) }
        val merged = sorted.map { it.toMovie() }
            .groupBy { "${Names.norm(it.title)}|${it.year ?: ""}|${it.tv}" }
            .map { (_, variants) ->
                val chosen = variants.maxByOrNull { it.modified } ?: variants.first()
                chosen.copy(serverUrls = variants.flatMap { it.serverUrls }.distinct())
            }
        // "Newest" = newest release (TMDB date when known, else the year in the name), then newest upload
        if (sortNew) merged.sortedWith(compareByDescending<Movie> { MetaRepo.releaseKey(it, disk = false) }.thenByDescending { it.modified }) else merged
    }

    // ---- genre / year / rating filters (use cached TMDB info; titles are looked up in the background)
    var fGenre by remember(url) { mutableStateOf<String?>(null) }
    var fDecade by remember(url) { mutableStateOf<String?>(null) }
    var fRating by remember(url) { mutableStateOf(0.0) }
    var showFilters by remember(url) { mutableStateOf(false) }
    var loaded by remember(url) { mutableStateOf(0) }
    val filtersActive = fGenre != null || fDecade != null || fRating > 0.0
    LaunchedEffect(titles, showFilters, filtersActive) {
        if (showFilters || filtersActive) {
            var n = 0
            for (m in titles) {
                MetaRepo.get(m)
                if (++n % 8 == 0) loaded = n
            }
            loaded = n
        }
    }
    val shown = remember(titles, fGenre, fDecade, fRating, loaded) {
        if (!filtersActive) titles else titles.filter { m ->
            val meta = MetaRepo.peek(m)
            val year = (meta?.date?.take(4) ?: m.year)?.toIntOrNull()
            (fGenre == null || meta?.genres?.split(" • ")?.contains(fGenre) == true) &&
                (fDecade == null || when (fDecade) {
                    "2020s" -> year != null && year >= 2020
                    "2010s" -> year != null && year in 2010..2019
                    "2000s" -> year != null && year in 2000..2009
                    else -> year != null && year < 2000
                }) &&
                (fRating <= 0.0 || (meta?.rating ?: 0.0) >= fRating)
        }
    }
    if (showFilters) {
        FiltersDialog(
            genres = remember(titles, loaded) {
                titles.mapNotNull { MetaRepo.peek(it)?.genres }.flatMap { it.split(" • ") }.filter { it.isNotBlank() }.distinct().sorted()
            },
            genre = fGenre, decade = fDecade, rating = fRating,
            progress = "$loaded / ${titles.size}",
            onGenre = { fGenre = it }, onDecade = { fDecade = it }, onRating = { fRating = it },
            onReset = { fGenre = null; fDecade = null; fRating = 0.0 },
            onDismiss = { showFilters = false },
        )
    }

    val controls: @Composable () -> Unit = {
        if (error != null) {
            FocusButton("Retry") { attempt++ }
        }
        FocusButton(if (sortNew) "Sort: Newest" else "Sort: A-Z") {
            sortNew = !sortNew
            Memory.saveLibraryFilter(url, Memory.LibraryFilter(query, sortNew))
        }
        if (titles.isNotEmpty()) {
            if (RemoteConfig.flag("library_filters")) FocusButton(if (filtersActive) "Filters •" else "Filters") { showFilters = true }
            FocusButton(if (added) "Added to Home" else "Add to Home") {
                Store.addRoot(Root(rowName, url))
                added = true
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (Device.tv) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 48.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(pathText, color = Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                controls()
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        Memory.saveLibraryFilter(url, Memory.LibraryFilter(query, sortNew))
                    },
                    singleLine = true,
                    placeholder = { Text("Filter") },
                    modifier = Modifier.width(170.dp),
                )
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    controls()
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        Memory.saveLibraryFilter(url, Memory.LibraryFilter(query, sortNew))
                    },
                    singleLine = true,
                    placeholder = { Text("Filter this folder") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        when {
            error != null -> Text(
                "Could not load: $error",
                color = Danger,
                modifier = Modifier.padding(horizontal = Pad, vertical = 16.dp),
            )
            list == null -> Text(
                "Loading...",
                color = Dim,
                modifier = Modifier.padding(horizontal = Pad, vertical = 16.dp),
            )
            titles.isEmpty() && folders.isEmpty() -> Text(
                "Nothing here.",
                color = Dim,
                modifier = Modifier.padding(horizontal = Pad, vertical = 16.dp),
            )
            titles.isEmpty() -> LazyVerticalGrid(
                columns = GridCells.Adaptive(if (Device.tv) 210.dp else 150.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = Pad, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                gridItemsIndexed(folders, key = { _, f -> f.url }) { i, f ->
                    FolderTile(
                        f.name,
                        autoFocus = !initialDone && (if (restoreUrl != null) f.url == restoreUrl else i == 0),
                        onAutoFocused = { initialDone = true },
                    ) {
                        Memory.setFocus(screenKey, f.url)
                        onEnter(Screen.Library(f.url, f.name))
                    }
                }
            }
            filtersActive && shown.isEmpty() -> Text(
                "No titles match these filters yet. Info is still being loaded for the rest ($loaded / ${titles.size}).",
                color = Dim,
                modifier = Modifier.padding(horizontal = Pad, vertical = 16.dp),
            )
            else -> PosterGrid(
                movies = shown,
                state = gridState,
                screenKey = screenKey,
                restoreUrl = restoreUrl,
                focusFirst = true,
                initialDone = initialDone,
                onDone = { initialDone = true },
                onOpen = onOpen,
                modifier = Modifier.fillMaxSize(),
                header = {
                    if (folders.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(folders, key = { it.url }) { f ->
                                    FocusButton(f.name) { onEnter(Screen.Library(f.url, f.name)) }
                                }
                            }
                        }
                    }
                },
            )
        }
    }
}

/** Genre / year / rating chooser for the Library. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FiltersDialog(
    genres: List<String>,
    genre: String?, decade: String?, rating: Double,
    progress: String,
    onGenre: (String?) -> Unit, onDecade: (String?) -> Unit, onRating: (Double) -> Unit,
    onReset: () -> Unit, onDismiss: () -> Unit,
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                .background(Panel)
                .padding(18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Filters", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("Uses TMDB info, which loads in the background ($progress done).", color = Dim, fontSize = 12.sp)
            Text("Genre", fontWeight = FontWeight.SemiBold)
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Chip("Any", genre == null) { onGenre(null) }
                genres.forEach { g -> Chip(g, genre == g) { onGenre(if (genre == g) null else g) } }
            }
            Text("Year", fontWeight = FontWeight.SemiBold)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Any", decade == null) { onDecade(null) }
                listOf("2020s", "2010s", "2000s", "Older").forEach { d -> Chip(d, decade == d) { onDecade(if (decade == d) null else d) } }
            }
            Text("Rating", fontWeight = FontWeight.SemiBold)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.0 to "Any", 6.0 to "6+", 7.0 to "7+", 8.0 to "8+").forEach { (v, l) -> Chip(l, rating == v) { onRating(v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FocusButton("Reset") { onReset() }
                FocusButton("Done", primary = true) { onDismiss() }
            }
        }
    }
}

// ---------------------------------------------------------------- search

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SearchScreen(onOpen: (Movie) -> Unit) {
    var query by remember { mutableStateOf("") }
    // On a TV the search runs when the keyboard's Search button is pressed (searching after every letter made the
    // remote keyboard crawl); on a phone it still follows the typing, after a short pause.
    var submitted by remember { mutableStateOf("") }
    val active = if (Device.tv) submitted else query
    val revision = Indexer.revision
    val results by produceState<List<Movie>>(Indexer.latest(if (Device.tv) 30 else 60), active, revision) {
        if (active.trim().length >= 2) {
            if (!Device.tv) delay(350) // wait for the next key press before searching
            value = withContext(Dispatchers.Default) { Indexer.search(active, if (Device.tv) 60 else 120) }
        } else {
            value = withContext(Dispatchers.Default) { Indexer.latest(if (Device.tv) 30 else 60) }
        }
    }
    var history by remember { mutableStateOf(Store.searches()) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val open: (Movie) -> Unit = { m ->
        Store.pushSearch(active)
        history = Store.searches()
        onOpen(m)
    }
    val focus = remember { FocusRequester() }
    val state = remember { Memory.grid("search") }
    val restoreUrl = remember { Memory.takeRestore() }
    var initialDone by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!Device.tv && restoreUrl == null) {
            delay(250)
            runCatching { focus.requestFocus() }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Pad, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    if (it.isEmpty()) submitted = ""
                },
                singleLine = true,
                placeholder = { Text(if (Device.tv) "Type, then press Search on the keyboard" else "Search movies and series") },
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    submitted = query
                    Store.pushSearch(query)
                    history = Store.searches()
                    keyboard?.hide()
                }),
                trailingIcon = if (query.isNotEmpty()) ({
                    Text("✕", modifier = Modifier.clickable { query = ""; submitted = "" }.padding(12.dp), color = Dim)
                }) else null,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus),
            )
            if (Indexer.items.isNotEmpty()) {
                FocusButton("Surprise me") {
                    Indexer.items.randomOrNull()?.let(onOpen)
                }
            }
        }
        if (active.trim().length < 2 && history.isNotEmpty()) {
            Row(
                Modifier.padding(horizontal = Pad),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Recent searches", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                FocusButton("Clear") {
                    Store.clearSearches()
                    history = emptyList()
                }
            }
            androidx.compose.foundation.lazy.LazyRow(
                contentPadding = PaddingValues(horizontal = Pad, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(history) { h -> FocusButton("🕘 " + h) { query = h; submitted = h } }
            }
        }
        if (Indexer.running) {
            Text(
                Indexer.status.ifEmpty { "Building the search index..." },
                color = Dim,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = Pad, vertical = 4.dp),
            )
        } else if (Indexer.count == 0) {
            Column(
                Modifier.padding(horizontal = Pad, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Search needs a one-time scan of your servers' folders.",
                    color = Dim,
                    fontSize = 14.sp,
                )
                FocusButton("Build search index", primary = true) { Indexer.rebuild() }
            }
        } else if (active.trim().length >= 2 && results.isEmpty()) {
            Text(
                "No titles match \"" + active.trim() + "\".",
                color = Dim,
                modifier = Modifier.padding(horizontal = Pad, vertical = 8.dp),
            )
        } else if (active.trim().length < 2) {
            Text(
                "Latest releases",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = Pad, vertical = 4.dp),
            )
        }
        PosterGrid(
            movies = results,
            state = state,
            screenKey = "search",
            restoreUrl = restoreUrl,
            focusFirst = false,
            initialDone = initialDone,
            onDone = { initialDone = true },
            onOpen = open,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

// ---------------------------------------------------------------- my list

@Composable
fun MyListScreen(onOpen: (Movie) -> Unit) {
    val movies = remember { Store.myList() }
    val state = remember { Memory.grid("list") }
    val restoreUrl = remember { Memory.takeRestore() }
    var initialDone by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Text(
            "My List",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = Pad, vertical = 8.dp),
        )
        if (movies.isEmpty()) {
            Text(
                "Nothing here yet. Open any movie or series and choose \"+ My List\".",
                color = Dim,
                modifier = Modifier.padding(horizontal = Pad),
            )
        } else {
            PosterGrid(
                movies = movies,
                state = state,
                screenKey = "list",
                restoreUrl = restoreUrl,
                focusFirst = true,
                initialDone = initialDone,
                onDone = { initialDone = true },
                onOpen = onOpen,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

// ---------------------------------------------------------------- downloads on this device

private fun localFiles(ctx: Context): List<File> =
    ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        ?.listFiles()
        ?.filter { it.isFile && Names.isVideo(it.name) }
        ?.sortedBy { it.name.lowercase() }
        .orEmpty()

private fun playLocal(ctx: Context, f: File) {
    ctx.startActivity(
        Intent(ctx, PlayerActivity::class.java)
            .putStringArrayListExtra("urls", arrayListOf(Uri.fromFile(f).toString()))
            .putStringArrayListExtra("names", arrayListOf(f.nameWithoutExtension))
            .putExtra("start", 0)
            .putExtra("key", "")
    )
}

@Composable
fun DownloadsScreen() {
    val ctx = LocalContext.current
    var files by remember { mutableStateOf(localFiles(ctx)) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Bg)
            .padding(horizontal = Pad, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Downloads", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "Files saved with the Save button. They play without internet and are removed if you uninstall the app.",
            color = Dim,
            fontSize = 13.sp,
        )
        if (files.isEmpty()) {
            Text("Nothing downloaded yet.", color = Dim)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(files, key = { it.absolutePath }) { f ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FocusRow(
                        f.name,
                        modifier = Modifier.weight(1f),
                        trailing = fmtSize(f.length()).ifEmpty { null },
                    ) { playLocal(ctx, f) }
                    FocusButton("Delete") {
                        f.delete()
                        files = localFiles(ctx)
                    }
                }
            }
        }
    }
}
