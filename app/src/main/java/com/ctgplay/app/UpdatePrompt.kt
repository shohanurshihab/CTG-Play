package com.ctgplay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch

/** Shown when the app opens and a newer version is out: install it, or skip this version. */
@Composable
fun UpdatePrompt() {
    val v = Updater.available ?: return
    var hidden by remember(v) { mutableStateOf(false) }
    if (hidden || Store.skippedUpdate == v) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Dialog(onDismissRequest = { hidden = true }) {
        Column(
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Panel)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Update available", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("Version $v is ready. You have ${BuildConfig.VERSION_NAME}.", color = Dim, fontSize = 14.sp)
            if (Updater.status.isNotBlank() && Updater.busy) Text(Updater.status, color = Accent, fontSize = 13.sp)
            if (Updater.busy) {
                // Installing happens through a system confirmation screen that briefly covers this dialog, then
                // closes and reopens the app - this line stays up through all of that so it never looks stuck.
                Text("Don't close the app. A system screen will ask you to confirm, then the app restarts.", color = Dim, fontSize = 12.sp)
            }
            FocusButton("Install now", Modifier.fillMaxWidth(), primary = true, enabled = !Updater.busy) {
                scope.launch { Updater.install(ctx) }
            }
            FocusButton("Skip this version", Modifier.fillMaxWidth(), enabled = !Updater.busy) {
                Store.skippedUpdate = v
                hidden = true
            }
            FocusButton("Later", Modifier.fillMaxWidth(), enabled = !Updater.busy) { hidden = true }
        }
    }
}
