package com.cinemaflow.pro

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorTest {
    private val clip = Clip("u", "a", 10_000, id = "a")

    @Test
    fun splitKeepsTotalLength() {
        val p = Project(listOf(clip)).split("a", 4_000)
        assertEquals(2, p.clips.size)
        assertEquals(10_000, p.durationMs)
    }

    @Test
    fun undoRedo() {
        val h = History(Project(listOf(clip)))
        h.push(h.current.remove("a"))
        h.undo()
        assertEquals(1, h.current.clips.size)
        h.redo()
        assertEquals(0, h.current.clips.size)
    }

    @Test
    fun silenceIsCut() {
        val env = FloatArray(500) { if (it < 100 || it >= 400) 0.5f else 0f }
        val parts = Magic.removeSilence(clip, env)
        assertEquals(2, parts.size)
        assertEquals(4_200, parts.sumOf { it.durationMs })
    }

    @Test
    fun clipsEndOnBeats() {
        val env = FloatArray(500) { if (it % 25 == 10) 1f else 0f }
        val beats = Magic.beats(env)
        assertEquals(20, beats.size)
        val cut = Magic.cutToBeats(listOf(clip, clip.copy(id = "b")), beats)
        assertEquals(beats[4], cut[0].durationMs)
        assertEquals(beats[8], cut[0].durationMs + cut[1].durationMs)
    }
}
