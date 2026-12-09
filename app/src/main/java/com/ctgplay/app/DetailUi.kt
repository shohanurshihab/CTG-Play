package com.ctgplay.app

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import kotlinx.coroutines.launch

private fun startPlay(ctx: Context, movie: Movie, f: Folder, index: Int) {
    Store.pushRecent(movie)
    val subsJson = JSONArray(f.videos.map { v -> JSONArray(Names.subsFor(f, v).map { it.url }) })
    val serverUrls = (listOf(movie.url) + movie.serverUrls).distinct()
    val serversJson = JSONArray(serverUrls.map { url ->
        val source = Store.sources().firstOrNull { url.startsWith(it.url, ignoreCase = true) }
        org.json.JSONObject()
            .put("url", url)
            .put("label", source?.name ?: Uri.parse(url).host ?: url)
    })
    ctx.startActivity(
        Intent(ctx, PlayerActivity::class.java)
            .putStringArrayListExtra("urls", ArrayList(f.videos.map { it.url }))
            .putStringArrayListExtra("names", ArrayList(f.videos.map { Names.baseName(it.name) }))
            .putExtra("subs", subsJson.toString())
            .putExtra("servers", serversJson.toString())
            .putExtra("show", movie.title)
            .putExtra("start", index)
            .putExtra("key", movie.url)
    )
}

private fun enqueueDownload(ctx: Context, v: DirEntry) {
    try {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(v.url))
            .setTitle(v.name)
            .addRequestHeader("User-Agent", Net.UA)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_MOVIES, v.name)
        dm.enqueue(req)
        Toast.makeText(ctx, "Download started: " + v.name, Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(ctx, "Could not start the download", Toast.LENGTH_LONG).show()
    }
}

/** Options for one video file: play, play with another app, share details, copy link, save. */
@Composable
private fun FileMenu(movie: Movie, meta: Meta?, v: DirEntry, index: Int, folder: Folder, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var showInfo by remember { mutableStateOf(false) }
    val details = listOfNotNull(
        Names.baseName(v.name),
        fmtSize(v.size).takeIf { it.isNotEmpty() },
        Uri.parse(v.url).host,
    ).joinToString("  •  ")
    if (showInfo) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showInfo = false }) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Panel)
                    .padding(18.dp)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(meta?.title ?: movie.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                val line = listOfNotNull(
                    (meta?.date ?: movie.year)?.takeIf { it.isNotBlank() },
                    meta?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
                    meta?.genres,
                    if (movie.tv) "Series" else "Movie",
                ).joinToString("  •  ")
                if (line.isNotEmpty()) Text(line, color = Dim, fontSize = 14.sp)
                meta?.overview?.let { Text(it, fontSize = 14.sp) }
                Text("File", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                Text(v.name, fontSize = 13.sp)
                val info = listOfNotNull(
                    fmtSize(v.size).takeIf { it.isNotEmpty() }?.let { "Size: $it" },
                    v.modified.takeIf { it > 0 }?.let { "Added: " + java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(it)) },
                    "Format: " + Names.ext(v.name).uppercase(),
                    Uri.parse(v.url).host?.let { "Server: $it" },
                )
                info.forEach { Text(it, color = Dim, fontSize = 13.sp) }
                FocusButton("Close", Modifier.fillMaxWidth().padding(top = 8.dp)) { showInfo = false }
            }
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Panel)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(details, fontSize = 14.sp, color = Dim, maxLines = 4)
            FocusButton("Play", Modifier.fillMaxWidth(), primary = true) {
                onDismiss()
                startPlay(ctx, movie, folder, index)
            }
            FocusButton("Play with...", Modifier.fillMaxWidth()) {
                onDismiss()
                try {
                    ctx.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(v.url), "video/*"),
                            "Play with",
                        )
                    )
                } catch (e: Exception) {
                    Toast.makeText(ctx, "No other player installed", Toast.LENGTH_LONG).show()
                }
            }
            FocusButton("Details", Modifier.fillMaxWidth()) { showInfo = true }
            FocusButton("Share link", Modifier.fillMaxWidth()) {
                onDismiss()
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, movie.title)
                    .putExtra(Intent.EXTRA_TEXT, v.url)
                ctx.startActivity(Intent.createChooser(send, "Share"))
            }
            FocusButton("Copy link", Modifier.fillMaxWidth()) {
                onDismiss()
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Video link", v.url))
                Toast.makeText(ctx, "Link copied", Toast.LENGTH_SHORT).show()
            }
            if (!Device.tv) {
                FocusButton("Save to device", Modifier.fillMaxWidth()) {
                    onDismiss()
                    enqueueDownload(ctx, v)
                }
            }
            FocusButton("Close", Modifier.fillMaxWidth(), onClick = onDismiss)
        }
    }
}

