package com.cinemaflow.pro

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val history = History(Store.load(app))

    var project by mutableStateOf(history.current)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set

    private fun refresh() {
        project = history.current
        Store.save(getApplication(), project)
    }

    fun edit(change: (Project) -> Project) {
        if (busy) return
        history.push(change(project))
        refresh()
    }

    fun undo() {
        if (busy) return
        history.undo()
        refresh()
    }

    fun redo() {
        if (busy) return
        history.redo()
        refresh()
    }

    private fun keepAccess(uri: Uri) = runCatching {
        getApplication<Application>().contentResolver
            .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** One long job at a time; edits are blocked meanwhile. */
    private fun job(label: String, work: suspend () -> String) {
        if (busy) return
        busy = true
        message = label
        viewModelScope.launch {
            message = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "failed: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    private fun commit(next: Project) {
        history.push(next)
        refresh()
    }

    fun addVideos(uris: List<Uri>) = job("importing") {
        val clips = withContext(Dispatchers.IO) {
            uris.mapNotNull { keepAccess(it); readClip(getApplication(), it) }
        }
        commit(project.copy(clips = project.clips + clips))
        "added ${clips.size} of ${uris.size}"
    }

    fun setMusic(uri: Uri) {
        keepAccess(uri)
        edit { it.copy(music = uri.toString()) }
    }

    fun removeSilence() = job("listening for silence") {
        val before = project
        val clips = before.clips.flatMap { clip ->
            val env = envelope(getApplication(), clip.uri, clip.inMs, clip.outMs)
            if (env == null) listOf(clip) else Magic.removeSilence(clip, env)
        }
        val next = before.copy(clips = clips)
        commit(next)
        "removed ${(before.durationMs - next.durationMs) / 1000}s of silence"
    }

    fun cutToBeat() = job("finding beats") {
        val before = project
        val music = before.music ?: return@job "add music first"
        val env = envelope(getApplication(), music, 0, before.durationMs) ?: return@job "no audio in music"
        val beats = Magic.beats(env)
        if (beats.isEmpty()) return@job "no beats found"
        val next = before.copy(clips = Magic.cutToBeats(before.clips, beats))
        commit(next)
        "cut to ${beats.size} beats, now ${next.durationMs / 1000}s"
    }

    fun export() = job("exporting") {
        val path = Exporter.export(getApplication(), project) { message = "exporting $it%" }
        "saved to $path"
    }
}
