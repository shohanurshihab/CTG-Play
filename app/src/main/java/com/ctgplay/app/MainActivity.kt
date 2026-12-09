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

        // one app for both: TVs and boxes without a touchscreen get the remote-control layout
        Device.detect(this)

        // posters: lighter bitmaps (half the memory), a bounded memory cache, and the app's own HTTP client
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .allowRgb565(true)
                .crossfade(false)
                .okHttpClient(Net.client)
                .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (Device.tv) 0.15 else 0.25).build() }
                .build()
        )

        Indexer.startIfNeeded()
        IndexWorker.schedule(this)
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