@Composable
private fun FileRow(
    text: String,
    trailing: String?,
    highlight: Boolean,
    onMenu: () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FocusRow(text, Modifier.weight(1f), trailing, highlight, onClick)
        FocusButton("⋮", onClick = onMenu)
    }
}

@Composable
fun DetailScreen(movie: Movie, onOpen: (Movie) -> Unit) {
    val ctx = LocalContext.current
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val hp = if (wide) 0.dp else Pad

    val meta by produceState<Meta?>(null, movie.url) { value = MetaRepo.get(movie) }
    var root by remember(movie.url) { mutableStateOf<Folder?>(null) }
    var error by remember(movie.url) { mutableStateOf<String?>(null) }
    var season by remember(movie.url) { mutableStateOf<DirEntry?>(null) }
    var seasonFolder by remember(movie.url) { mutableStateOf<Folder?>(null) }
    var inList by remember(movie.url) { mutableStateOf(Store.inList(movie.url)) }
    var cast by remember(movie.url) { mutableStateOf<List<String>>(emptyList()) }
    var similar by remember(movie.url) { mutableStateOf<List<Movie>>(emptyList()) }
    var focusedOnce by remember(movie.url) { mutableStateOf(false) }
    val playFocus = remember { FocusRequester() }
    var menu by remember(movie.url) { mutableStateOf<Triple<DirEntry, Int, Folder>?>(null) }
    menu?.let { (v, i, f) ->
        FileMenu(movie.copy(serverUrls = (listOf(movie.url) + movie.serverUrls).distinct()), meta, v, i, f) { menu = null }
    }

    LaunchedEffect(movie.url) {
        try {
            if (movie.isFolder) {
                val f = Net.folder(movie.url)
                root = f
                if (f.videos.isEmpty() && f.dirs.isNotEmpty()) {
                    season = f.dirs.sortedBy { Names.natKey(it.name) }.first()
                }
            } else {
                val parent = movie.url.substringBeforeLast('/') + "/"
                val f = Net.folder(parent)
                val me = f.videos.firstOrNull { it.url == movie.url }
                    ?: DirEntry(movie.rawName, movie.url, false, 0, 0)
                val base = Names.baseName(me.name)
                root = Folder(
                    listOf(me),
                    f.subs.filter { it.name.startsWith(base, ignoreCase = true) },
                    emptyList(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (movie.isFolder) {
                error = e.message ?: "Could not load folder"
            } else {
                root = Folder(
                    listOf(DirEntry(movie.rawName, movie.url, false, 0, 0)),
                    emptyList(),
                    emptyList(),
                )
            }
        }
    }

    LaunchedEffect(season?.url) {
        val s = season
        if (s != null) {
            seasonFolder = null
            try {
                seasonFolder = Net.folder(s.url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not load season"
            }
        }
    }

    // cast and "more like this" (needs a TMDB key and the search index)
    LaunchedEffect(meta?.tmdbId) {
        val id = meta?.tmdbId
        val key = Store.tmdbKey
        if (id != null && key.isNotBlank()) {
            val kind = if (movie.tv) "tv" else "movie"
            cast = Tmdb.cast(key, kind, id)
            val recs = Tmdb.recommendations(key, kind, id)
            similar = Indexer.matchTitles(recs).filter { it.url != movie.url }.take(15)
        }
    }

    val r = root
    val playbackMovie = remember(movie, Indexer.revision) {
        movie.copy(serverUrls = Indexer.matchServers(movie))
    }
    val seasons = remember(r) { r?.dirs.orEmpty().sortedBy { Names.natKey(it.name) } }
    val epFolder: Folder? = if (r != null && r.videos.isNotEmpty()) r else seasonFolder
    val focusIdx = remember(epFolder) {
        val i = epFolder?.videos?.indexOfFirst { Store.getPos(it.url) > 0 } ?: -1
        if (i >= 0) i else 0
    }
    val target: Pair<Folder, Int>? = epFolder?.takeIf { it.videos.isNotEmpty() }?.let { it to focusIdx }
    val tPos = target?.let { Store.getPos(it.first.videos[it.second].url) } ?: 0L
    val playLabel = when {
        target == null -> "Loading..."
        tPos > 0 -> "Resume " + fmtTime(tPos)
        else -> "Play"
    }

    LaunchedEffect(target != null) {
        if (target != null && !focusedOnce) {
            if (Device.tv) {
                delay(250)
                runCatching { playFocus.requestFocus() }
            }
            focusedOnce = true
        }
    }

    val content: LazyListScope.() -> Unit = {
        item(key = "head") {
            Column(Modifier.padding(horizontal = hp)) {
                Text(
                    meta?.title ?: movie.title,
                    fontSize = if (wide) 28.sp else 24.sp,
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
                    Text(bits.joinToString("   •   "), color = Dim, fontSize = 14.sp)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FocusButton(playLabel, Modifier.focusRequester(playFocus), primary = true) {
                        target?.let {
                            startPlay(ctx, movie.copy(serverUrls = playbackMovie.serverUrls), it.first, it.second)
                        }
                    }
                    FocusButton(if (inList) "✓ My List" else "+ My List") {
                        inList = Store.toggleList(movie)
                    }
                    target?.let {
                        val ep = it.first.videos[it.second]
                        var watched by remember(ep.url) { mutableStateOf(Store.isDone(ep.url)) }
                        FocusButton(if (watched) "Remove watched" else "Mark watched") {
                            watched = !watched
                            Store.setDone(ep.url, watched)
                        }
                    }
                    val trailerId = meta?.tmdbId
                    if (trailerId != null) {
                        FocusButton("Trailer") {
                            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                                val url = Tmdb.trailerUrl(Store.tmdbKey, if (movie.tv) "tv" else "movie", trailerId)
                                if (url != null) {
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                } else {
                                    Toast.makeText(ctx, "No trailer found", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
                val overview = meta?.overview
                if (overview != null) {
                    Text(
                        overview,
                        fontSize = 14.sp,
                        color = Color(0xFFDDE1E8),
                        maxLines = if (wide) 4 else 6,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                if (cast.isNotEmpty()) {
                    Text(
                        "Cast: " + cast.joinToString(", "),
                        fontSize = 13.sp,
                        color = Dim,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }

        if (error != null) {
            item(key = "err") {
                Text("Could not load: $error", color = Danger, modifier = Modifier.padding(horizontal = hp))
            }
        } else if (r == null) {
            item(key = "loading") {
                Text("Loading files...", color = Dim, modifier = Modifier.padding(horizontal = hp))
            }
        } else {
            if (r.videos.isEmpty() && seasons.isNotEmpty()) {
                item(key = "seasons") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = hp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(seasons, key = { it.url }) { s ->
                            Chip(s.name, selected = season?.url == s.url) { season = s }
                        }
                    }
                }
            }
            val ef = epFolder
            if (ef != null && ef.videos.isNotEmpty()) {
                itemsIndexed(ef.videos, key = { _, v -> v.url }) { i, v ->
                    val pos = Store.getPos(v.url)
                    Box(Modifier.padding(horizontal = hp)) {
                        FileRow(
                            text = (if (ef.videos.size > 1) "${i + 1}.  " else "") + Names.baseName(v.name),
                            trailing = if (pos > 0) "Resume ${fmtTime(pos)}"
                            else if (Store.isDone(v.url)) "Watched"
                            else fmtSize(v.size).ifEmpty { null },
                            highlight = pos > 0,
                            onMenu = { menu = Triple(v, i, ef) },
                        ) {
                            startPlay(ctx, movie.copy(serverUrls = playbackMovie.serverUrls), ef, i)
                        }
                    }
                }
            } else if (ef == null && seasons.isNotEmpty()) {
                item(key = "eploading") {
                    Text("Loading episodes...", color = Dim, modifier = Modifier.padding(horizontal = hp))
                }
            } else {
                item(key = "none") {
                    Text("No video files found here.", color = Dim, modifier = Modifier.padding(horizontal = hp))
                }
            }
        }

        if (similar.isNotEmpty()) {
            item(key = "similar") {
                Column {
                    Text(
                        "More like this",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = hp, top = 12.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = hp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(similar, key = { it.url }) { m ->
                            PosterCard(m, Modifier.width(PosterW)) { onOpen(m) }
                        }
                    }
                }
            }
        }
    }

    if (wide) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Bg)
        ) {
            HeroBackdrop(meta?.backdrop, Modifier.fillMaxSize())
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x990A0C10))
            )
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = Pad, vertical = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                Box(
                    Modifier
                        .width(180.dp)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PanelHi),
                    contentAlignment = Alignment.Center,
                ) {
                    val poster = meta?.poster
                    if (poster != null) {
                        AsyncImage(
                            model = poster,
                            contentDescription = movie.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(movie.title, textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp))
                    }
                }
                LazyColumn(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    content()
                }
            }
        }
    } else {
        LazyColumn(
            Modifier
                .fillMaxSize()
                .background(Bg),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "backdrop") {
                HeroBackdrop(
                    meta?.backdrop ?: meta?.poster,
                    Modifier
                        .fillMaxWidth()
                        .height(210.dp),
                    sideFade = false,
                )
            }
            content()
        }
    }
}
