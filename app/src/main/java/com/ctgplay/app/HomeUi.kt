package com.ctgplay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class HeroInfo(val movie: Movie, val meta: Meta?)

/** Everything a home row needs from the home screen. */
class HomeCtx(
    val onFocus: (Movie, Meta?) -> Unit,
    val onOpen: (Movie) -> Unit,
    val restoreUrl: String?,
    val onRestored: () -> Unit,
)

@Composable
fun HomeScreen(onOpen: (Movie) -> Unit) {
    val roots = remember { Store.roots() }
    val recents = remember { Store.recents() }
    val myList = remember { Store.myList() }
    val indexRevision = Indexer.revision
    // newest by TMDB release date (cached data, year from the title as a fallback), computed off the UI thread
    // keeps the previous list while a new one is computed, so the row never blanks out and refills
    var added by remember { mutableStateOf<List<Movie>>(emptyList()) }
    LaunchedEffect(indexRevision) {
        val next = withContext(Dispatchers.Default) { Indexer.latest(30) }
        if (next.isNotEmpty() || added.isEmpty()) added = next
    }
    val cats = remember { HomeRows.categories() }
    val listState = remember { Memory.list("home") }
    // read only by HeroLayer/HeroTextLayer below, so moving focus redraws just the banner, not every row
    val hero = remember { mutableStateOf<HeroInfo?>(null) }
    val restoreUrl = remember { Memory.takeRestore() }
    var restored by remember { mutableStateOf(false) }
    val needKey = Store.tmdbKey.isBlank()

    val hc = remember(restored) {
        HomeCtx(
            onFocus = { m, meta ->
                Memory.setFocus("home", m.url)
                hero.value = HeroInfo(m, meta)
            },
            onOpen = onOpen,
            restoreUrl = if (restored) null else restoreUrl,
            onRestored = { restored = true },
        )
    }

    val rows: LazyListScope.() -> Unit = {
        if (recents.isNotEmpty()) {
            item(key = "recents") { MovieRow("Continue watching", recents, "row:recents", true, hc) }
        }
        if (myList.isNotEmpty()) {
            item(key = "mylist") { MovieRow("My List", myList, "row:mylist", false, hc) }
        }
        if (added.isNotEmpty()) {
            item(key = "added") { MovieRow("Latest releases", added, "row:added", false, hc) }
        }
        items(cats, key = { "cat:" + it.title }) { c -> CategoryRow(c, hc) }
        items(roots, key = { it.url }) { r -> LibraryRow(r, hc) }
        if (roots.isEmpty() && recents.isEmpty() && myList.isEmpty()) {
            item(key = "empty") {
                Text(
                    "No rows yet. Open Library, go into a folder and choose \"Add to Home\".",
                    color = Dim,
                    modifier = Modifier.padding(horizontal = Pad),
                )
            }
        }
    }

    if (Device.tv) {
        Box(Modifier.fillMaxSize()) {
            HeroLayer(
                hero,
                Modifier
                    .fillMaxWidth()
                    .height(360.dp)
            )
            Column(Modifier.fillMaxSize()) {
                HeroTextLayer(
                    hero,
                    needKey,
                    Modifier
                        .padding(horizontal = 48.dp)
                        .fillMaxWidth()
                        .height(140.dp),
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    rows()
                }
            }
        }
    } else {
        val featured = recents.firstOrNull() ?: added.firstOrNull() ?: myList.firstOrNull()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(key = "hero") { PhoneHero(featured, needKey, onOpen) }
            rows()
        }
    }
}

// ---------------------------------------------------------------- hero banners

@Composable
private fun HeroLayer(hero: State<HeroInfo?>, modifier: Modifier) {
    HeroBackdrop(hero.value?.meta?.backdrop, modifier)
}

@Composable
private fun HeroTextLayer(hero: State<HeroInfo?>, tip: Boolean, modifier: Modifier) {
    HeroText(hero.value, tip, modifier)
}

