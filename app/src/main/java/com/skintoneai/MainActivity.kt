package com.skintoneai

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SkinToneScreen() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkinToneScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var videoUri by remember { mutableStateOf<Uri?>(null) }
    var processedFrame by remember { mutableStateOf<Bitmap?>(null) }
    var tone by remember { mutableFloatStateOf(0f) }
    var brightness by remember { mutableFloatStateOf(0f) }
    var smoothness by remember { mutableFloatStateOf(0.25f) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Choose a local video to begin.") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
        videoUri = it
        processedFrame = null
        message = if (it == null) "No video selected." else "Video selected. Play it or analyze a frame."
    }
    val exoPlayer = remember { ExoPlayer.Builder(context).build() }
    val engine = remember { SkinRetouchEngine(context) }
    val scope = rememberCoroutineScope()

    DisposableEffect(exoPlayer, engine) {
        onDispose { exoPlayer.release(); engine.close(); processedFrame?.recycle() }
    }
    LaunchedEffect(videoUri) {
        videoUri?.let {
            exoPlayer.setMediaItem(MediaItem.fromUri(it))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = false
        }
    }

    MaterialTheme {
        Scaffold(topBar = { TopAppBar(title = { Text("SkinToneAI") }) }) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("Offline AI video skin retouching", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { picker.launch("video/*") }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (videoUri == null) "Choose video" else "Choose another video")
                }
                if (videoUri != null) {
                    AndroidView(
                        factory = { ctx -> PlayerView(ctx).apply { player = exoPlayer; useController = true } },
                        modifier = Modifier.fillMaxWidth().height(220.dp)
                    )
                    Button(
                        enabled = !busy,
                        onClick = {
                            val selected = videoUri ?: return@Button
                            busy = true
                            message = "Running offline AI skin segmentation on a video frame…"
                            scope.launch {
                                try {
                                    val result = withContext(Dispatchers.Default) {
                                        val retriever = MediaMetadataRetriever()
                                        try {
                                            retriever.setDataSource(context, selected)
                                            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                                ?: error("Could not decode a frame from this video.")
                                            engine.resetTemporalMask()
                                            engine.process(frame, tone, brightness, smoothness, stabilize = false).also {
                                                frame.recycle()
                                            }
                                        } finally {
                                            retriever.release()
                                        }
                                    }
                                    processedFrame?.recycle()
                                    processedFrame = result
                                    message = "AI skin mask applied to the extracted preview frame."
                                } catch (e: Exception) {
                                    message = "Processing error: ${e.message ?: "Unknown error"}"
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (busy) "Processing…" else "AI retouch preview frame") }
                } else {
                    Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                        Text("Choose a video to preview and process.")
                    }
                }

                processedFrame?.let { frame ->
                    Text("Processed frame preview", style = MaterialTheme.typography.titleMedium)
                    Image(bitmap = frame.asImageBitmap(), contentDescription = "AI skin retouch preview", modifier = Modifier.fillMaxWidth())
                }

                HorizontalDivider()
                Text("Skin-only controls", style = MaterialTheme.typography.titleMedium)
                Text("Skin tone / warmth: ${"%.2f".format(tone)}")
                Slider(value = tone, onValueChange = { tone = it }, valueRange = -1f..1f)
                Text("Brightness: ${"%.2f".format(brightness)}")
                Slider(value = brightness, onValueChange = { brightness = it }, valueRange = -0.35f..0.35f)
                Text("Smoothness: ${"%.2f".format(smoothness)}")
                Slider(value = smoothness, onValueChange = { smoothness = it }, valueRange = 0f..1f)
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Card {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Development status", style = MaterialTheme.typography.titleSmall)
                        Text("The offline six-class AI model and skin-only adjustment controls are integrated for frame preview. Full-length video processing, audio-preserving MP4 export, progress/cancel handling and device-performance testing are still being developed.")
                    }
                }
            }
        }
    }
}
