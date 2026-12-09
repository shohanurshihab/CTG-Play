package com.ctgplay.app

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SettingsScreen() {
    var key by remember { mutableStateOf(Store.tmdbKeyOverride) }
    var subs by remember { mutableStateOf(Store.subsDefault) }
    var autoNext by remember { mutableStateOf(Store.autoNext) }
    var sources by remember(RemoteConfig.revision) { mutableStateOf(Store.sources()) }
    var cfgUrl by remember { mutableStateOf(Store.configUrl) }
    var roots by remember { mutableStateOf(Store.roots()) }
    var newUrl by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    val w = if (Device.tv) 0.6f else 1f
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Pad, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", fontSize = 26.sp, fontWeight = FontWeight.Bold)

        // ---- posters
        Text("TMDB API key (v3), for posters, descriptions and cast", fontSize = 16.sp)
        Text("A key is already built into this app. Leave the box empty to use it, or paste your own to replace it.", color = Dim, fontSize = 13.sp)
        OutlinedTextField(
            value = key,
            onValueChange = {
                key = it
                Store.tmdbKeyOverride = it
                MetaRepo.authFailed = false
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(w),
        )

        // ---- player
        Text("Player", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        FocusButton("Subtitles on by default: " + (if (subs) "ON" else "OFF")) {
            subs = !subs
            Store.subsDefault = subs
        }
        var soft by remember { mutableStateOf(Store.softMode) }
        FocusButton("Software decoders: " + arrayOf("Automatic (only when needed)", "Audio always", "Audio + video always")[soft]) {
            soft = (soft + 1) % 3
            Store.softMode = soft
        }
        Text(
            "Automatic uses software decoding only for a track the device can't play itself (for example AC3 / DTS audio). " +
                "Software video can stutter on weak TVs, so leave video on Automatic unless a picture won't play. Applies the next time you open a video.",
            color = Dim, fontSize = 13.sp,
        )
        var intro by remember { mutableStateOf(Store.introSeconds) }
        FocusButton("Skip intro button jumps: $intro s") {
            intro = when (intro) { 60 -> 85; 85 -> 90; 90 -> 120; else -> 60 }
            Store.introSeconds = intro
        }
        FocusButton("Play next episode automatically: " + (if (autoNext) "ON" else "OFF")) {
            autoNext = !autoNext
            Store.autoNext = autoNext
        }

        // ---- remote config
        Text("Remote config", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        Text(
            "Servers, the TMDB key and feature switches can be updated from a config file without a new app version. " +
                "Your own server list and TMDB key (set below) always take priority.",
            color = Dim, fontSize = 13.sp,
        )
        Text(RemoteConfig.describe() + if (RemoteConfig.status.isNotBlank()) ". " + RemoteConfig.status else "", color = Dim, fontSize = 13.sp)
        OutlinedTextField(
            value = cfgUrl,
            onValueChange = {
                cfgUrl = it
                Store.configUrl = it
            },
            singleLine = true,
            placeholder = { Text("Config URL (empty = default)") },
            modifier = Modifier.fillMaxWidth(w),
        )
        FocusButton("Refresh config now") {
            scope.launch {
                val changed = RemoteConfig.refresh(force = true)
                sources = Store.sources()
                note = if (changed) "Config updated." else RemoteConfig.status.ifBlank { "No change." }
            }
        }

        // ---- servers
        Text("Servers", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        if (Store.sourcesFromConfig()) {
            Text("These servers come from the config file. Adding your own server replaces this list.", color = Dim, fontSize = 13.sp)
        }
        sources.forEach { s ->
            Row(
                Modifier.fillMaxWidth(w),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.url, color = Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FocusButton("Remove") {
                    Store.removeSource(s.url)
                    sources = Store.sources()
                    note = "Server removed. Rebuild the search index to update search."
                }
            }
        }
        Text("Add a server (an nginx-style \"Index of /\" address)", color = Dim, fontSize = 13.sp)
        OutlinedTextField(
            value = newUrl,
            onValueChange = { newUrl = it },
            singleLine = true,
            placeholder = { Text("https://example.com/files/") },
            modifier = Modifier.fillMaxWidth(w),
        )
        FocusButton("Add server") {
            var u = newUrl.trim()
            if (u.startsWith("http://") || u.startsWith("https://")) {
                if (!u.endsWith("/")) u += "/"
                val name = Uri.parse(u).host ?: u
                Store.addSource(Source(name, u))
                sources = Store.sources()
                newUrl = ""
                note = "Server added. Rebuild the search index to include it."
            } else {
                note = "The address must start with http:// or https://"
            }
        }

        // ---- search index
        Text("Search index", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        val indexLine = when {
            Indexer.running -> Indexer.status.ifEmpty { "Indexing..." }
            Indexer.count > 0 -> "${Indexer.count} titles indexed. " + Indexer.status
            else -> "Not built yet."
        }
        Text(indexLine, color = Dim, fontSize = 14.sp)
        if (!Indexer.running) {
            FocusButton("Rebuild search index") { Indexer.rebuild() }
        }

        // ---- app updates
        Text("App updates", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        Text("Installed: ${BuildConfig.VERSION_NAME}", color = Dim, fontSize = 14.sp)
        if (Updater.status.isNotBlank()) Text(Updater.status, color = if (Updater.available != null) Accent else Dim, fontSize = 14.sp)
        if (!Updater.busy) {
            FocusButton("Check for updates") { scope.launch { Updater.check() } }
            if (Updater.available != null) {
                FocusButton("Update to ${Updater.available}") { scope.launch { Updater.install(ctx) } }
            }
        }

        // ---- data
        Text("Data", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        FocusButton("Clear poster cache") {
            Store.clearMeta()
            MetaRepo.clearMem()
            note = "Poster cache cleared."
        }
        FocusButton("Clear watch history") {
            Store.clearHistory()
            note = "Watch history cleared. Reopen Home to see it."
        }
        FocusButton("Reset servers and home rows (back to the config / default servers)") {
            Store.resetSources()
            Store.resetRoots()
            sources = Store.sources()
            roots = Store.roots()
            note = "Reset. Reopen Home to see the rows."
        }

        val n = note
        if (n != null) {
            Text(n, color = Accent, fontSize = 14.sp)
        }

        Text("Home rows", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        if (roots.isEmpty()) {
            Text("No rows. Open a folder in Library and choose \"Add to Home\".", color = Dim)
        }
        roots.forEach { r ->
            Row(
                Modifier.fillMaxWidth(w),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(r.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                FocusButton("Remove") {
                    Store.removeRoot(r.url)
                    roots = Store.roots()
                }
            }
        }
    }
}