@Composable
fun HeroText(info: HeroInfo?, tip: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.Bottom) {
        if (info == null) {
            Text("Welcome", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                if (tip) "Add a free TMDB key in Settings to get posters and descriptions."
                else "Move down to pick something to watch.",
                color = Dim,
                fontSize = 14.sp,
            )
        } else {
            val m = info.movie
            val meta = info.meta
            Text(
                meta?.title ?: m.title,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val bits = listOfNotNull(
                m.year,
                if (m.tv) "Series" else null,
                meta?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
                meta?.genres,
            )
            if (bits.isNotEmpty()) {
                Text(bits.joinToString("   •   "), color = Dim, fontSize = 14.sp)
            }
            val overview = meta?.overview
            if (overview != null) {
                Text(
                    overview,
                    fontSize = 14.sp,
                    color = Color(0xFFDDE1E8),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth(0.6f),
                )
            }
        }
    }
}

/** Big banner at the top of the phone home screen. */
@Composable
fun PhoneHero(movie: Movie?, tip: Boolean, onOpen: (Movie) -> Unit) {
    val meta by produceState<Meta?>(null, movie?.url) {
        value = if (movie != null) MetaRepo.get(movie) else null
    }
    var inList by remember(movie?.url) { mutableStateOf(movie != null && Store.inList(movie.url)) }

    Box(
        Modifier
            .fillMaxWidth()
            .height(300.dp)
    ) {
        HeroBackdrop(meta?.backdrop ?: meta?.poster, Modifier.fillMaxSize(), sideFade = false)
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (movie == null) {
                Text("Welcome to CTG Play", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (tip) "Add a free TMDB key in Settings for posters and descriptions."
                    else "Search or open the Library to start watching.",
                    color = Dim,
                    fontSize = 14.sp,
                )
            } else {
                Text(
                    meta?.title ?: movie.title,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val bits = listOfNotNull(
                    movie.year,
                    if (movie.tv) "Series" else null,
                    meta?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
                    meta?.genres,
                )
                if (bits.isNotEmpty()) {
                    Text(bits.joinToString("  •  "), color = Dim, fontSize = 13.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FocusButton("Play", primary = true) { onOpen(movie) }
                    FocusButton(if (inList) "✓ My List" else "+ My List") {
                        inList = Store.toggleList(movie)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- rows

@Composable
fun MovieRow(title: String, movies: List<Movie>, memKey: String, showProgress: Boolean, hc: HomeCtx) {
    val state = remember(memKey) { Memory.list(memKey) }
    Column {
        Text(
            title,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = Pad, top = 4.dp),
        )
        LazyRow(
            state = state,
            contentPadding = PaddingValues(horizontal = Pad, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(if (Device.tv) 14.dp else 10.dp),
        ) {
            items(movies, key = { it.url }, contentType = { "poster" }) { m ->
                PosterCard(
                    m,
                    modifier = Modifier.width(PosterW),
                    autoFocus = hc.restoreUrl == m.url,
                    onAutoFocused = hc.onRestored,
                    progress = if (showProgress) Store.getFrac(m.url) else 0f,
                    onFocus = hc.onFocus,
                ) { hc.onOpen(m) }
            }
        }
    }
}

@Composable
fun LibraryRow(root: Root, hc: HomeCtx) {
    var movies by remember(root.url) { mutableStateOf<List<Movie>?>(null) }
    var error by remember(root.url) { mutableStateOf<String?>(null) }
    var attempt by remember(root.url) { mutableStateOf(0) }

    LaunchedEffect(root.url, attempt) {
        error = null
        try {
            val all = Net.listDir(root.url, force = attempt > 0)
                .filter { !Names.isHidden(it.name) && (it.isDir || Names.isVideo(it.name)) }
                .sortedByDescending { it.modified }
            val titles = all.filter { !it.isDir || Names.looksLikeTitle(it.name) }
            movies = (if (titles.isNotEmpty()) titles else all).map { it.toMovie() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not load"
        }
    }

    val list = movies
    val err = error
    when {
        list != null -> MovieRow(root.name, list, "row:" + root.url, false, hc)
        err != null -> Column(Modifier.padding(horizontal = Pad, vertical = 8.dp)) {
            Text(root.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("Could not load this folder: $err", color = Danger, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            FocusButton("Retry") { attempt++ }
        }
        else -> Column(Modifier.padding(horizontal = Pad, vertical = 8.dp)) {
            Text(root.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("Loading...", color = Dim, fontSize = 14.sp)
        }
    }
}
