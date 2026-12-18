package com.skintoneai

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SkinToneScreen() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkinToneScreen() {
    var videoUri by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { videoUri = it }
    val context = androidx.compose.ui.platform.LocalContext.current
    val exoPlayer = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(exoPlayer) { onDispose { exoPlayer.release() } }
    LaunchedEffect(videoUri) {
        videoUri?.let {
            exoPlayer.setMediaItem(MediaItem.fromUri(it))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = false
        }
    }
    MaterialTheme {
        Scaffold(topBar = { TopAppBar(title = { Text("SkinToneAI") }) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Offline video skin retouching", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { picker.launch("video/*") }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (videoUri == null) "Choose video" else "Choose another video")
                }
                if (videoUri != null) {
                    AndroidView(factory = { ctx -> PlayerView(ctx).apply { player = exoPlayer; useController = true } }, modifier = Modifier.fillMaxWidth().height(230.dp))
                } else {
                    Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) { Text("Selected video preview appears here") }
                }
                HorizontalDivider()
                Text("Retouch controls", style = MaterialTheme.typography.titleMedium)
                Text("AI skin-only controls will be enabled after segmentation and export are integrated.")
                Text("Planned controls: skin tone • brightness • smoothness")
                Text("Clothing, embroidery, stones and accessories must remain outside the skin mask.")
                Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Development build — not a finished retouching/export app", style = MaterialTheme.typography.titleSmall)
                    Text("This version selects and previews local videos. It does not alter or export them yet.")
                } }
            }
        }
    }
}
