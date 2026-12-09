package com.ctgplay.app

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import coil.Coil
import kotlinx.coroutines.launch
import coil.ImageLoader
import coil.memory.MemoryCache
import coil.disk.DiskCache
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        RemoteConfig.load()

        // one app for both: TVs and boxes without a touchscreen get the remote-control layout
        Device.detect(this)

        // posters: lighter bitmaps (half the memory), a bounded memory cache, and the app's own HTTP client
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .allowRgb565(true)
                .crossfade(false)
                .okHttpClient(Net.client)
                // posters are kept on disk, so scrolling back and later launches don't download them again
                .diskCache { DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(150L * 1024 * 1024).build() }
                .respectCacheHeaders(false)
                .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (Device.tv) 0.15 else 0.25).build() }
                .build()
        )

        Indexer.startIfNeeded()
        IndexWorker.schedule(this)
        // If the last thing this app did was commit a self-update install, the OS killed the process right after;
        // this is that same app reopening (by the OS or the user) with the new version now running. Say so once,
        // since the close itself has no visible progress of its own.
        val justUpdatedTo = Store.pendingUpdateVersion
        if (justUpdatedTo.isNotBlank()) {
            Store.pendingUpdateVersion = ""
            android.widget.Toast.makeText(this, "Updated to version $justUpdatedTo", android.widget.Toast.LENGTH_LONG).show()
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { RemoteConfig.refresh() }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            Updater.cleanup(this@MainActivity)
            Updater.check()
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFF2B33D),
                    background = Color(0xFF0A0C10),
                    surface = Color(0xFF161A22),
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    App(onExit = { finish() })
                    UpdatePrompt()
                }
            }
        }
    }
}
