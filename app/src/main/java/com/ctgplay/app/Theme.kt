package com.ctgplay.app

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

internal val Bg = Color(0xFF0A0C10)
internal val Panel = Color(0xFF161A22)
internal val PanelHi = Color(0xFF232937)
internal val Accent = Color(0xFFF2B33D)
internal val Dim = Color(0xFFA9B0BD)
internal val Danger = Color(0xFFFF8A80)

/** Set once at start: true on Android TV / boxes without a touchscreen. */
object Device {
    var tv: Boolean = false

    fun detect(c: android.content.Context) {
        val ui = c.getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager
        tv = ui.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            !c.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
    }
}

internal val Pad: Dp get() = if (Device.tv) 48.dp else 16.dp
internal val PosterW: Dp get() = if (Device.tv) 125.dp else 108.dp

/** Remembers scroll positions and the focused item so that Back lands where you left (TV). */
object Memory {
    data class LibraryFilter(val query: String = "", val newestFirst: Boolean = false)

    private val focus = HashMap<String, String>()
    private val lists = HashMap<String, LazyListState>()
    private val grids = HashMap<String, LazyGridState>()
    private val libraryFilters = HashMap<String, LibraryFilter>()
    var restore: String? = null

    fun list(key: String): LazyListState = lists.getOrPut(key) { LazyListState() }
    fun grid(key: String): LazyGridState = grids.getOrPut(key) { LazyGridState() }
    fun libraryFilter(url: String): LibraryFilter = libraryFilters[url] ?: LibraryFilter()
    fun saveLibraryFilter(url: String, filter: LibraryFilter) {
        libraryFilters[url] = filter
    }

    fun setFocus(screen: String, url: String) {
        focus[screen] = url
    }

    fun getFocus(screen: String): String? = focus[screen]

    fun takeRestore(): String? {
        val r = restore
        restore = null
        return r
    }

    fun reset() {
        focus.clear()
        lists.clear()
        grids.clear()
        libraryFilters.clear()
        restore = null
    }
}

// ---------------------------------------------------------------- navigation chrome

private val NAV_ITEMS = listOf(
    "home" to "Home",
    "search" to "Search",
    "list" to "My List",
    "library" to "Library",
    "settings" to "Settings",
)

/** Top bar on TV, bottom bar on phones. */
@Composable
fun Shell(current: String, onNav: (String) -> Unit, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Bg)
    ) {
        if (Device.tv) NavBar(current, onNav)
        if (Indexer.running) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { Indexer.progress },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = Accent,
                trackColor = PanelHi,
            )
            Text(
                Indexer.status,
                color = Dim,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = Pad, vertical = 2.dp),
            )
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            content()
        }
        if (!Device.tv) BottomBar(current, onNav)
    }
}

@Composable
fun NavBar(current: String, onNav: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 48.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "Fliz",
            color = Accent,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            modifier = Modifier.padding(end = 24.dp),
        )
        NAV_ITEMS.forEach { (id, label) ->
            NavTab(label, selected = id == current) { onNav(id) }
        }
    }
}

/**
 * TV focus marker that is easy to see from the couch: a soft gold halo plus a solid gold ring, drawn just outside the
 * element (so apply it before .clip). Draws nothing while the element is not focused.
 */
fun Modifier.focusGlow(focused: Boolean, corner: Dp = 8.dp): Modifier =
    if (!focused) this else this.drawBehind {
        val r = corner.toPx()
        val halo = 12.dp.toPx()
        val steps = 4
        for (i in 0 until steps) {
            val grow = halo * (steps - i) / steps
            drawRoundRect(
                color = Accent.copy(alpha = 0.10f + 0.07f * i),
                topLeft = androidx.compose.ui.geometry.Offset(-grow, -grow),
                size = androidx.compose.ui.geometry.Size(size.width + grow * 2, size.height + grow * 2),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(r + grow),
            )
        }
        val ring = 3.dp.toPx()
        drawRoundRect(
            color = Accent,
            topLeft = androidx.compose.ui.geometry.Offset(-ring / 2, -ring / 2),
            size = androidx.compose.ui.geometry.Size(size.width + ring, size.height + ring),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r + ring / 2),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = ring),
        )
    }

