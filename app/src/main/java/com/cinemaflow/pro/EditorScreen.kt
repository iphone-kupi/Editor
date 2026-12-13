package com.cinemaflow.pro

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner

private val SPEEDS = listOf(1f, 1.5f, 2f, 0.5f)

@OptIn(UnstableApi::class)
@Composable
fun EditorScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    val project = vm.project
    val clips by rememberUpdatedState(project.clips)
    val player = remember { ExoPlayer.Builder(context).build() }
    var index by remember { mutableIntStateOf(0) }
    var captioning by remember { mutableStateOf<Clip?>(null) }
    val current = project.clips.getOrNull(index)

    fun applyClipSettings() {
        clips.getOrNull(player.currentMediaItemIndex)?.let {
            player.setPlaybackSpeed(it.speed)
            player.volume = it.volume.coerceAtMost(1f)
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                index = player.currentMediaItemIndex
                applyClipSettings()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    LaunchedEffect(project.clips) {
        val at = index.coerceIn(0, maxOf(0, project.clips.lastIndex))
        player.setMediaItems(project.clips.map(::mediaItem), at, 0)
        player.prepare()
        index = at
        applyClipSettings()
    }

    val addVideos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) vm.addVideos(it)
    }
    val addMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) vm.setMusic(it)
    }

    /** Playhead position inside the source file of the current clip. */
    fun playhead() = (current?.inMs ?: 0) + player.currentPosition

    val ready = !vm.busy
    val picked = ready && current != null

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("gareeb · ${project.durationMs / 1000}s", style = MaterialTheme.typography.titleLarge)
            Button(onClick = { player.pause(); vm.export() }, enabled = ready && project.clips.isNotEmpty()) {
                Text("Export")
            }
        }
        AndroidView(
            factory = { PlayerView(it).apply { this.player = player } },
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
        if (vm.message.isNotEmpty()) Text(vm.message, Modifier.padding(8.dp))

        LazyRow(Modifier.fillMaxWidth().height(80.dp)) {
            itemsIndexed(project.clips, key = { _, c -> c.id }) { i, clip ->
                Column(
                    Modifier
                        .width((clip.durationMs / 100).toInt().coerceIn(72, 280).dp)
                        .fillMaxHeight()
                        .padding(2.dp)
                        .background(
                            if (i == index) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable {
                            index = i
                            player.seekTo(i, 0)
                            applyClipSettings()
                        }
                        .padding(4.dp)
                ) {
                    Text(clip.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("%.1fs · %sx".format(clip.durationMs / 1000f, clip.speed))
                    if (clip.caption.isNotBlank()) Text(clip.caption, maxLines = 1)
                }
            }
        }

        Toolbar {
            Action("Add video", ready) { addVideos.launch(arrayOf("video/*")) }
            Action(if (project.music == null) "Add music" else "Remove music", ready) {
                if (project.music == null) addMusic.launch(arrayOf("audio/*"))
                else vm.edit { it.copy(music = null) }
            }
            Action("Undo", ready) { vm.undo() }
            Action("Redo", ready) { vm.redo() }
            Action(project.aspect.label, ready) {
                vm.edit { it.copy(aspect = Aspect.entries[(it.aspect.ordinal + 1) % Aspect.entries.size]) }
            }
        }
        Toolbar {
            Action("Split", picked) { val at = playhead(); vm.edit { it.split(current!!.id, at) } }
            Action("Trim start", picked) { val at = playhead(); vm.edit { it.trimStart(current!!.id, at) } }
            Action("Trim end", picked) { val at = playhead(); vm.edit { it.trimEnd(current!!.id, at) } }
            Action("Delete", picked) { vm.edit { it.remove(current!!.id) } }
            Action("← Move", picked) { vm.edit { it.move(current!!.id, -1) }; index = maxOf(0, index - 1) }
            Action("Move →", picked) {
                vm.edit { it.move(current!!.id, 1) }
                index = minOf(project.clips.lastIndex, index + 1)
            }
            Action("Speed", picked) {
                vm.edit { p ->
                    p.update(current!!.id) { it.copy(speed = SPEEDS[(SPEEDS.indexOf(it.speed) + 1) % SPEEDS.size]) }
                }
            }
            Action(current?.look?.name?.lowercase() ?: "look", picked) {
                vm.edit { p ->
                    p.update(current!!.id) { it.copy(look = Look.entries[(it.look.ordinal + 1) % Look.entries.size]) }
                }
            }
            Action(if (current?.volume == 0f) "Unmute" else "Mute", picked) {
                vm.edit { p -> p.update(current!!.id) { it.copy(volume = if (it.volume == 0f) 1f else 0f) } }
            }
            Action("Caption", picked) { captioning = current }
        }
        Toolbar {
            Action("Magic: cut to beat", ready && project.music != null && project.clips.isNotEmpty()) {
                vm.cutToBeat()
            }
            Action("Magic: remove silence", ready && project.clips.isNotEmpty()) { vm.removeSilence() }
        }
    }

    captioning?.let { clip ->
        var text by remember(clip.id) { mutableStateOf(clip.caption) }
        AlertDialog(
            onDismissRequest = { captioning = null },
            confirmButton = {
                TextButton(onClick = {
                    vm.edit { p -> p.update(clip.id) { it.copy(caption = text.trim()) } }
                    captioning = null
                }) { Text("Save") }
            },
            text = { OutlinedTextField(text, { text = it }, label = { Text("Caption") }) }
        )
    }
}

@Composable
private fun Toolbar(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content
    )
}

@Composable
private fun Action(label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled) { Text(label) }
}
