package com.cinemaflow.pro

import java.util.UUID

enum class Look { NONE, CINEMATIC, WARM, COOL, MONO }

enum class Aspect(val width: Int, val height: Int, val label: String) {
    WIDE(1920, 1080, "16:9"), TALL(1080, 1920, "9:16"), SQUARE(1080, 1080, "1:1")
}

data class Clip(
    val uri: String,
    val name: String,
    val sourceMs: Long,
    val inMs: Long = 0,
    val outMs: Long = sourceMs,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val look: Look = Look.NONE,
    val caption: String = "",
    val id: String = UUID.randomUUID().toString()
) {
    val durationMs get() = ((outMs - inMs) / speed).toLong()
}

data class Project(
    val clips: List<Clip> = emptyList(),
    val music: String? = null,
    val aspect: Aspect = Aspect.WIDE
) {
    val durationMs get() = clips.sumOf { it.durationMs }
}
