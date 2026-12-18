package com.skintoneai

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    var previewBusy by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportedUri by remember { mutableStateOf<Uri?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("Choose a local video to begin.") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
        videoUri = it
        processedFrame?.recycle()
        processedFrame = null
        exportedUri = null
        message = if (it == null) "No video selected." else "Video selected. Adjust the skin-only controls."
    }
    val exoPlayer = remember { ExoPlayer.Builder(context).build() }
    val engine = remember { SkinRetouchEngine(context) }
    val scope = rememberCoroutineScope()

    DisposableEffect(exoPlayer, engine) {
        onDispose {
            exportJob?.cancel()
            exoPlayer.release()
            engine.close()
            processedFrame?.recycle()
        }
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
                Button(
                    enabled = !exporting && !previewBusy,
                    onClick = { picker.launch("video/*") },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (videoUri == null) "Choose video" else "Choose another video") }

                if (videoUri != null) {
                    AndroidView(
                        factory = { ctx -> PlayerView(ctx).apply { player = exoPlayer; useController = true } },
                        modifier = Modifier.fillMaxWidth().height(220.dp)
                    )
                    Button(
                        enabled = !exporting && !previewBusy,
                        onClick = {
                            val selected = videoUri ?: return@Button
                            previewBusy = true
                            message = "Running offline AI skin segmentation on a preview frame…"
                            scope.launch {
                                try {
                                    val result = withContext(Dispatchers.Default) {
                                        val retriever = android.media.MediaMetadataRetriever()
                                        try {
                                            retriever.setDataSource(context, selected)
                                            val frame = retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                                ?: error("Could not decode a frame from this video.")
                                            engine.resetTemporalMask()
                                            engine.process(frame, tone, brightness, smoothness, stabilize = false).also { frame.recycle() }
                                        } finally { retriever.release() }
                                    }
                                    processedFrame?.recycle()
                                    processedFrame = result
                                    message = "AI skin-only preview generated. Export processes the full video."
                                } catch (e: Exception) {
                                    message = "Preview error: ${e.message ?: "Unknown error"}"
                                } finally { previewBusy = false }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (previewBusy) "Analyzing…" else "Preview AI retouch") }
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
                Slider(enabled = !exporting, value = tone, onValueChange = { tone = it }, valueRange = -1f..1f)
                Text("Brightness: ${"%.2f".format(brightness)}")
                Slider(enabled = !exporting, value = brightness, onValueChange = { brightness = it }, valueRange = -0.35f..0.35f)
                Text("Smoothness: ${"%.2f".format(smoothness)}")
                Slider(enabled = !exporting, value = smoothness, onValueChange = { smoothness = it }, valueRange = 0f..1f)

                if (videoUri != null) {
                    Button(
                        enabled = !exporting && !previewBusy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val selected = videoUri ?: return@Button
                            exporting = true
                            exportProgress = 0f
                            exportedUri = null
                            message = "Exporting full video offline. Keep the app open."
                            engine.resetTemporalMask()
                            exportJob = scope.launch(Dispatchers.IO) {
                                try {
                                    val saved = OfflineVideoExporter(context).export(
                                        selected, engine, tone, brightness, smoothness
                                    ) { value ->
                                        Handler(Looper.getMainLooper()).post { exportProgress = value }
                                    }
                                    withContext(Dispatchers.Main) {
                                        exportedUri = saved
                                        message = "Finished. Retouched MP4 saved to Movies/SkinToneAI."
                                    }
                                } catch (e: CancellationException) {
                                    withContext(Dispatchers.Main) { message = "Export cancelled." }
                                    throw e
                                } catch (e: Exception) {
                                    withContext(Dispatchers.Main) {
                                        message = "Export failed: ${e.message ?: "Unknown error"}"
                                    }
                                } finally {
                                    withContext(Dispatchers.Main) { exporting = false; exportJob = null }
                                }
                            }
                        }
                    ) { Text(if (exporting) "Exporting…" else "Export retouched MP4") }

                    if (exporting) {
                        LinearProgressIndicator(progress = exportProgress, modifier = Modifier.fillMaxWidth())
                        Text("${(exportProgress * 100).toInt()}% complete")
                        OutlinedButton(
                            onClick = { exportJob?.cancel() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Cancel export") }
                    }
                }

                exportedUri?.let { uri ->
                    Button(
                        onClick = {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "video/mp4")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Open exported video") }
                }

                Text(message, style = MaterialTheme.typography.bodyMedium)
                Card {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Offline processing", style = MaterialTheme.typography.titleSmall)
                        Text("AI segmentation and skin adjustments run on the phone. Export uses a 15 fps H.264 MP4 profile and copies the original audio track when present. Processing speed and mask accuracy depend on video complexity and device support.")
                    }
                }
            }
        }
    }
}