@Composable
fun NavTab(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Text(
        label,
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .focusGlow(focused, 20.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (focused) Color.White else if (selected) Color(0x33FFFFFF) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        color = if (focused) Color.Black else if (selected) Accent else Color.White,
        fontSize = 15.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
    )
}

@Composable
fun BottomBar(current: String, onNav: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Panel)
    ) {
        NAV_ITEMS.forEach { (id, label) ->
            Box(
                Modifier
                    .weight(1f)
                    .clickable { onNav(id) }
                    .padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 12.sp,
                    maxLines = 1,
                    color = if (id == current) Accent else Dim,
                    fontWeight = if (id == current) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- buttons and rows

@Composable
fun FocusButton(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused && enabled }
            .focusGlow(focused, 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (!enabled) PanelHi.copy(alpha = 0.5f) else if (focused) Color.White else if (primary) Accent else PanelHi)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Text(
            label,
            color = if (!enabled) Color.White.copy(alpha = 0.5f) else if (focused || primary) Color.Black else Color.White,
            fontSize = 15.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .focusGlow(focused, 20.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (focused) Color.White else if (selected) Accent else PanelHi)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp)
    ) {
        Text(
            label,
            color = if (focused || selected) Color.Black else Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
fun FocusRow(
    text: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    highlight: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .focusGlow(focused, 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) PanelHi else Panel)
            .border(2.dp, if (focused) Color.White else Color.Transparent, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
        if (trailing != null) {
            Text(
                trailing,
                color = if (highlight) Accent else Dim,
                fontSize = 13.sp,
                fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

@Composable
fun FolderTile(
    name: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
    onAutoFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fr = remember { FocusRequester() }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            if (Device.tv) {
                delay(150)
                runCatching { fr.requestFocus() }
            }
            onAutoFocused()
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(84.dp)
            .focusRequester(fr)
            .onFocusChanged { focused = it.isFocused }
            .focusGlow(focused, 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.linearGradient(
                    if (focused) listOf(Accent, Color(0xFFB8801F)) else listOf(PanelHi, Panel)
                )
            )
            .border(2.dp, if (focused) Color.White else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            name,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (focused) Color.Black else Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---------------------------------------------------------------- posters and hero

private val CardShape = RoundedCornerShape(10.dp)

@Composable
fun PosterCard(
    movie: Movie,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
    onAutoFocused: () -> Unit = {},
    progress: Float = 0f,
    onFocus: ((Movie, Meta?) -> Unit)? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val meta by produceState<Meta?>(null, movie.url) { value = MetaRepo.get(movie) }
    val scale by animateFloatAsState(if (focused) 1.07f else 1f, label = "scale")
    val fr = remember { FocusRequester() }

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            if (Device.tv) {
                delay(150)
                runCatching { fr.requestFocus() }
            }
            onAutoFocused()
        }
    }
    LaunchedEffect(focused, meta) {
        if (focused) {
            // on a TV, scrolling fast with the remote should not redraw the banner for every card it passes
            if (Device.tv) delay(90)
            onFocus?.invoke(movie, meta)
        }
    }

    Column(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .focusRequester(fr)
            .onFocusChanged { focused = it.isFocused }
            .focusGlow(focused, 10.dp)
            .clip(CardShape)
            .then(if (focused) Modifier.border(3.dp, Color.White, CardShape) else Modifier) // no border layer while idle
            .clickable(onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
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
                Text(
                    movie.title,
                    modifier = Modifier.padding(8.dp),
                    textAlign = TextAlign.Center,
                    fontSize = 15.sp,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (progress > 0f) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(5.dp)
                        .background(Color(0x99000000))
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(5.dp)
                            .background(Accent)
                    )
                }
            }
        }
        Column(Modifier.padding(top = 6.dp, start = 3.dp, end = 3.dp)) {
            Text(
                movie.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (focused) Color.White else Color(0xFFD0D5DE),
            )
            val sub = listOfNotNull(movie.year, if (movie.tv) "Series" else null).joinToString(" · ")
            if (sub.isNotEmpty()) {
                Text(sub, fontSize = 11.sp, color = Dim, maxLines = 1)
            }
        }
    }
}

@Composable
fun HeroBackdrop(url: String?, modifier: Modifier = Modifier, sideFade: Boolean = true) {
    Box(modifier) {
        Crossfade(targetState = url, animationSpec = tween(if (Device.tv) 150 else 500), label = "backdrop") { u ->
            if (u != null) {
                AsyncImage(
                    model = u,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize())
            }
        }
        if (sideFade) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.horizontalGradient(listOf(Bg, Color(0xCC0A0C10), Color(0x330A0C10))))
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Bg)))
        )
    }
}
