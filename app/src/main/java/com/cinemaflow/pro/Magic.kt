package com.cinemaflow.pro

import kotlin.math.sqrt

/** On-device analysis of loudness envelopes (one RMS value per [WINDOW_MS]). */
object Magic {
    const val WINDOW_MS = 20L

    /** Ranges worth keeping, in ms relative to the envelope start. */
    fun loudRanges(env: FloatArray, minSilenceMs: Long = 400, padMs: Long = 100): List<LongRange> {
        if (env.isEmpty()) return emptyList()
        val loudest = env.sortedArray()[(env.size * 95 / 100).coerceAtMost(env.lastIndex)]
        val threshold = maxOf(0.01f, loudest * 0.1f)
        val ranges = mutableListOf<LongRange>()
        env.forEachIndexed { i, level ->
            if (level < threshold) return@forEachIndexed
            val start = (i * WINDOW_MS - padMs).coerceAtLeast(0)
            val end = ((i + 1) * WINDOW_MS + padMs).coerceAtMost(env.size * WINDOW_MS)
            val last = ranges.lastOrNull()
            if (last != null && start - last.last < minSilenceMs - 2 * padMs) {
                ranges[ranges.lastIndex] = last.first..end
            } else {
                ranges.add(start..end)
            }
        }
        return ranges
    }

    /** [env] covers clip.inMs..clip.outMs. A fully silent clip is left alone. */
    fun removeSilence(clip: Clip, env: FloatArray): List<Clip> {
        val parts = loudRanges(env)
            .map { (clip.inMs + it.first) to minOf(clip.inMs + it.last, clip.outMs) }
            .filter { it.second - it.first >= MIN_CLIP_MS }
        if (parts.isEmpty()) return listOf(clip)
        return parts.mapIndexed { i, (from, to) ->
            clip.copy(inMs = from, outMs = to, id = if (i == 0) clip.id else java.util.UUID.randomUUID().toString())
        }
    }

    /** Onset times in ms: sharp rises in loudness that stand out from the last/next second. */
    fun beats(env: FloatArray): List<Long> {
        if (env.size < 2) return emptyList()
        val flux = FloatArray(env.size) { if (it == 0) 0f else maxOf(0f, env[it] - env[it - 1]) }
        val floor = flux.max() * 0.1f
        val beats = mutableListOf<Long>()
        var last = -15
        for (i in flux.indices) {
            if (flux[i] <= floor || i - last < 15) continue
            val from = maxOf(0, i - 50)
            val to = minOf(flux.size, i + 51)
            var sum = 0f
            var squares = 0f
            for (j in from until to) {
                sum += flux[j]
                squares += flux[j] * flux[j]
            }
            val mean = sum / (to - from)
            val deviation = sqrt(maxOf(0f, squares / (to - from) - mean * mean))
            if (flux[i] > mean + 1.5f * deviation) {
                beats.add(i * WINDOW_MS)
                last = i
            }
        }
        return beats
    }

    /** Shortens each clip so that it ends on a beat, ideally [every] beats long. */
    fun cutToBeats(clips: List<Clip>, beats: List<Long>, every: Int = 4): List<Clip> {
        var cursor = 0L
        return clips.map { clip ->
            val fit = beats.filter { it - cursor >= 500 && it - cursor <= clip.durationMs }
            val end = fit.getOrNull(every - 1) ?: fit.lastOrNull()
            if (end == null) {
                cursor += clip.durationMs
                clip
            } else {
                val length = ((end - cursor) * clip.speed).toLong()
                cursor = end
                clip.copy(outMs = clip.inMs + length)
            }
        }
    }
}
